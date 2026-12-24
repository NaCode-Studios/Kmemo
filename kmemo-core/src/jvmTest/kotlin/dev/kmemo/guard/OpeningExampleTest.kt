package dev.kmemo.guard

import dev.kmemo.calibration.ScoredPromptPair
import dev.kmemo.figures.PublishedFigures
import dev.kmemo.fixtures.EmbedderSimilarities
import dev.kmemo.fixtures.TUNED_CORPUS
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The two pairs the README opens with. The argument is that no threshold orders them correctly, so it has to
 * hold on every model that was measured and not only on the one that makes it look best.
 */
class OpeningExampleTest {

    @Test
    fun `the pair that needs two answers scores higher on every model`() {
        val mortgage = EmbedderSimilarities.MODELS.map { similarity(it, "Monthly payment on a 300000 mortgage") }
        val jetLag = EmbedderSimilarities.MODELS.map { similarity(it, "What causes jet lag?") }
        assertTrue(mortgage.none { it.pair.shouldMatch } && jetLag.all { it.pair.shouldMatch })
        for ((different, same) in mortgage.zip(jetLag)) assertTrue(different.similarity > same.similarity)

        PublishedFigures.check(
            id = "readme.opening",
            command = "./gradlew :kmemo-core:jvmTest --tests '*OpeningExampleTest*'",
            claims = listOf("no" to mortgage, "yes" to jetLag).map { (answer, scores) ->
                "| $answer | " + scores.joinToString(" | ") { String.format(Locale.ROOT, "%.3f", it.similarity) } + " |"
            } + listOf("${payment(30)} dollars", "it costs ${payment(15)}"),
            documents = listOf(PublishedFigures.README),
        )
    }

    private fun similarity(model: String, opening: String): ScoredPromptPair {
        val found = EmbedderSimilarities.scored(model, TUNED_CORPUS)
            .filter { it.pair.a.startsWith(opening) || it.pair.b.startsWith(opening) }
        assertEquals(1, found.size, "$opening is not one pair of the corpus")
        return found.single()
    }

    /** What a month of a 300,000 loan at 6% costs when it is paid off in [years]. */
    private fun payment(years: Int): String {
        val monthly = 0.06 / 12
        val amount = 300_000 * monthly / (1 - Math.pow(1 + monthly, -12.0 * years))
        return String.format(Locale.ROOT, "%,.0f", amount)
    }
}
