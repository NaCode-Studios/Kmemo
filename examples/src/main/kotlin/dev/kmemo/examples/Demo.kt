package dev.kmemo.examples

import dev.kmemo.CacheLookup
import dev.kmemo.CacheStore
import dev.kmemo.SemanticCache
import dev.kmemo.WarmEntry
import dev.kmemo.embedder.local.LocalEmbedder
import dev.kmemo.semanticCache
import dev.kmemo.store.InMemoryStore
import dev.kmemo.store.redis.RedisStore
import io.lettuce.core.RedisClient
import kotlinx.coroutines.runBlocking
import java.util.Locale

// A cache in front of a small FAQ: a rewording is served, a question that differs by one number is not.
// The embedding model runs in this process, so `./gradlew :examples:run` needs no key and no network.
// Set KMEMO_REDIS_URL to keep the entries in Redis instead of memory; docker-compose.yml starts one.

/** The FAQ the cache is warmed with. */
internal val faq: List<WarmEntry> = listOf(
    WarmEntry("What causes jet lag?", "Your body clock is still on the time you left."),
    WarmEntry(
        "Monthly payment on a 300000 mortgage at 6 percent over 30 years?",
        "1,799 dollars a month.",
    ),
    WarmEntry(
        "How do I enable two-factor authentication on GitHub?",
        "Settings, Password and authentication, Enable two-factor authentication.",
    ),
)

/** What is asked, in the order the README shows it. */
internal val questions: List<String> = listOf(
    "Why do people get jet lag?",
    "Monthly payment on a 300000 mortgage at 6 percent over 15 years?",
    "What is the best sourdough recipe?",
)

internal fun demoCache(store: CacheStore): SemanticCache = semanticCache(LocalEmbedder()) {
    this.store = store
    threshold = LocalEmbedder.THRESHOLD
}

/** Redis when `KMEMO_REDIS_URL` is set, memory otherwise. */
private fun demoStore(): CacheStore {
    val redisUrl = System.getenv("KMEMO_REDIS_URL")
    return if (redisUrl.isNullOrBlank()) InMemoryStore() else RedisStore(RedisClient.create(redisUrl))
}

internal suspend fun describe(cache: SemanticCache, prompt: String): String =
    when (val found = cache.lookup(prompt)) {
        is CacheLookup.Hit ->
            "HIT   $prompt\n      ${found.response} (similarity ${found.similarity.rounded()})"
        is CacheLookup.Miss ->
            "MISS  $prompt\n      ${found.reason}: ${found.detail} (similarity ${found.bestSimilarity?.rounded()})"
    }

private fun Double.rounded(): String = String.format(Locale.ROOT, "%.3f", this)

fun main(): Unit = runBlocking {
    val store = demoStore()
    try {
        val cache = demoCache(store)
        cache.warm(faq)
        for (question in questions) println(describe(cache, question))
    } finally {
        (store as? AutoCloseable)?.close()
    }
}
