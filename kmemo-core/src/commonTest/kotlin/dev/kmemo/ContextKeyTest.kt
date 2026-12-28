package dev.kmemo

import dev.kmemo.fixtures.HashingEmbedder
import dev.kmemo.guard.MatchGuards
import dev.kmemo.store.EncryptedStore
import dev.kmemo.store.InMemoryStore
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What a turn was asked after is compared exactly, and only the turn itself by meaning.
 *
 * Folding the context into the embedded text did the opposite of what it was for. The part two prompts
 * share is the longest part, so it is what the vector describes, and two unrelated questions behind one
 * long preamble scored above any threshold worth running.
 */
class ContextKeyTest {

    private val preamble = listOf(
        "You are the support assistant of an online shop that sells outdoor clothing. Answer in a friendly " +
            "and professional tone, and keep every answer under one hundred words. Never promise a delivery " +
            "date, and never give legal or medical advice to a customer. When you do not know the answer, " +
            "say so and offer to open a ticket with the support team.",
    )

    private val refunds = "What is your refund policy?"
    private val password = "How do I reset my password?"

    private fun cache(
        store: CacheStore = InMemoryStore(),
        listeners: List<CacheListener> = emptyList(),
        thresholds: Map<String, Double> = emptyMap(),
        exactCacheSize: Int = 0,
    ) = SemanticCache(
        HashingEmbedder(dimensions = 512),
        store = store,
        listeners = listeners,
        thresholds = thresholds,
        exactCacheSize = exactCacheSize,
    )

    @Test
    fun `two questions behind one long context are two questions`() = runTest {
        val cache = cache()
        cache.getOrPut(password, context = preamble) { "use the link on the sign in page" }

        assertEquals("thirty days", cache.getOrPut(refunds, context = preamble) { "thirty days" })
    }

    @Test
    fun `a question asked in other words still matches behind the same context`() = runTest {
        // No guards, because the point is what is compared rather than who refuses it.
        val cache = SemanticCache(HashingEmbedder(512), threshold = 0.8, guards = MatchGuards.none())
        cache.getOrPut("What is your refund policy?", context = preamble) { "thirty days" }

        assertEquals("thirty days", cache.get("what is your policy, refund?", context = preamble))
    }

    @Test
    fun `a context that differs by one word is another context`() = runTest {
        val cache = SemanticCache(HashingEmbedder(512), threshold = 0.5, guards = MatchGuards.none())
        cache.getOrPut(refunds, context = preamble) { "thirty days" }

        assertNull(cache.get(refunds, context = preamble.map { it.replace("friendly", "formal") }))
    }

    @Test
    fun `where one part of the context ends and the next begins is part of it`() = runTest {
        val cache = cache()
        cache.getOrPut(refunds, context = listOf("a", "b")) { "thirty days" }

        assertNull(cache.get(refunds, context = listOf("a\nb")))
        assertNull(cache.get(refunds, context = listOf("ab")))
        assertNull(cache.get(refunds, context = listOf("b", "a")))
        assertNull(cache.get(refunds, context = listOf("a", "b", "")))
    }

    @Test
    fun `the entry keeps the question and none of the context`() = runTest {
        val cache = cache()
        cache.getOrPut(refunds, context = preamble) { "thirty days" }

        val hit = assertIs<CacheLookup.Hit>(cache.lookup(refunds, context = preamble))
        assertEquals(refunds, hit.matchedPrompt)
    }

    // --- What a scope still covers -----------------------------------------------------------------

    @Test
    fun `clearing a scope clears what was keyed on a context in it`() = runTest {
        val cache = cache(exactCacheSize = 16)
        cache.getOrPut(refunds, context = preamble, scope = "support") { "thirty days" }
        cache.getOrPut(refunds, context = preamble, scope = "sales") { "ask support" }

        cache.clear("support")

        assertNull(cache.get(refunds, scope = "support", context = preamble))
        assertEquals("ask support", cache.get(refunds, scope = "sales", context = preamble))
    }

    @Test
    fun `the size of a scope counts what was keyed on a context in it`() = runTest {
        val cache = cache()
        cache.put("What are your opening hours?", "nine to five", scope = "support")
        cache.getOrPut(refunds, context = preamble, scope = "support") { "thirty days" }
        cache.getOrPut(refunds, context = preamble, scope = "sales") { "ask support" }

        assertEquals(2, cache.size("support"))
        assertEquals(3, cache.size())
    }

    @Test
    fun `a tag dropped in a scope reaches what was keyed on a context in it`() = runTest {
        val cache = cache(exactCacheSize = 16)
        val tags = setOf("returns")
        cache.getOrPut(refunds, context = preamble, tags = tags, scope = "support") { "thirty days" }
        cache.getOrPut(refunds, context = preamble, tags = tags, scope = "sales") { "ask support" }

        assertEquals(1, cache.invalidateByTag("returns", scope = "support"))

        assertNull(cache.get(refunds, scope = "support", context = preamble))
        assertEquals("ask support", cache.get(refunds, scope = "sales", context = preamble))
    }

    @Test
    fun `the threshold and the price of a scope apply behind a context`() = runTest {
        val cache = SemanticCache(
            HashingEmbedder(512),
            guards = MatchGuards.none(),
            thresholds = mapOf("lenient" to 0.5),
            prices = mapOf("lenient" to TokenPrices("USD", perCall = 0.01)),
        )
        cache.getOrPut(refunds, context = preamble, scope = "lenient") { "thirty days" }

        val again = cache.getOrPut("your refund policy", context = preamble, scope = "lenient") { "unreachable" }

        assertEquals("thirty days", again)
        assertEquals(1, cache.stats().savings.getValue("lenient").hits)
        assertEquals(0.5, cache.explain(refunds, scope = "lenient", context = preamble).threshold)
    }

    @Test
    fun `events name the scope and never the partition a context opened in it`() = runTest {
        val scopes = mutableSetOf<String>()
        val listener = CacheListener { event ->
            when (event) {
                is CacheEvent.Hit -> scopes += event.scope
                is CacheEvent.Miss -> scopes += event.scope
                is CacheEvent.Write -> scopes += event.scope
                is CacheEvent.Eviction -> scopes += event.scope
                else -> Unit
            }
        }
        val cache = cache(InMemoryStore(maxEntries = 1, listener = listener), listOf(listener))
        cache.getOrPut(refunds, context = preamble, scope = "support") { "thirty days" }
        cache.getOrPut(refunds, context = preamble, scope = "support") { "unreachable" }
        cache.getOrPut(password, context = preamble, scope = "support") { "use the link" }

        assertEquals(setOf("support"), scopes)
    }

    @Test
    fun `a cipher keyed by scope is given the scope`() = runTest {
        val seen = mutableSetOf<String>()
        val cipher = object : EntryCipher {
            private var nonce = 0
            override suspend fun encrypt(plaintext: String, scope: String): String {
                seen += scope
                return "${nonce++}|$plaintext"
            }

            override suspend fun decrypt(ciphertext: String, scope: String): String {
                seen += scope
                return ciphertext.substringAfter('|')
            }
        }
        val cache = cache(EncryptedStore(InMemoryStore(), cipher))
        cache.getOrPut(refunds, context = preamble, scope = "support") { "thirty days" }

        assertEquals("thirty days", cache.get(refunds, scope = "support", context = preamble))
        assertEquals(setOf("support"), seen)
    }

    @Test
    fun `a tenant and a context isolate together`() = runTest {
        val cache = SemanticCache(HashingEmbedder(512), requireTenant = true)
        val acme = cache.forTenant("acme")
        val globex = cache.forTenant("globex")
        acme.getOrPut(refunds, context = preamble) { "acme: thirty days" }

        assertNull(globex.get(refunds, context = preamble))
        assertEquals("acme: thirty days", acme.get(refunds, context = preamble))
        assertEquals(1, acme.size())

        acme.clear()

        assertNull(acme.get(refunds, context = preamble))
    }

    // --- Stores that cannot reach a tag ------------------------------------------------------------

    /** A store written before tags: it keeps them on the entry and cannot query them. */
    private class TaglessStore(private val delegate: CacheStore = InMemoryStore()) : CacheStore {
        override suspend fun put(entry: CacheEntry) = delegate.put(entry)
        override suspend fun search(scope: String, embedding: FloatArray, limit: Int) =
            delegate.search(scope, embedding, limit)

        override suspend fun remove(id: String) = delegate.remove(id)
        override suspend fun clear(scope: String?) = delegate.clear(scope)
        override suspend fun size(scope: String?) = delegate.size(scope)
    }

    @Test
    fun `a store without tags clears a scope as it always did`() = runTest {
        val cache = cache(TaglessStore())
        cache.put(refunds, "thirty days", scope = "support")

        assertEquals(1, cache.size("support"))
        cache.clear("support")

        assertEquals(0, cache.size("support"))
    }

    @Test
    fun `a store without tags refuses to clear what it cannot find`() = runTest {
        val cache = cache(TaglessStore())
        cache.getOrPut(refunds, context = preamble, scope = "support") { "thirty days" }

        assertTrue(runCatching { cache.clear("support") }.exceptionOrNull() is UnsupportedOperationException)
        assertTrue(runCatching { cache.size("support") }.exceptionOrNull() is UnsupportedOperationException)
    }
}
