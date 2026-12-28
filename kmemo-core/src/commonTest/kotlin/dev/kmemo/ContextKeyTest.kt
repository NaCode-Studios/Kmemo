package dev.kmemo

import dev.kmemo.fixtures.HashingEmbedder
import dev.kmemo.guard.MatchGuards
import dev.kmemo.internal.ContextPartition
import dev.kmemo.store.EncryptedStore
import dev.kmemo.store.InMemoryStore
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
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

    /**
     * Refused on the way in, because on the way out it is too late: the cache that clears the scope may be
     * in another process than the one that filled it, with no way to know there is something to find.
     */
    @Test
    fun `a store without tags refuses a context before anything is paid for`() = runTest {
        val cache = cache(TaglessStore())
        var calls = 0

        val refused = runCatching {
            cache.getOrPut(refunds, context = preamble, scope = "support") { "answer ${++calls}" }
        }.exceptionOrNull()

        assertIs<UnsupportedOperationException>(refused)
        assertEquals(0, calls)
        assertEquals(0, cache.size())
    }

    @Test
    fun `a store that cannot count by tag says so to every cache that uses it`() = runTest {
        val store = UncountableStore()
        cache(store).getOrPut(refunds, context = preamble, scope = "support") { "thirty days" }
        val restarted = cache(store)

        assertIs<UnsupportedOperationException>(runCatching { restarted.size("support") }.exceptionOrNull())
        restarted.clear("support")

        assertEquals(0, restarted.size())
    }

    @Test
    fun `a store that is down for a moment is not taken for one without tags`() = runTest {
        val store = FlakyStore()
        val cache = cache(store)
        store.down = true
        assertIs<IllegalStateException>(
            runCatching { cache.getOrPut(refunds, context = preamble) { "never" } }.exceptionOrNull(),
        )
        store.down = false

        assertEquals("thirty days", cache.getOrPut(refunds, context = preamble) { "thirty days" })
        assertEquals("thirty days", cache.getOrPut(refunds, context = preamble) { "unreachable" })
    }

    /** A store written for 2.4, when finding a tag meant invalidating it and nothing counted by one. */
    private class UncountableStore(private val delegate: InMemoryStore = InMemoryStore()) : CacheStore by delegate {
        override suspend fun sizeByTag(tag: String): Int = throw UnsupportedOperationException("not here")
    }

    private class FlakyStore(private val delegate: InMemoryStore = InMemoryStore()) : CacheStore by delegate {
        var down = false
        override suspend fun invalidateByTag(tag: String, scope: String?): Int {
            check(!down) { "connection refused" }
            return delegate.invalidateByTag(tag, scope)
        }
    }

    // --- Scopes that look like a partition ----------------------------------------------------------

    /** `user#` and an MD5 is a scope people do write, and it has nothing to do with the scope `user`. */
    @Test
    fun `a scope that ends in a hash is a scope of its own`() = runTest {
        val hashed = "user#5d41402abc4b2a76b9719d911017c592"
        val events = mutableListOf<CacheEvent>()
        val cache = cache(listeners = listOf(CacheListener { events += it }))
        cache.getOrPut(refunds, scope = hashed) { "thirty days" }

        cache.clear("user")

        assertEquals("thirty days", cache.get(refunds, scope = hashed))
        assertEquals(setOf(hashed), events.map { it.scope }.toSet())
    }

    /** Or whoever chooses a scope could read, or clear, what was filed under a context they never gave. */
    @Test
    fun `a scope cannot spell the partition a context opens`() = runTest {
        val store = InMemoryStore()
        val cache = cache(store)
        cache.getOrPut(refunds, context = preamble, scope = "support") { "thirty days" }
        val spelled = ContextPartition.of("support", preamble)

        val attempts = mapOf<String, suspend () -> Any?>(
            "get" to { cache.get(refunds, spelled) },
            "explain" to { cache.explain(refunds, spelled) },
            "put" to { cache.put(refunds, "never", spelled) },
            "getOrPut" to { cache.getOrPut(refunds, spelled) { "never" } },
            "getOrPut with a codec" to { cache.getOrPut(refunds, StringCodec, spelled) { "never" } },
            "getOrCompute" to { cache.getOrCompute(refunds, scope = spelled) { ComputedAnswer("never") } },
            "getOrPutAll" to { cache.getOrPutAll(listOf(refunds), spelled) { "never" } },
            "getOrPutStreaming" to { cache.getOrPutStreaming(refunds, spelled) { flowOf("never") }.toList() },
            "warm" to { cache.warm(listOf(WarmEntry(refunds, "never", spelled))) },
            "clear" to { cache.clear(spelled) },
            "size" to { cache.size(spelled) },
            "invalidateByTag" to { cache.invalidateByTag("any", spelled) },
            "a tenant's view" to { cache.forTenant("acme").get(refunds, spelled) },
        )
        for ((name, attempt) in attempts) {
            assertIs<IllegalArgumentException>(runCatching { attempt() }.exceptionOrNull(), name)
        }
        assertEquals(1, cache.size("support"))
    }

    private object StringCodec : ResponseCodec<String> {
        override fun encode(value: String): String = value
        override fun decode(text: String): String = text
    }
}
