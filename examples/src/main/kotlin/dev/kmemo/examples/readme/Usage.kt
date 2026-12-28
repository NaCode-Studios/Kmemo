package dev.kmemo.examples.readme

import dev.kmemo.CacheLookup
import dev.kmemo.ComputedAnswer
import dev.kmemo.Embedder
import dev.kmemo.MissReason
import dev.kmemo.ResponseCodec
import dev.kmemo.SemanticCache
import dev.kmemo.TokenPrices
import dev.kmemo.calibration.PolicyCalibrator
import dev.kmemo.calibration.PromptPair
import dev.kmemo.guard.MatchGuards
import dev.kmemo.micrometer.KmemoMetrics
import dev.kmemo.semanticCache
import dev.kmemo.slf4j.Slf4jCacheListener
import dev.kmemo.store.InMemoryStore
import io.micrometer.core.instrument.MeterRegistry
import kotlinx.coroutines.flow.Flow
import kotlin.time.Duration.Companion.hours

// The samples of README.md, compiled. `ReadmeSamplesTest` holds each block of the README to the region
// here with the same text, so a sample that stops compiling cannot stay in the document.

internal interface Provider {
    suspend fun embed(text: String): FloatArray
    suspend fun complete(prompt: String): String
    suspend fun chat(prompt: String): Reply
    fun stream(prompt: String): Flow<String>
    suspend fun extractWeather(prompt: String): Weather
}

internal class Reply(val text: String, val outputTokens: Int, val finishReason: String)

internal class Weather(val city: String, val celsius: Double)

internal fun production(openAi: Provider): SemanticCache {
    // region cache
    val cache = semanticCache(Embedder { text -> openAi.embed(text) }) {
        store = InMemoryStore(maxEntries = 10_000, ttl = 1.hours)
        threshold = 0.95
    }
    // endregion
    return cache
}

internal suspend fun call(cache: SemanticCache, llm: Provider, prompt: String): String {
    // region call
    val answer = cache.getOrPut(prompt) { llm.complete(it) }
    // endregion
    return answer
}

internal suspend fun miss(cache: SemanticCache, prompt: String): String {
    // region miss
    val advice = when (val result = cache.lookup(prompt)) {
        is CacheLookup.Hit -> "served from \"${result.matchedPrompt}\""
        is CacheLookup.Miss -> when (result.reason) {
            MissReason.BELOW_THRESHOLD -> "nothing close enough: ${result.bestSimilarity}"
            MissReason.REJECTED_BY_GUARD -> "close, and refused: ${result.detail}"
            else -> "nothing to compare with: ${result.reason}"
        }
    }
    // endregion
    return advice
}

internal suspend fun context(
    cache: SemanticCache,
    llm: Provider,
    model: String,
    systemPrompt: String,
    earlierTurns: List<String>,
    question: String,
) {
    // region context
    cache.getOrPut(question, context = listOf(model, systemPrompt) + earlierTurns) { llm.complete(it) }
    // endregion
}

internal class Request(val customerId: String, val prompt: String)

internal suspend fun tenant(embedder: Embedder, llm: Provider, request: Request) {
    // region tenant
    val cache = semanticCache(embedder) { requireTenant = true }

    cache.forTenant(request.customerId).getOrPut(request.prompt) { llm.complete(it) }
    // endregion
}

internal suspend fun calibrate(embedder: Embedder, labelledPairs: List<PromptPair>): SemanticCache {
    // region calibrate
    val report = PolicyCalibrator(embedder).calibrate(labelledPairs, maxWrongShare = 0.02)
    println(report.summary())

    val cache = semanticCache(embedder) {
        use(report.policy ?: error("no setting stays under 2% wrong on these pairs"))
    }
    // endregion
    return cache
}

internal fun presets(embedder: Embedder) {
    // region guards
    semanticCache(embedder) { guards = MatchGuards.standard("it") }     // Italian, Spanish, German, French
    semanticCache(embedder) { guards = MatchGuards.publicQuestions() }  // questions typed in a hurry
    semanticCache(embedder) { guards = MatchGuards.longPrompts() }      // prompts that carry a document
    semanticCache(embedder) { guards = MatchGuards.none() }             // the threshold alone
    // endregion
}

internal suspend fun typed(cache: SemanticCache, llm: Provider, weatherCodec: ResponseCodec<Weather>, prompt: String) {
    // region typed
    val weather: Weather = cache.getOrPut(prompt, weatherCodec) { llm.extractWeather(it) }

    cache.getOrPutStreaming(prompt) { llm.stream(it) }.collect { print(it) }
    // endregion
    println(weather.city)
}

internal fun observed(embedder: Embedder, registry: MeterRegistry): Any? {
    // region observe
    val cache = semanticCache(embedder) {
        listeners = listOf(KmemoMetrics().also { it.bindTo(registry) }, Slf4jCacheListener())
        prices["gpt-4o"] = TokenPrices(currency = "USD", perOutputToken = 10.00 / 1_000_000)
    }

    cache.stats().savings["gpt-4o"]   // amount, currency, hits, tokens
    // endregion
    return cache.stats().savings["gpt-4o"]
}

internal suspend fun cost(cache: SemanticCache, llm: Provider, prompt: String) {
    // region cost
    cache.getOrCompute(prompt, scope = "gpt-4o") {
        val reply = llm.chat(it)
        ComputedAnswer(
            response = reply.text,
            metadata = mapOf("outputTokens" to reply.outputTokens.toString()),
            cacheable = reply.finishReason == "stop",
        )
    }
    // endregion
}
