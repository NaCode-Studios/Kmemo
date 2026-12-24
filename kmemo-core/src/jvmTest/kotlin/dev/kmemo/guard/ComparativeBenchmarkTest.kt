package dev.kmemo.guard

import dev.kmemo.figures.PublishedFigures
import dev.kmemo.fixtures.Corpus
import dev.kmemo.fixtures.CorpusPair
import dev.kmemo.fixtures.EmbedderSimilarities
import dev.kmemo.fixtures.GptCacheComparison
import dev.kmemo.fixtures.HELD_OUT_CORPUS
import dev.kmemo.fixtures.VALIDATION_CORPUS
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Two caches somebody else ships, each as it comes and with these guards in front, on the same pairs.
 *
 * The comparison is of the decision, with retrieval factored out: every configuration is handed a pair and
 * asked whether to serve it, `a` arriving while `b` is cached. Nothing here is timed, because a JVM figure
 * beside a Python one compares runtimes.
 *
 * **GPTCache** is scored by its own `OnnxModelEvaluation` under its own threshold. It is a Python package
 * that needs a model, so `tools/gptcache-comparison` runs it and commits what it gave every pair.
 *
 * **Spring AI**'s semantic cache serves the nearest entry above a threshold, by default 0.95 under
 * `redis/langcache-embed-v1`. The number is not a cosine: its Redis store reports `(2 - distance) / 2`,
 * where the distance is one minus the cosine, so 0.95 there is a cosine of 0.90.
 */
class ComparativeBenchmarkTest {

    @Test
    fun `publish the comparison`() {
        PublishedFigures.check(
            id = "comparison.caches",
            command = "./gradlew :kmemo-core:jvmTest --tests '*ComparativeBenchmarkTest*'",
            claims = CORPORA.flatMap { corpus ->
                configurations(corpus).map { (name, serves) ->
                    val s = score(corpus, serves)
                    String.format(
                        Locale.ROOT, "| %s | %s | %d of %d | %d of %d | %.2f |",
                        corpus.name, name, s.servedWrong, corpus.nearMisses.size,
                        s.servedRight, corpus.paraphrases.size, s.precision,
                    )
                }
            },
        )
    }

    /** The README and MEASUREMENTS.md say this in words, so the words are held to it here. */
    @Test
    fun `in front of either cache the guards remove half to three quarters of the wrong answers`() {
        for (corpus in CORPORA) {
            val scores = configurations(corpus).associate { (name, serves) -> name to score(corpus, serves) }
            for (cache in listOf(GPTCACHE, SPRING_AI)) {
                val alone = scores.getValue(cache)
                val guarded = scores.getValue("$cache, with the guards")
                val removed = 1 - guarded.servedWrong.toDouble() / alone.servedWrong
                assertTrue(removed in 0.5..0.75, "${corpus.name}, $cache: $removed of the wrong answers removed")
                assertTrue(alone.servedRight - guarded.servedRight <= 2, "${corpus.name}, $cache: $guarded")
            }
        }
    }

    /** Growing a corpus must not leave the table quoting pairs GPTCache was never shown. */
    @Test
    fun `the recorded GPTCache measurement still describes these corpora`() {
        val stale = GptCacheComparison.verifyAgainstCorpora(CORPORA)
        assertTrue(stale.isEmpty(), stale.joinToString("\n"))
        for (corpus in CORPORA) {
            val recorded = GptCacheComparison.forCorpus(corpus.name)
            val again = score(corpus, configurations(corpus).toMap().getValue(GPTCACHE))
            assertEquals(recorded.nearMissesServed, again.servedWrong, corpus.name)
            assertEquals(recorded.paraphrasesServed, again.servedRight, corpus.name)
        }
    }

    private fun configurations(corpus: Corpus): List<Pair<String, (CorpusPair) -> Boolean>> {
        val guards = MatchGuards.standard()
        val allowed = { pair: CorpusPair -> guards.none { it.evaluate(pair.a, pair.b) is GuardVerdict.Reject } }

        val gptcache = GptCacheComparison.forCorpus(corpus.name)
        val byGptCache = corpus.pairs.zip(gptcache.scores).associate { (pair, score) ->
            pair to (score >= gptcache.threshold)
        }
        val bySpringAi = corpus.pairs.zip(EmbedderSimilarities.scored(EmbedderSimilarities.LANGCACHE, corpus))
            .associate { (pair, scored) -> pair to ((1 + scored.similarity) / 2 >= SPRING_AI_THRESHOLD) }
        return listOf(
            GPTCACHE to byGptCache::getValue,
            "$GPTCACHE, with the guards" to { pair -> byGptCache.getValue(pair) && allowed(pair) },
            SPRING_AI to bySpringAi::getValue,
            "$SPRING_AI, with the guards" to { pair -> bySpringAi.getValue(pair) && allowed(pair) },
        )
    }

    private fun score(corpus: Corpus, serves: (CorpusPair) -> Boolean): Score =
        Score(corpus.paraphrases.count(serves), corpus.nearMisses.count(serves))

    private data class Score(val servedRight: Int, val servedWrong: Int) {
        /** Of the answers served, the share that was right. */
        val precision: Double get() = servedRight.toDouble() / (servedRight + servedWrong)
    }

    private companion object {
        private val CORPORA = listOf(HELD_OUT_CORPUS, VALIDATION_CORPUS)
        private const val GPTCACHE = "GPTCache"
        private const val SPRING_AI = "Spring AI"
        private const val SPRING_AI_THRESHOLD = 0.95
    }
}
