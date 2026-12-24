package dev.kmemo.calibration

import dev.kmemo.figures.PublishedFigures
import dev.kmemo.fixtures.EmbedderSimilarities
import dev.kmemo.fixtures.ExternalCorpus
import dev.kmemo.fixtures.HELD_OUT_CORPUS
import dev.kmemo.fixtures.QqpCorpus
import dev.kmemo.fixtures.VALIDATION_CORPUS
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What choosing the threshold and the guards together is worth, on real embeddings of real questions.
 *
 * Three embedding models, three populations, and in every row the outcome is on the half of the pairs
 * that had no part in the choice.
 */
class PolicyMeasurementTest {

    /** Prompts that differ by one term: no threshold separates them, and the guards are what does. */
    @Test
    fun `on the written splits only a policy with guards meets the budget`() {
        for (model in EmbedderSimilarities.MODELS) {
            val report = report(model, "written", budget = 0.3)
            assertNull(report.thresholdOnly, "$model: a threshold alone now meets the budget")
            assertNotNull(report.policy, "$model: no policy meets the budget")
        }
    }

    /** Questions typed by the public: the fixed chain costs hits there, and the choice gives them back. */
    @Test
    fun `the choice keeps up with the better of the two fixed settings`() {
        if (QqpCorpus.corpus() == null) return
        for (model in EmbedderSimilarities.MODELS) for (budget in listOf(0.1, 0.15, 0.2)) {
            val report = report(model, "qqp", budget)
            val chosen = assertNotNull(report.measured)
            val best = maxOf(
                report.thresholdOnly?.measured?.recall ?: 0.0,
                report.allGuards?.measured?.recall ?: 0.0,
            )
            assertTrue(chosen.recall >= best - TOLERANCE, "$model at $budget: reused ${chosen.recall} against $best")
            assertTrue(chosen.wrongShare <= budget + TOLERANCE, "$model at $budget: ${chosen.wrongShare} wrong")
        }
    }

    @Test
    fun `publish the policies`() {
        if (QqpCorpus.corpus() == null || ExternalCorpus.corpus() == null) {
            return PublishedFigures.skipped("calibration.policy", "the external splits are not fetched")
        }
        val rows = listOf("written" to 0.3, "qqp" to 0.1, "qqp" to 0.2, "external" to 0.3)
        PublishedFigures.check(
            id = "calibration.policy",
            command = "./gradlew :kmemo-core:jvmTest --tests '*PolicyMeasurementTest*'",
            claims = rows.flatMap { (population, budget) ->
                EmbedderSimilarities.MODELS.map { model ->
                    val report = report(model, population, budget)
                    "| $population | ${model.substringAfter('/')} | ${percent(budget)} | " +
                        "${cell(report.thresholdOnly?.measured)} | ${cell(report.allGuards?.measured)} | " +
                        "${cell(report.measured)} |"
                }
            },
        )
    }

    private fun report(model: String, population: String, budget: Double): PolicyReport {
        val corpora = when (population) {
            "written" -> listOf(HELD_OUT_CORPUS, VALIDATION_CORPUS)
            "qqp" -> listOf(checkNotNull(QqpCorpus.corpus()))
            else -> listOf(checkNotNull(ExternalCorpus.corpus()))
        }
        return PolicyCalibrator.choose(
            corpora.flatMap { EmbedderSimilarities.scored(model, it) },
            maxWrongShare = budget,
        )
    }

    private fun cell(outcome: PolicyOutcome?): String =
        outcome?.let { "${percent(it.recall)} reused, ${percent(it.wrongShare)} wrong" } ?: "none"

    private fun percent(share: Double): String = String.format(Locale.ROOT, "%.0f%%", 100 * share)

    private companion object {
        /** The two halves differ by chance, and 1,400 paraphrases put that at about two points. */
        private const val TOLERANCE = 0.02
    }
}
