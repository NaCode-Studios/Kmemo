package dev.kmemo.examples.readme

// region first
import dev.kmemo.CacheLookup
import dev.kmemo.embedder.local.LocalEmbedder
import dev.kmemo.semanticCache

suspend fun main() {
    val cache = semanticCache(LocalEmbedder()) { threshold = LocalEmbedder.THRESHOLD }

    cache.put("What causes jet lag?", "Your body clock is still on the time you left.")
    cache.put("Monthly payment on a 300000 mortgage at 6 percent over 30 years?", "1,799 dollars")

    val prompts = listOf(
        "Why do people get jet lag?",
        "Monthly payment on a 300000 mortgage at 6 percent over 15 years?",
    )
    for (prompt in prompts) {
        when (val found = cache.lookup(prompt)) {
            is CacheLookup.Hit -> println("from the cache: ${found.response}")
            is CacheLookup.Miss -> println("ask the model: ${found.detail}")
        }
    }
}
// endregion
