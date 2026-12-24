package dev.kmemo.guard

import dev.kmemo.figures.PublishedFigures
import dev.kmemo.fixtures.Corpus
import dev.kmemo.fixtures.CorpusPair
import dev.kmemo.fixtures.ExternalCorpus
import dev.kmemo.fixtures.HELD_OUT_CORPUS
import dev.kmemo.fixtures.QqpCorpus
import dev.kmemo.fixtures.TUNED_CORPUS
import dev.kmemo.fixtures.VALIDATION_CORPUS
import dev.kmemo.guard.tck.ScoreInterval
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The corpus table, the preset tables and what each guard contributes, held to the documents.
 *
 * Every other figure is handed to [PublishedFigures] by the test that measures it.
 */
class PublishedFiguresTest {

    @Test
    fun `the corpus table`() {
        for (name in listOf("tuned", "held-out", "validation", "qqp", "external")) {
            val corpus = corpus(name)
            if (corpus == null) {
                skip("corpus.$name")
                continue
            }
            val (caught, kept) = score(MatchGuards.standard(), corpus)
            PublishedFigures.check(
                id = "corpus.$name",
                command = CORPUS_COMMAND,
                claims = listOf(corpusRow(corpus, caught, kept)),
                documents = listOf(PublishedFigures.README, PublishedFigures.MEASUREMENTS),
                outsideTheJvm = true,
            )
        }
    }

    /** The three presets that trade on a register, each beside the default it changes. */
    @Test
    fun `the preset tables`() {
        val presets = mapOf(
            "shortQuestions" to MatchGuards.shortQuestions(),
            "publicQuestions" to MatchGuards.publicQuestions(),
        )
        for ((preset, guards) in presets) for (name in listOf("qqp", "external")) {
            if (preset == "shortQuestions" && name == "external") continue
            val id = "preset.$preset.$name"
            val corpus = corpus(name)
            if (corpus == null) {
                skip(id)
                continue
            }
            val (caught, kept) = score(MatchGuards.standard(), corpus)
            val (presetCaught, presetKept) = score(guards, corpus)
            PublishedFigures.check(
                id = id,
                command = "./gradlew :kmemo-core:jvmTest --tests '*PublishedFiguresTest*'",
                claims = listOf("| $name | $caught → $presetCaught | $kept → $presetKept |"),
                outsideTheJvm = true,
            )
        }
    }

    /**
     * What each guard catches alone, and what the chain would lose without it.
     *
     * `unique` holds every pair against the chain with that one guard taken out, so two guards that
     * always agree both score zero there, whatever they catch alone.
     */
    @Test
    fun `what each guard contributes`() {
        val corpora = listOfNotNull(QqpCorpus.corpus(), ExternalCorpus.corpus())
        if (corpora.size < 2) return skip("guards.contribution")
        val guards = MatchGuards.standard()
        val columns = corpora.map { corpus ->
            val fired = corpus.nearMisses.map { pair -> guards.indices.filter { rejects(listOf(guards[it]), pair) } }
            guards.indices.map { index ->
                fired.count { index in it } to fired.count { it == listOf(index) }
            }
        }
        PublishedFigures.check(
            id = "guards.contribution",
            command = "./gradlew :kmemo-core:jvmTest --tests '*PublishedFiguresTest*'",
            claims = guards.indices.map { index ->
                val cells = columns.joinToString(" | ") { column ->
                    val (alone, unique) = column[index]
                    String.format(Locale.ROOT, "%,d | %,d", alone, unique)
                }
                "| ${guards[index].name} | $cells |"
            },
            outsideTheJvm = true,
        )
    }

    /** A figure without a command is a figure a reader has to trust. */
    @Test
    fun `every registered figure names its command`() {
        val missing = PublishedFigures.registered().filterValues { "\"\"" == it["command"].toString() }.keys
        assertEquals(emptySet(), missing)
    }

    private fun skip(id: String) =
        PublishedFigures.skipped(id, "fetch the external splits first, with tools/qqp-corpus and tools/external-corpus")

    private fun corpus(name: String): Corpus? = when (name) {
        "tuned" -> TUNED_CORPUS
        "held-out" -> HELD_OUT_CORPUS
        "validation" -> VALIDATION_CORPUS
        "qqp" -> QqpCorpus.corpus()
        else -> ExternalCorpus.corpus()
    }

    /**
     * One row of the corpus table. The tuned split prints words, because a rate on the split the guards
     * were fitted to is not a rate anybody should read.
     */
    private fun corpusRow(corpus: Corpus, caught: Int, kept: Int): String {
        if (corpus.standing.name == "IN_SAMPLE") {
            return "| ${corpus.name} | in-sample, not evidence | in-sample, not evidence |"
        }
        fun cell(part: Int, whole: Int) = String.format(
            Locale.ROOT, "%.0f%% ±%.0f (%d/%d)",
            100.0 * part / whole, ScoreInterval.wilson95(part, whole).halfWidthPoints, part, whole,
        )
        return "| ${corpus.name} | ${cell(caught, corpus.nearMisses.size)} | ${cell(kept, corpus.paraphrases.size)} |"
    }

    private fun score(guards: List<MatchGuard>, corpus: Corpus): Pair<Int, Int> =
        corpus.nearMisses.count { rejects(guards, it) } to corpus.paraphrases.count { !rejects(guards, it) }

    private fun rejects(guards: List<MatchGuard>, pair: CorpusPair): Boolean = guards.any {
        it.evaluate(pair.b, pair.a) is GuardVerdict.Reject || it.evaluate(pair.a, pair.b) is GuardVerdict.Reject
    }

    private companion object {
        private const val CORPUS_COMMAND =
            "./gradlew :kmemo-core:jvmTest --tests '*CorpusTest*' --tests '*QqpCorpusTest*' " +
                "--tests '*ExternalCorpusTest*'"
    }
}
