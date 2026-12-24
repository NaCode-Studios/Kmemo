package dev.kmemo.guard

import dev.kmemo.fixtures.Corpus
import dev.kmemo.fixtures.ExternalCorpus
import dev.kmemo.fixtures.HELD_OUT_CORPUS
import dev.kmemo.fixtures.LanguageCorpus
import dev.kmemo.fixtures.QqpCorpus
import dev.kmemo.fixtures.TUNED_CORPUS
import dev.kmemo.fixtures.VALIDATION_CORPUS
import java.io.File
import kotlin.test.Test

/**
 * Writes down what every guard says about every labelled pair, for `python/tests/test_against_kotlin.py`
 * to hold the Python package to.
 *
 * Two implementations can agree on every published rate and still disagree about the pairs, when their
 * mistakes cancel. So the comparison is of verdicts: one line per pair, with a bit per guard for the pair as
 * written and another set for the pair the other way round.
 */
class VerdictExportTest {

    @Test
    fun `write every verdict`() {
        FOLDER.deleteRecursively()
        FOLDER.mkdirs()
        val splits = listOf(
            TUNED_CORPUS to "$RESOURCES/near-miss-corpus.json",
            HELD_OUT_CORPUS to "$RESOURCES/held-out-corpus.json",
            VALIDATION_CORPUS to "$RESOURCES/validation-corpus.json",
            QqpCorpus.corpus() to "build/qqp-corpus/qqp-questions.json",
            ExternalCorpus.corpus() to "build/external-corpus/paws-wiki-test.json",
        )
        for ((corpus, path) in splits) if (corpus != null) write(corpus, path, "en")
        for (language in LanguageCorpus.LANGUAGES) {
            LanguageCorpus.corpus(language)?.let { write(it, "build/language-corpus/$language.json", language) }
        }
        // No labelled Italian was found, so its pack is held to agreement on German, which it reads as badly
        // here as it does in Python.
        LanguageCorpus.corpus("de")?.let { write(it, "build/language-corpus/de.json", "it") }
    }

    private fun write(corpus: Corpus, path: String, language: String) {
        val vocabulary = Vocabularies.forLanguage(language)
        val guards = MatchGuards.standard(vocabulary) +
            MatchGuards.publicQuestions(vocabulary).single { it.name == "entity" } +
            MatchGuards.shortQuestions(vocabulary).single { it.name == "substitution" }
        val lines = corpus.pairs.parallelStream().map { pair ->
            "${bits(guards, pair.a, pair.b)} ${bits(guards, pair.b, pair.a)}"
        }.toList()
        val header = "$path $language ${guards.dropLast(2).joinToString(",") { it.name }}"
        File(FOLDER, "${corpus.name}-$language.txt")
            .writeText((listOf(header) + lines).joinToString("\n", postfix = "\n"))
    }

    private fun bits(guards: List<MatchGuard>, query: String, candidate: String): String =
        guards.foldIndexed(0) { index, bits, guard ->
            if (guard.evaluate(query, candidate) is GuardVerdict.Reject) bits or (1 shl index) else bits
        }.toString(radix = 16)

    private companion object {
        private val FOLDER = File("build/verdicts")
        private const val RESOURCES = "kmemo-core/src/jvmTest/resources"
    }
}
