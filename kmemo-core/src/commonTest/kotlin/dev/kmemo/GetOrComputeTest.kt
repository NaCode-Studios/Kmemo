package dev.kmemo

import dev.kmemo.fixtures.CountingEmbedder
import dev.kmemo.fixtures.HashingEmbedder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** An answer that arrives with something to say about itself: what it cost, and whether to keep it. */
@OptIn(ExperimentalCoroutinesApi::class) // for the virtual clock
class GetOrComputeTest {

    private val question = "What is a semantic cache?"

    @Test
    fun `a computed answer comes back without a hit and a cached one with it`() = runTest {
        val cache = SemanticCache(HashingEmbedder())

        val first = cache.getOrCompute(question) { ComputedAnswer("A cache keyed by meaning.") }
        val second = cache.getOrCompute(question) { error("must not be called") }

        assertNull(first.hit)
        assertEquals("A cache keyed by meaning.", second.response)
        assertEquals(question, assertNotNull(second.hit).matchedPrompt)
    }

    @Test
    fun `what is known only after the call is kept with the answer`() = runTest {
        val cache = SemanticCache(
            HashingEmbedder(),
            prices = mapOf("default" to TokenPrices("USD", perOutputToken = 0.5)),
        )

        cache.getOrCompute(question) { ComputedAnswer("Yes.", mapOf("model" to "gpt-4o", "outputTokens" to "2")) }
        val hit = assertNotNull(cache.getOrCompute(question) { error("must not be called") }.hit)

        assertEquals("gpt-4o", hit.metadata["model"])
        assertEquals(1.0, cache.stats().savings.getValue("default").amount)
    }

    @Test
    fun `an answer marked not to be kept is returned and not cached`() = runTest {
        val cache = SemanticCache(HashingEmbedder(), exactCacheSize = 8)

        val first = cache.getOrCompute(question) { ComputedAnswer("cut o", cacheable = false) }
        val second = cache.getOrCompute(question) { ComputedAnswer("cut off no more") }

        assertEquals("cut o", first.response)
        assertEquals("cut off no more", second.response)
        assertEquals(1, cache.size())
    }

    @Test
    fun `the prompt is embedded once`() = runTest {
        val embedder = CountingEmbedder(HashingEmbedder())
        SemanticCache(embedder).getOrCompute(question) { ComputedAnswer("Yes.") }

        assertEquals(1, embedder.calls)
    }

    @Test
    fun `callers asking the same thing together wait for one answer`() = runTest {
        val cache = SemanticCache(HashingEmbedder())
        var calls = 0

        val answers = List(10) {
            async {
                cache.getOrCompute(question) {
                    calls++
                    delay(1_000)
                    ComputedAnswer("Yes.")
                }.response
            }
        }.awaitAll()

        assertEquals(1, calls)
        assertEquals(List(10) { "Yes." }, answers)
    }

    /**
     * Waiting is worth it only for an answer there will be. Ten callers whose answers nobody may reuse
     * would otherwise queue behind each other, one model call at a time.
     */
    @Test
    fun `callers do not queue for an answer that is not kept`() = runTest {
        val cache = SemanticCache(HashingEmbedder())

        List(10) {
            async {
                cache.getOrCompute(question) {
                    delay(1_000)
                    ComputedAnswer("call a tool", cacheable = false)
                }
            }
        }.awaitAll()

        assertEquals(2_000, currentTime, "one call to find out, then all the others together")
    }

    @Test
    fun `callers do queue again once the answer is one to keep`() = runTest {
        val cache = SemanticCache(HashingEmbedder())
        cache.getOrCompute(question) { ComputedAnswer("call a tool", cacheable = false) }
        val gate = CompletableDeferred<Unit>()
        var calls = 0

        val callers = List(5) {
            async {
                cache.getOrCompute(question) {
                    calls++
                    gate.await()
                    ComputedAnswer("Yes.")
                }
            }
        }
        delay(1)
        gate.complete(Unit)
        callers.awaitAll()

        assertEquals(1, calls)
    }

    @Test
    fun `a shadowed cache computes and reports no hit`() = runTest {
        val cache = SemanticCache(HashingEmbedder(), shadowThresholds = listOf(0.5))
        cache.getOrCompute(question) { ComputedAnswer("first") }

        val second = cache.getOrCompute(question) { ComputedAnswer("second") }

        assertEquals("second", second.response)
        assertNull(second.hit)
    }

    @Test
    fun `a shadowed cache does not keep an answer marked not to be`() = runTest {
        val cache = SemanticCache(HashingEmbedder(), shadowThresholds = listOf(0.5))
        cache.getOrCompute(question) { ComputedAnswer("cut o", cacheable = false) }

        assertEquals(0, cache.size())
    }

    @Test
    fun `an embedder that fails steps aside when told to`() = runTest {
        val cache = SemanticCache(
            Embedder { error("down") },
            embedFailurePolicy = EmbedFailurePolicy.FALL_BACK_TO_COMPUTE,
        )

        val answer = cache.getOrCompute(question) { ComputedAnswer("Yes.") }

        assertEquals("Yes.", answer.response)
        assertNull(answer.hit)
    }

    @Test
    fun `a tenant computes in its own space`() = runTest {
        val cache = SemanticCache(HashingEmbedder(), requireTenant = true)
        cache.forTenant("acme").getOrCompute(question, context = listOf("gpt-4o")) { ComputedAnswer("acme") }

        val other = cache.forTenant("globex").getOrCompute(question, context = listOf("gpt-4o")) {
            ComputedAnswer("globex")
        }

        assertEquals("globex", other.response)
    }
}
