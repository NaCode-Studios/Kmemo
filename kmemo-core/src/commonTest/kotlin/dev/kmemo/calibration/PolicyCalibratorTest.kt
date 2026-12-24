package dev.kmemo.calibration

import dev.kmemo.CacheLookup
import dev.kmemo.Embedder
import dev.kmemo.Vectors
import dev.kmemo.fixtures.ConceptEmbedder
import dev.kmemo.guard.GuardVerdict
import dev.kmemo.guard.MatchGuard
import dev.kmemo.semanticCache
import kotlinx.coroutines.test.runTest
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The calibrator against populations whose right answer is known, because they were built to have one.
 *
 * What it is worth on real questions is `PolicyMeasurementTest`, on the JVM, where the corpora are.
 */
class PolicyCalibratorTest {

    /** Refuses when the prompts carry its tag, so a test decides exactly what a guard gets right. */
    private class TagGuard(override val name: String) : MatchGuard {
        override fun evaluate(query: String, candidate: String): GuardVerdict =
            if ("#$name" in query) GuardVerdict.Reject(name) else GuardVerdict.Accept
    }

    private fun pair(id: Int, similarity: Double, matches: Boolean, vararg tags: String) = ScoredPromptPair(
        PromptPair("cached $id", "query $id " + tags.joinToString(" ") { "#$it" }, matches),
        similarity,
    )

    /** Two equal vectors can have a dot product a hair above one, and a cache refuses such a threshold. */
    @Test
    fun aCalibratedThresholdIsAlwaysOneTheCacheAccepts() = runTest {
        val random = Random(1)
        val same = generateSequence { FloatArray(16) { random.nextFloat() + 0.1f } }
            .first { vector -> Vectors.normalize(vector).let { Vectors.dot(it, it) } > 1.0 }
        val other = FloatArray(16) { if (it % 2 == 0) 1f else -1f }
        val embedder = Embedder { text -> if (text.startsWith("other")) other else same }
        val pairs = (0 until 20).flatMap {
            listOf(PromptPair("cached $it", "query $it", true), PromptPair("other $it", "another query $it", false))
        }

        val report = PolicyCalibrator(embedder, emptyList()).calibrate(pairs, maxWrongShare = 0.5)

        val policy = assertNotNull(report.policy)
        assertEquals(1.0, policy.threshold)
        semanticCache(embedder) { use(policy) }
    }

    @Test
    fun keepsTheGuardThatHelpsAndDropsTheOneThatOnlyCosts() {
        // "good" refuses pairs that score as high as the best paraphrases. "bad" refuses paraphrases.
        val pairs = (0 until 400).map { id ->
            when (id % 4) {
                0 -> pair(id, 0.97, matches = false, "good")
                1 -> pair(id, 0.95, matches = true, "bad")
                2 -> pair(id, 0.94, matches = true)
                else -> pair(id, 0.60, matches = false)
            }
        }
        val report = PolicyCalibrator.choose(pairs, listOf(TagGuard("good"), TagGuard("bad")), maxWrongShare = 0.01)

        val policy = assertNotNull(report.policy)
        assertEquals(listOf("good"), policy.guards.map { it.name })
        assertEquals(0.94, policy.threshold)
        val measured = assertNotNull(report.measured)
        assertEquals(1.0, measured.recall)
        assertEquals(0, measured.servedWrong)
        assertTrue(report.meetsBudget)
        // Neither simpler setting reaches it, which is the reason to choose the two together.
        assertNull(report.thresholdOnly, "the wrong answers outscore every right one")
        assertEquals(0.5, assertNotNull(report.allGuards).measured.recall, 0.05)
        assertEquals(listOf(true, false), report.guards.map { it.kept })
    }

    @Test
    fun keepsAGuardThatNeverFired() {
        val pairs = (0 until 200).map { pair(it, if (it % 2 == 0) 0.95 else 0.5, matches = it % 2 == 0) }
        val report = PolicyCalibrator.choose(pairs, listOf(TagGuard("silent")), maxWrongShare = 0.0)
        assertEquals(listOf("silent"), assertNotNull(report.policy).guards.map { it.name })
        assertEquals(0, report.guards.single().refusedWrong + report.guards.single().refusedCorrect)
    }

    @Test
    fun saysSoWhenNoSettingMeetsTheBudget() {
        // The same score for right and wrong, and no guard with anything to say.
        val pairs = (0 until 200).map { pair(it, 0.95, matches = it % 2 == 0) }
        val report = PolicyCalibrator.choose(pairs, emptyList(), maxWrongShare = 0.1)
        assertNull(report.policy)
        assertNull(report.measured)
        assertFalse(report.meetsBudget)
        assertTrue("No threshold keeps wrong answers within 10.0%" in report.summary())
    }

    /** A threshold cannot tell equal scores apart, so it must not be credited with doing so. */
    @Test
    fun treatsEqualSimilaritiesAsOne() {
        val pairs = (0 until 100).map { pair(it, 0.9, matches = it % 10 != 0) }
        assertNull(PolicyCalibrator.choose(pairs, emptyList(), maxWrongShare = 0.05).policy)
        assertNotNull(PolicyCalibrator.choose(pairs, emptyList(), maxWrongShare = 0.2).policy)
    }

    @Test
    fun aPromptNeverAppearsInBothParts() {
        val random = Random(3)
        val pairs = List(600) {
            PromptPair("prompt ${random.nextInt(900)}", "prompt ${random.nextInt(900, 2700)}", random.nextBoolean())
        }
        for (heldOut in listOf(0.3, 0.5)) {
            val (choosing, measuring) = PairSplit.of(pairs, heldOut, seed = 1)
            assertEquals(pairs.indices.toList(), (choosing + measuring).sorted(), "every pair lands once")
            val seen = choosing.flatMap { listOf(pairs[it].a, pairs[it].b) }.toSet()
            assertTrue(measuring.none { pairs[it].a in seen || pairs[it].b in seen })
        }
    }

    @Test
    fun theSplitIsBalancedAndRepeatable() {
        val pairs = List(400) { PromptPair("a$it", "b$it", shouldMatch = it % 4 == 0) }
        val (choosing, measuring) = PairSplit.of(pairs, 0.5, seed = 7)
        assertEquals(200, measuring.size)
        assertEquals(50, measuring.count { pairs[it].shouldMatch })
        assertEquals(choosing to measuring, PairSplit.of(pairs, 0.5, seed = 7))
        assertTrue(measuring != PairSplit.of(pairs, 0.5, seed = 8).second)
    }

    /**
     * The measured share is the one the policy has on traffic it never saw. Drawn from a population
     * whose true share is known, the interval must hold it about nineteen times in twenty.
     */
    @Test
    fun theReportedIntervalHoldsTheTrueShare() {
        val held = (0 until 200).count { seed ->
            val random = Random(seed)
            val pairs = List(800) {
                // Above any threshold worth choosing, one in five is wrong whatever the score is.
                val wrong = random.nextDouble() < 0.2
                pair(it, 0.9 + random.nextDouble() * 0.1, matches = !wrong)
            }
            val report = PolicyCalibrator.choose(pairs, emptyList(), maxWrongShare = 0.25, seed = seed)
            assertNotNull(report.measured).wrongShareHigh >= 0.2
        }
        assertTrue(held >= 185, "the upper bound held the true share in $held of 200 populations")
    }

    @Test
    fun aFewPairsMeetABudgetWithoutConfirmingIt() {
        val pairs = (0 until 40).map { pair(it, if (it % 2 == 0) 0.95 else 0.5, matches = it % 2 == 0) }
        val report = PolicyCalibrator.choose(pairs, emptyList(), maxWrongShare = 0.02)
        assertTrue(report.meetsBudget)
        assertFalse(report.confirmsBudget)
        assertTrue("cannot rule out" in report.summary())

        assertTrue(allCorrect(189).wrongShareHigh <= 0.02)
        assertTrue(allCorrect(188).wrongShareHigh > 0.02)
    }

    private fun allCorrect(served: Int) =
        PolicyOutcome(pairs = served, matching = served, servedCorrect = served, servedWrong = 0)

    @Test
    fun refusesPairsThatCannotAnswerTheQuestion() {
        val onlyMatches = (0 until 50).map { pair(it, 0.9, matches = true) }
        val failure = assertFailsWith<IllegalArgumentException> {
            PolicyCalibrator.choose(onlyMatches, emptyList(), maxWrongShare = 0.1)
        }
        assertTrue("both kinds are needed" in failure.message.orEmpty(), failure.message)
        assertFailsWith<IllegalArgumentException> { PolicyCalibrator.choose(onlyMatches, maxWrongShare = 1.5) }
        assertFailsWith<IllegalArgumentException> {
            PolicyCalibrator.choose(onlyMatches, maxWrongShare = 0.1, heldOut = 0.0)
        }
    }

    @Test
    fun theChosenPolicyRunsInACache() = runTest {
        val embedder = ConceptEmbedder()
        val pairs = (0 until 40).flatMap {
            listOf(
                PromptPair("Convert $it USD to EUR", "convert $it usd to eur", shouldMatch = true),
                PromptPair("Convert ${it + 100} USD to EUR", "Convert ${it + 200} USD to EUR", shouldMatch = false),
            )
        }
        val report = PolicyCalibrator(embedder).calibrate(pairs, maxWrongShare = 0.0)
        val policy = assertNotNull(report.policy)
        val cache = semanticCache(embedder) { use(policy) }
        cache.put("Convert 500 USD to EUR", "460")
        assertIs<CacheLookup.Hit>(cache.lookup("convert 500 usd to eur"))
        assertIs<CacheLookup.Miss>(cache.lookup("Convert 900 USD to EUR"))
    }

    /** Every prompt from one template is near the previous one, so the whole log is a single chain. */
    @Test
    fun `a chain longer than either part is cut and no prompt lands on both sides`() {
        val chain = List(200) { PromptPair("prompt $it", "prompt ${it + 1}", shouldMatch = it % 3 == 0) }
        val (fitting, measuring) = PairSplit.of(chain, heldOut = 0.5, seed = 0)

        fun prompts(part: List<Int>) = part.flatMap { listOf(chain[it].a, chain[it].b) }.toSet()
        assertEquals(emptySet(), prompts(fitting) intersect prompts(measuring))
        assertTrue(fitting.size >= 80 && measuring.size >= 80, "${fitting.size} and ${measuring.size} of 200")
        for (part in listOf(fitting, measuring)) {
            assertTrue(part.count { chain[it].shouldMatch } in part.size / 4..part.size / 2)
        }
    }
}
