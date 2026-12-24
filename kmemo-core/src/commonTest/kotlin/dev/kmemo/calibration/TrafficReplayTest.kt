package dev.kmemo.calibration

import dev.kmemo.CacheLookup
import dev.kmemo.Embedder
import dev.kmemo.guard.MatchGuards
import dev.kmemo.semanticCache
import kotlinx.coroutines.test.runTest
import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class TrafficReplayTest {

    /**
     * Counts words, so prompts sharing most of them come out close. The noise breaks ties: two prompts
     * at exactly the same distance have no order for a cache and a replay to agree on.
     */
    private val embedder = Embedder { text ->
        val noise = Random(text.hashCode())
        FloatArray(64) { noise.nextFloat() * 0.05f }.also { vector ->
            for (word in text.lowercase().split(' ')) vector[abs(word.hashCode()) % 64] += 1f
        }
    }

    private val log = listOf(
        "how do i reverse a list in python",
        "convert 100 usd to eur",
        "convert 250 usd to eur",
        "how do i reverse a list in python",
        "how do i reverse a list in python please",
        "what is the capital of norway",
    )

    @Test
    fun `it separates a repeat a hit and a refusal`() = runTest {
        val outcome = TrafficReplay.of(log, embedder, floor = 0.7).under(threshold = 0.7)

        assertEquals(1, outcome.repeats)
        assertEquals(listOf(4 to 0), outcome.hits.map { it.promptIndex to it.cachedIndex })
        assertEquals(mapOf("numeric" to 1), outcome.refusedBy)
        assertEquals(2.0 / 6, outcome.hitRate)
        assertEquals(0.5 / 6, outcome.wrongRate(wrongShare = 0.5))
    }

    /** The claim in the documentation: these are the decisions the cache makes. */
    @Test
    fun `it agrees with the cache lookup by lookup`() = runTest {
        val words = listOf("list", "map", "set", "100", "250", "sort", "reverse", "python", "kotlin", "not")
        val random = Random(7)
        val prompts = List(300) { "how do i " + List(4) { words[random.nextInt(words.size)] }.joinToString(" ") }
        val replay = TrafficReplay.of(prompts, embedder, floor = 0.8)

        for (guards in listOf(MatchGuards.standard(), MatchGuards.none())) {
            val cache = semanticCache(embedder) {
                threshold = 0.85
                this.guards = guards
            }
            var hits = 0
            for (prompt in prompts) {
                if (cache.lookup(prompt) is CacheLookup.Hit) hits++ else cache.put(prompt, "answer")
            }
            val outcome = replay.under(0.85, guards)
            assertEquals(hits, outcome.repeats + outcome.hits.size)
            assertTrue(hits in 1 until prompts.size)
        }
    }

    @Test
    fun `a sample is drawn from what a cache would consider`() = runTest {
        val replay = TrafficReplay.of(log, embedder, floor = 0.7)
        val sample = replay.sample(10)
        assertEquals(listOf(2 to 1, 4 to 0), sample.map { it.promptIndex to it.cachedIndex })
        assertEquals(1, replay.sample(1).size)

        val labelled = sample.first().labelled(sameAnswer = false)
        assertEquals("convert 100 usd to eur", labelled.pair.a)
        assertEquals("convert 250 usd to eur", labelled.pair.b)
    }

    @Test
    fun `it refuses a question it did not collect the answer to`() = runTest {
        val replay = TrafficReplay.of(log, embedder, floor = 0.8)
        assertFailsWith<IllegalArgumentException> { replay.under(threshold = 0.7) }
        assertFailsWith<IllegalArgumentException> { TrafficReplay.of(emptyList(), embedder) }
    }
}
