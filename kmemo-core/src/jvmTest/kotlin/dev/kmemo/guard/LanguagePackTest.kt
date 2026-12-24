package dev.kmemo.guard

import dev.kmemo.figures.PublishedFigures
import dev.kmemo.fixtures.Corpus
import dev.kmemo.fixtures.CorpusPair
import dev.kmemo.fixtures.LanguageCorpus
import kotlin.test.Test

/** What reading a language with its own word lists is worth, against reading it with the English ones. */
class LanguagePackTest {

    @Test
    fun `publish the languages`() {
        val corpora = LanguageCorpus.LANGUAGES.associateWith { language ->
            LanguageCorpus.corpus(language)
                ?: return PublishedFigures.skipped("guards.languages", "the language corpora are not fetched")
        }
        PublishedFigures.check(
            id = "guards.languages",
            command = "./gradlew :kmemo-core:jvmTest --tests '*LanguagePackTest*'",
            claims = corpora.map { (language, corpus) ->
                val english = measure(corpus, MatchGuards.standard())
                val own = measure(corpus, MatchGuards.standard(language))
                "| ${NAMES.getValue(language)} | ${english.first} → ${own.first} of ${corpus.nearMisses.size} | " +
                    "${english.second} → ${own.second} of ${corpus.paraphrases.size} |"
            },
        )
    }

    private fun measure(corpus: Corpus, guards: List<MatchGuard>): Pair<Int, Int> =
        corpus.nearMisses.count { rejects(guards, it) } to corpus.paraphrases.count { !rejects(guards, it) }

    private fun rejects(guards: List<MatchGuard>, pair: CorpusPair): Boolean = guards.any {
        it.evaluate(pair.a, pair.b) is GuardVerdict.Reject || it.evaluate(pair.b, pair.a) is GuardVerdict.Reject
    }

    private companion object {
        private val NAMES = mapOf("de" to "German", "es" to "Spanish", "fr" to "French")
    }
}
