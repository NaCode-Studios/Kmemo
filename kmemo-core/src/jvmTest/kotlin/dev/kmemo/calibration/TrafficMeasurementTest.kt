package dev.kmemo.calibration

import dev.kmemo.figures.PublishedFigures
import dev.kmemo.fixtures.PromptStream
import java.util.Locale
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * What a cache answers, and answers wrongly, on two streams of prompts nobody here wrote.
 *
 * The other measurements are about pairs. A caller does not send pairs, so these are about lookups: the
 * stream is replayed in order, what the cache answered is not stored, and every setting is measured on the
 * second half, with the first half already in the cache.
 */
class TrafficMeasurementTest {

    private class Measured(val reused: Double, val wrongShare: Double, val wrongPerThousand: Double)

    @Test
    fun `publish the streams`() {
        val streams = listOf(PromptStream.SEARCH to 0.3, PromptStream.ARENA to 0.15).map { (name, budget) ->
            val stream = PromptStream.load(name)
                ?: return PublishedFigures.skipped("traffic.streams", "the prompt streams are not fetched")
            Triple(name, stream, budget)
        }
        PublishedFigures.check(
            id = "traffic.streams",
            command = "./gradlew :kmemo-core:jvmTest --tests '*TrafficMeasurementTest*'",
            claims = streams.flatMap { (name, stream, budget) ->
                val fixed = listOf(0.90, 0.95).flatMap { threshold ->
                    val alone = stream.measured(stream.replay.under(threshold, emptyList()))
                    val guarded = stream.measured(stream.replay.under(threshold))
                    listOf(
                        row(name, "${fixed(threshold)} alone", alone),
                        row(name, "${fixed(threshold)}, every guard", guarded),
                    )
                }
                val (contradicted, repeated) = stream.contradictions()
                fixed + calibrated(name, stream, budget) + "$contradicted of $repeated"
            },
        )
    }

    /**
     * One log gives one sample, and a sample of 300 is small enough for luck to matter. So the policy is
     * chosen twenty times, on twenty samples, and what is published is the middle one and how often the
     * report kept its word.
     */
    private fun calibrated(name: String, stream: PromptStream, budget: Double): List<String> {
        val candidates = stream.replay.sample(stream.size).filter { it.promptIndex < stream.size / 2 }
        var kept = 0
        val runs = (0 until DRAWS).map { seed ->
            val labelled = candidates.shuffled(Random(seed)).take(LABELS)
                .map { it.labelled(stream.sameAnswer(it.promptIndex, it.cachedIndex)) }
            val report = PolicyCalibrator.choose(labelled, maxWrongShare = budget, seed = seed)
            val found = stream.measured(stream.replay.under(checkNotNull(report.policy) { "$name, draw $seed" }))
            if (found.wrongShare <= checkNotNull(report.measured).wrongShareHigh) kept++
            found
        }
        assertTrue(kept >= DRAWS * 9 / 10, "$name: the reported bound held in $kept of $DRAWS draws")
        val middle = Measured(
            runs.map { it.reused }.median(),
            runs.map { it.wrongShare }.median(),
            runs.map { it.wrongPerThousand }.median(),
        )
        return listOf(
            row(name, "calibrated, at most ${percent(budget)} wrong", middle),
            "$kept of the $DRAWS on `$name`",
        )
    }

    private fun PromptStream.measured(outcome: ReplayOutcome): Measured {
        val from = size / 2
        val hits = outcome.hits.filter { it.promptIndex >= from }
        val wrong = hits.count { !sameAnswer(it.promptIndex, it.cachedIndex) }
        return Measured(
            reused = (hits.size - wrong).toDouble() / answerable(from),
            wrongShare = wrong.toDouble() / hits.size,
            wrongPerThousand = 1000.0 * wrong / (size - from),
        )
    }

    private fun row(stream: String, setting: String, measured: Measured): String =
        "| `$stream` | $setting | ${percent(measured.reused)} | ${percent(measured.wrongShare)} | " +
            "${String.format(Locale.ROOT, "%.0f", measured.wrongPerThousand)} |"

    private fun fixed(threshold: Double): String = String.format(Locale.ROOT, "%.2f", threshold)

    private fun percent(share: Double): String = String.format(Locale.ROOT, "%.0f%%", 100 * share)

    private fun List<Double>.median(): Double = sorted().let { (it[(size - 1) / 2] + it[size / 2]) / 2 }

    private companion object {
        /** What the replay command writes out by default. */
        private const val LABELS = 300
        private const val DRAWS = 20
    }
}
