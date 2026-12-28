package dev.kmemo.store.hnsw

import dev.kmemo.CacheEntry
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

class HnswStoreInvalidationTest {

    /**
     * A graph left behind by the entries that were in it is found out by a vector of another length,
     * which is what an application stores after it changes the embedding model and clears the cache.
     */
    @Test
    fun `invalidating the last entry of a scope leaves nothing of it behind`() = runTest {
        val store = HnswStore()
        store.put(entry("old", floatArrayOf(1f, 0f, 0f)))
        store.invalidateByTag("everything")

        store.put(entry("new", floatArrayOf(1f, 0f)))

        assertEquals(listOf("new"), store.search("default", floatArrayOf(1f, 0f), limit = 5).map { it.entry.id })
    }

    @Test
    fun `invalidating some of a scope keeps the rest of it searchable`() = runTest {
        val store = HnswStore()
        store.put(entry("gone", floatArrayOf(1f, 0f)))
        store.put(entry("kept", floatArrayOf(0f, 1f), tags = emptySet()))
        store.invalidateByTag("everything")

        assertEquals(listOf("kept"), store.search("default", floatArrayOf(0f, 1f), limit = 5).map { it.entry.id })
    }

    private fun entry(id: String, embedding: FloatArray, tags: Set<String> = setOf("everything")) = CacheEntry(
        id = id,
        prompt = id,
        response = id,
        scope = "default",
        embedding = embedding,
        createdAt = Instant.fromEpochMilliseconds(0),
        tags = tags,
    )
}
