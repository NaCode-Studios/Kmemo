package dev.kmemo.guard

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Every word list a guard reads comes from the pack it was built with.
 *
 * Three of them used to be private to the guard that read them, so an Italian pack still split sentences
 * on English abbreviations and looked for an English `than`. Each test here swaps one list and watches
 * the verdict change, which is the only proof that the list is read from where it is supposed to be.
 */
class VocabularyListsTest {

    private val english = GuardVocabulary.ENGLISH

    @Test
    fun `abbreviations come from the pack`() {
        val a = "Compare Python vs. Tell me about Rust"
        val b = "Compare Python vs. Tell me about Go"
        val plain = english.copy(abbreviations = emptySet(), sentenceOpeners = english.sentenceOpeners + "rust" + "go")
        val swapped = "Compare Python ca. Rust speed" to "Compare Python ca. Go speed"
        assertEquals(
            GuardVerdict.Accept,
            EntityGuard.from(plain).evaluate(swapped.first, swapped.second),
            "without the abbreviation the period opens a sentence and the capital is grammar",
        )
        assertTrue(
            EntityGuard.from(plain.copy(abbreviations = setOf("ca")))
                .evaluate(swapped.first, swapped.second) is GuardVerdict.Reject,
        )
        assertTrue(EntityGuard.from(english).evaluate(a, b) is GuardVerdict.Reject)
    }

    @Test
    fun `coordinators and comparators come from the pack`() {
        val pack = Vocabularies.GERMAN
        val listed = "Was ist besser, Redis oder Memcached" to "Was ist besser, Memcached oder Redis"
        assertEquals(GuardVerdict.Accept, DirectionGuard.from(pack).evaluate(listed.first, listed.second))
        assertTrue(
            DirectionGuard.from(pack.copy(coordinators = emptySet()))
                .evaluate(listed.first, listed.second) is GuardVerdict.Reject,
        )
        val ranked = "Ist Redis besser als Memcached" to "Ist Memcached besser als Redis"
        assertTrue(DirectionGuard.from(pack).evaluate(ranked.first, ranked.second) is GuardVerdict.Reject)
    }

    @Test
    fun `framing markers come from the pack`() {
        val pair = "how do I install pandas" to "how do I install pandas for my exam tomorrow"
        assertEquals(GuardVerdict.Accept, SubSpanGuard.from(english).evaluate(pair.first, pair.second))
        assertTrue(
            SubSpanGuard.from(english.copy(framingMarkers = emptySet()))
                .evaluate(pair.first, pair.second) is GuardVerdict.Reject,
        )
    }

    @Test
    fun `interchangeable words come from the pack`() {
        val pair = "which is the largest city in northern europe" to "which is the biggest city in northern europe"
        assertEquals(GuardVerdict.Accept, SubstitutionGuard.from(english).evaluate(pair.first, pair.second))
        assertTrue(
            SubstitutionGuard.from(english.copy(interchangeable = emptySet()))
                .evaluate(pair.first, pair.second) is GuardVerdict.Reject,
        )
    }

    /** A group holds generic words. A unit or a marker another guard reads would be a hole in it. */
    @Test
    fun `no interchangeable group merges what another guard tells apart`() {
        for (group in english.interchangeable) {
            assertTrue(group.none { it in english.units }, "a unit in $group")
            val markers = english.negationMarkers + english.temporalMarkers
            assertTrue(group.none { it in markers }, "a marker in $group")
            for ((x, y) in english.antonyms) {
                assertTrue(x !in group || y !in group, "$x and $y are opposites, in $group")
            }
        }
    }

    @Test
    fun `strict takes a pack like every other preset`() {
        val pair = "Come abilitare la cache" to "Come disabilitare la cache"
        val strict = MatchGuards.strict(Vocabularies.ITALIAN)
        assertTrue(strict.any { it.evaluate(pair.first, pair.second) is GuardVerdict.Reject })
        assertEquals(MatchGuards.strict().map { it.name }, MatchGuards.strict(english).map { it.name })
    }
}
