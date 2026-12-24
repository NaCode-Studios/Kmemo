package dev.kmemo.guard

import dev.kmemo.calibration.ScoredPromptPair
import dev.kmemo.figures.PublishedFigures
import dev.kmemo.fixtures.Corpus
import dev.kmemo.fixtures.EmbedderSimilarities
import dev.kmemo.fixtures.ExternalCorpus
import dev.kmemo.fixtures.HELD_OUT_CORPUS
import dev.kmemo.fixtures.QqpCorpus
import dev.kmemo.fixtures.VALIDATION_CORPUS
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * The guards against the thing they are an alternative to: a threshold somebody tuned.
 *
 * Until `2.4.0` the comparison this project published was against a cache whose threshold let every near
 * miss through, which no threshold worth configuring does. This one is fair. The threshold is given the
 * best value it could have for the comparison: the one that keeps exactly as many genuine paraphrases as
 * the guards do, chosen with the answers in view. What is left to compare is how many wrong answers each
 * of them stops at that price.
 *
 * The result has two halves, and the second is why [dev.kmemo.calibration.PolicyCalibrator] exists.
 */
class ThresholdBaselineTest {

    @Test
    fun `on near misses that differ by a term the guards win with every model`() {
        for (corpus in listOf(HELD_OUT_CORPUS, VALIDATION_CORPUS)) {
            for (model in EmbedderSimilarities.MODELS) {
                val row = ThresholdBaseline.of(model, corpus)
                assertTrue(row.byGuards > row.byThreshold, "$model on ${corpus.name}: $row")
            }
        }
    }

    /** The half that does not flatter this project, asserted so that nobody can quietly stop saying it. */
    @Test
    fun `on the external splits a tuned threshold stops more than the guards alone`() {
        for (corpus in listOfNotNull(QqpCorpus.corpus(), ExternalCorpus.corpus())) {
            for (model in EmbedderSimilarities.MODELS) {
                val row = ThresholdBaseline.of(model, corpus)
                assertTrue(row.byThreshold > row.byGuards, "$model on ${corpus.name}: $row")
            }
        }
    }

    @Test
    fun `publish the baseline`() {
        val fetched = listOfNotNull(QqpCorpus.corpus(), ExternalCorpus.corpus())
        if (fetched.size < 2) {
            return PublishedFigures.skipped("guards.thresholdBaseline", "the external splits are not fetched")
        }
        PublishedFigures.check(
            id = "guards.thresholdBaseline",
            command = "./gradlew :kmemo-core:jvmTest --tests '*ThresholdBaselineTest*'",
            claims = (listOf(HELD_OUT_CORPUS, VALIDATION_CORPUS) + fetched).map { ThresholdBaseline.row(it) },
            documents = listOf(PublishedFigures.MEASUREMENTS),
        )
    }
}

/** One model on one split: near misses stopped by each side, at the same number of paraphrases kept. */
internal class ThresholdBaseline private constructor(
    val nearMisses: Int,
    val paraphrases: Int,
    val kept: Int,
    val byGuards: Int,
    val byThreshold: Int,
    val threshold: Double,
) {
    override fun toString(): String =
        "guards stop $byGuards, a threshold of $threshold stops $byThreshold, of $nearMisses, keeping $kept"

    companion object {
        private val verdicts = HashMap<String, List<Boolean>>()

        fun of(model: String, corpus: Corpus): ThresholdBaseline {
            val scored = EmbedderSimilarities.scored(model, corpus)
            val refused = verdicts.getOrPut(corpus.name) { scored.map(::refused) }
            val kept = scored.indices.count { scored[it].pair.shouldMatch && !refused[it] }
            val threshold = scored.filter { it.pair.shouldMatch }.map { it.similarity }.sortedDescending()[kept - 1]
            return ThresholdBaseline(
                nearMisses = scored.count { !it.pair.shouldMatch },
                paraphrases = scored.count { it.pair.shouldMatch },
                kept = kept,
                byGuards = scored.indices.count { !scored[it].pair.shouldMatch && refused[it] },
                byThreshold = scored.count { !it.pair.shouldMatch && it.similarity < threshold },
                threshold = threshold,
            )
        }

        /** The table row `docs/MEASUREMENTS.md` carries. */
        fun row(corpus: Corpus): String {
            val rows = EmbedderSimilarities.MODELS.map { of(it, corpus) }
            val any = rows.first()
            val cells = rows.joinToString(" | ") { percent(it.byThreshold, it.nearMisses) }
            return "| ${corpus.name} | ${percent(any.kept, any.paraphrases)} | " +
                "${percent(any.byGuards, any.nearMisses)} | $cells |"
        }

        private fun percent(part: Int, whole: Int): String = "${(100.0 * part / whole).roundToInt()}%"

        /** Both directions, as every published rate evaluates a pair. */
        private fun refused(scored: ScoredPromptPair): Boolean = MatchGuards.standard().any {
            it.evaluate(scored.pair.a, scored.pair.b) is GuardVerdict.Reject ||
                it.evaluate(scored.pair.b, scored.pair.a) is GuardVerdict.Reject
        }
    }
}
