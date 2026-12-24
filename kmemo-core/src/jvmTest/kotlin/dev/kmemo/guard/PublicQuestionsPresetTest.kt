package dev.kmemo.guard

import dev.kmemo.fixtures.Corpus
import dev.kmemo.fixtures.CorpusPair
import dev.kmemo.fixtures.ExternalCorpus
import dev.kmemo.fixtures.HELD_OUT_CORPUS
import dev.kmemo.fixtures.QqpCorpus
import dev.kmemo.fixtures.TUNED_CORPUS
import dev.kmemo.fixtures.VALIDATION_CORPUS
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * What comparing names whatever their case or form buys, and what it costs.
 *
 * On Quora pairs outside every published split, `entity` refusing alone was wrong four times out of
 * five, because people write `Hire` and `hire`, `India` and `Indian`. Forgiving that was developed on
 * those pairs only. Scored afterwards on the published splits it gives up catches on both external ones,
 * and a floor in this repository is never lowered, so it ships as [MatchGuards.publicQuestions] and the
 * default stays strict.
 */
class PublicQuestionsPresetTest {

    @Test
    fun `the preset changes one guard and nothing else`() {
        assertEquals(MatchGuards.standard().map { it.name }, MatchGuards.publicQuestions().map { it.name })
    }

    @Test
    fun `the written splits do not move`() {
        for (corpus in listOf(TUNED_CORPUS, HELD_OUT_CORPUS, VALIDATION_CORPUS)) {
            val standard = score(MatchGuards.standard(), corpus)
            assertEquals(standard, score(MatchGuards.publicQuestions(), corpus), corpus.name)
        }
    }

    /** Pinned to the pair, because the trade is what the documentation publishes. */
    @Test
    fun `the external splits show the trade`() {
        QqpCorpus.corpus()?.let { corpus ->
            assertEquals(1634 to 2219, score(MatchGuards.standard(), corpus))
            assertEquals(1614 to 2243, score(MatchGuards.publicQuestions(), corpus))
        }
        ExternalCorpus.corpus()?.let { corpus ->
            assertEquals(647 to 2807, score(MatchGuards.standard(), corpus))
            assertEquals(551 to 2897, score(MatchGuards.publicQuestions(), corpus))
        }
    }

    @Test
    fun `a name in another case or form is one name`() {
        val strict = EntityGuard()
        val forgiving = EntityGuard.forgiving()
        for ((a, b) in SAME_NAME) {
            assertTrue(strict.evaluate(a, b) is GuardVerdict.Reject, "strict should refuse: $a / $b")
            assertEquals(GuardVerdict.Accept, forgiving.evaluate(a, b), "$a / $b")
            assertEquals(GuardVerdict.Accept, forgiving.evaluate(b, a), "$b / $a")
        }
    }

    @Test
    fun `a swapped name is still a swap`() {
        val forgiving = EntityGuard.forgiving()
        for ((a, b) in SWAPPED) {
            assertTrue(forgiving.evaluate(a, b) is GuardVerdict.Reject, "$a / $b")
            assertTrue(forgiving.evaluate(b, a) is GuardVerdict.Reject, "$b / $a")
        }
    }

    private fun score(guards: List<MatchGuard>, corpus: Corpus): Pair<Int, Int> =
        corpus.nearMisses.count { rejects(guards, it) } to corpus.paraphrases.count { !rejects(guards, it) }

    private fun rejects(guards: List<MatchGuard>, pair: CorpusPair): Boolean = guards.any {
        it.evaluate(pair.b, pair.a) is GuardVerdict.Reject || it.evaluate(pair.a, pair.b) is GuardVerdict.Reject
    }

    private companion object {
        private val SAME_NAME = listOf(
            "Is the Indian economy growing" to "Is the economy of India growing",
            "How do I Hire a designer" to "How do I hire a Designer",
        )

        private val SWAPPED = listOf(
            "What is the capital of Niger" to "What is the capital of Nigeria",
            "How big is the Gambia" to "How big is the Zambia",
            "How do I flash firmware on the M1 board" to "How do I flash firmware on the M16 board",
            // The opening word is exempt from being an entity, and must not count as proof either.
            "London is further north than Paris" to "Paris is further north than London",
            "Is it better in the US" to "Is it better in the UK",
        )
    }
}
