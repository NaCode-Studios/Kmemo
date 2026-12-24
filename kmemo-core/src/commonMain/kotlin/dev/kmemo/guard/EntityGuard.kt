package dev.kmemo.guard

/**
 * Rejects matches that talk about different named things.
 *
 * "What is the capital of Australia" and "what is the capital of Austria" differ by two letters and
 * one continent. Embedding models place them extremely close — both are capital-city questions
 * about a European-sounding place — which makes this the classic false hit. Capitalization is the
 * cheapest available signal that a token names something specific, so the guard compares the
 * capitalized words of the two prompts.
 *
 * Three rules keep it from misfiring:
 *
 * **The opening capital is ignored.** `What` in "What is Docker" is grammar, not an entity. Only
 * the first word is exempt — see [Text.entityTokens] for why treating every `.` `:` `;` as a
 * sentence boundary silently disables this guard on exactly the prompts it exists for.
 *
 * **It rejects on substitution, not on addition.** Each prompt must name something the other does
 * not: `Austria` here, `Australia` there. One prompt merely mentioning an extra entity is not
 * evidence of a different question — "What does SOLID stand for in OOP?" and "what does each letter
 * of SOLID mean in object oriented design?" want the same answer, and only one of them abbreviates.
 *
 * **Pronouns and initials do not count.** English capitalizes `I`, which would otherwise make every
 * first-person question look like it named something.
 */
public class EntityGuard private constructor(
    private val stopwords: Set<String>,
    private val sentenceOpeners: Set<String>,
    private val nonEntityCapitals: Set<String>,
    private val abbreviations: Set<String>,
    /** `null` compares names exactly, which is the default. See [forgiving]. */
    private val nameSuffixes: Set<String>?,
    private val capitalizesNouns: Boolean,
) : MatchGuard {

    /** The guard with English abbreviations. Use [from] to read every list from one pack. */
    public constructor(
        stopwords: Set<String> = Vocabulary.STOPWORDS,
        sentenceOpeners: Set<String> = Vocabulary.SENTENCE_OPENERS,
        nonEntityCapitals: Set<String> = Vocabulary.NON_ENTITY_CAPITALS,
    ) : this(
        stopwords, sentenceOpeners, nonEntityCapitals, Vocabulary.ABBREVIATIONS, null, false,
    )

    /** The English defaults, kept as a constructor compiled code can already refer to. */
    public constructor() : this(Vocabulary.STOPWORDS, Vocabulary.SENTENCE_OPENERS)

    override val name: String get() = "entity"

    override fun evaluate(query: String, candidate: String): GuardVerdict {
        val (onlyInQuery, onlyInCandidate) = swap(query, candidate, twoCapitals = capitalizesNouns)
            ?: nounSwap(query, candidate)
            ?: return GuardVerdict.Accept
        return GuardVerdict.Reject(
            "named entities swapped: query says $onlyInQuery where cached prompt says $onlyInCandidate",
        )
    }

    /**
     * In a language that capitalizes every noun, two rewordings of one question swap capitalized words
     * all the time. So the swap counts only where it is the whole difference, as between the capital of
     * `Österreich` and the capital of `Australien`.
     */
    private fun nounSwap(query: String, candidate: String): Pair<Set<String>, Set<String>>? {
        if (!capitalizesNouns) return null
        return swap(query, candidate, twoCapitals = false)
            ?.takeIf { (left, right) -> Text.differsOnlyBy(query, candidate, left + right, stopwords) }
    }

    /** The names each prompt has and the other lacks, or `null` unless both have some. */
    private fun swap(query: String, candidate: String, twoCapitals: Boolean): Pair<Set<String>, Set<String>>? {
        val queryEntities = entitiesOf(query, twoCapitals)
        val candidateEntities = entitiesOf(candidate, twoCapitals)
        if (queryEntities.isEmpty() || candidateEntities.isEmpty()) return null

        val onlyInQuery = missingFrom(candidate, queryEntities - candidateEntities)
        val onlyInCandidate = missingFrom(query, candidateEntities - queryEntities)
        return if (onlyInQuery.isEmpty() || onlyInCandidate.isEmpty()) null else onlyInQuery to onlyInCandidate
    }

    private fun entitiesOf(text: String, twoCapitals: Boolean): Set<String> =
        Text.entityTokens(text, sentenceOpeners, nonEntityCapitals, abbreviations, twoCapitals)

    /**
     * The [entities] that [other] does not spell out, nor, when the guard is [forgiving], name in
     * another case or form.
     *
     * A capitalized word opening [other] is not proof the name is there. The opening word is exempt from
     * being an entity, so in "Rome is north of Oslo" against "Oslo is north of Rome" each side has lost a
     * name to that exemption, and counting it as present would forgive the swap.
     */
    private fun missingFrom(other: String, entities: Set<String>): Set<String> {
        if (entities.isEmpty()) return entities
        val tokens = Text.tokens(other)
        val unnamed = if (nameSuffixes == null) {
            entities
        } else {
            val opensCapitalized = other.firstOrNull { it.isLetterOrDigit() }?.isUpperCase() == true
            val evidence = if (opensCapitalized) tokens.drop(1) else tokens
            entities.filterNotTo(LinkedHashSet()) { entity ->
                evidence.any { isSameName(entity, it, nameSuffixes) }
            }
        }
        return unnamed.filterNotTo(LinkedHashSet()) { isSpelledOutBy(it, tokens) }
    }

    /**
     * Whether [token] is [entity] in another case, or with one of [suffixes] added or removed.
     *
     * Below three letters neither test runs, because `US` is not the word `us`. The endings need a stem
     * of four and no digits: `M16` is not a form of `M1`.
     */
    private fun isSameName(entity: String, token: String, suffixes: Set<String>): Boolean {
        if (entity.length < MIN_NAME) return false
        if (entity == token) return true
        val (stem, longer) = if (entity.length <= token.length) entity to token else token to entity
        if (stem.length < MIN_NAME_STEM || longer.any { it.isDigit() }) return false
        return longer.startsWith(stem) && longer.substring(stem.length) in suffixes
    }

    /**
     * Whether some run of consecutive words in [tokens] has exactly the initials [acronym] is made of.
     *
     * An acronym and its expansion are the same thing, and the expansion is capitalized precisely
     * because it is a proper noun — so "What does GDPR require…" against "What does the General Data
     * Protection Regulation require…" looks like the strongest possible entity swap while being one
     * question. The test is structural: does some run of consecutive words on the other side have
     * these initials, in order?
     *
     * Two constraints keep the test from matching noise, and both are load-bearing. Initials alone
     * are extremely weak evidence: at two letters, `US` is "spelled out by" *use software* and `OS`
     * by *on servers*, so every `US`/`UK` and `OS`/`DB` swap would be waved through — and short
     * acronyms are most of what a cache actually sees. Three letters is the shortest length where a
     * chance match stops being routine.
     *
     * The matched words must also all be content words. Otherwise `API` finds *a programming
     * interface* and the guard disables itself on a stray article.
     */
    private fun isSpelledOutBy(acronym: String, tokens: List<String>): Boolean {
        if (acronym.length !in MIN_ACRONYM..MAX_ACRONYM) return false
        if (tokens.size < acronym.length) return false
        for (start in 0..tokens.size - acronym.length) {
            val run = tokens.subList(start, start + acronym.length)
            if (run.any { it in stopwords }) continue
            if (acronym.indices.all { run[it].firstOrNull() == acronym[it] }) return true
        }
        return false
    }

    public companion object {
        private const val MIN_ACRONYM = 3
        private const val MAX_ACRONYM = 6
        private const val MIN_NAME = 3
        private const val MIN_NAME_STEM = 4

        /** The guard reading every list it needs from [vocabulary]. */
        public fun from(vocabulary: GuardVocabulary): EntityGuard = EntityGuard(
            vocabulary.stopwords,
            vocabulary.sentenceOpeners,
            vocabulary.nonEntityCapitals,
            vocabulary.abbreviations,
            null,
            vocabulary.capitalizesNouns,
        )

        /**
         * This guard comparing a name as a name rather than as a spelling: `Hire` and `hire` are one
         * word, and `Indian` and `India` one country.
         *
         * On questions typed by the public the strict guard is often wrong on its own, because people
         * capitalize as they please. Forgiving that costs catches as well, on every external split, so
         * it is not the default: a wrong rejection is one model call and a wrong acceptance is a wrong
         * answer. [MatchGuards.publicQuestions] is the chain that opts in, and `docs/MEASUREMENTS.md`
         * publishes the trade.
         *
         * [GuardVocabulary.nameSuffixes] lists the endings. A one-letter difference is deliberately not
         * forgiven: `Gambia` and `Zambia` are one letter apart.
         */
        public fun forgiving(vocabulary: GuardVocabulary = GuardVocabulary.ENGLISH): EntityGuard = EntityGuard(
            vocabulary.stopwords,
            vocabulary.sentenceOpeners,
            vocabulary.nonEntityCapitals,
            vocabulary.abbreviations,
            vocabulary.nameSuffixes,
            vocabulary.capitalizesNouns,
        )
    }
}
