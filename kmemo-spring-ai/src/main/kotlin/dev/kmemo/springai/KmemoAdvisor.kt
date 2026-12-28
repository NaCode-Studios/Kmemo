package dev.kmemo.springai

import dev.kmemo.ComputedAnswer
import dev.kmemo.SemanticCache
import dev.kmemo.ServedAnswer
import kotlinx.coroutines.runBlocking
import org.springframework.ai.chat.client.ChatClientRequest
import org.springframework.ai.chat.client.ChatClientResponse
import org.springframework.ai.chat.client.advisor.api.CallAdvisor
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain
import org.springframework.ai.chat.client.advisor.api.StreamAdvisor
import org.springframework.ai.chat.client.advisor.api.StreamAdvisorChain
import org.springframework.ai.chat.messages.AssistantMessage
import org.springframework.ai.chat.messages.UserMessage
import org.springframework.ai.chat.metadata.ChatGenerationMetadata
import org.springframework.ai.chat.metadata.ChatResponseMetadata
import org.springframework.ai.chat.model.ChatResponse
import org.springframework.ai.chat.model.Generation
import reactor.core.publisher.Flux

/**
 * A caching [org.springframework.ai.chat.client.advisor.api.Advisor] for Spring AI's `ChatClient`,
 * backed by a [SemanticCache].
 *
 * Register it and a question that means the same as an earlier one is served from the cache, with
 * kmemo's guards keeping the exchange rate for `250 USD` from being served to someone who asked about
 * `100`.
 *
 * ```kotlin
 * val chatClient = ChatClient.builder(chatModel)
 *     .defaultAdvisors(KmemoAdvisor(cache))
 *     .build()
 * ```
 *
 * ### What is compared
 *
 * The question, which is the text of the last message, is compared by meaning. Everything else the
 * answer depends on has to be identical: the model and its options, the system prompt, the earlier
 * messages, the tools, the output format, the images and the advisor parameters. [contextOf] is the
 * list. Two clients on two models can therefore share one cache, and a long system prompt does not make
 * two unrelated questions look alike.
 *
 * Something that changes on every call, such as the time in a system prompt, means nothing is ever
 * served. Take it out with [context]:
 *
 * ```kotlin
 * KmemoAdvisor(cache, context = { request ->
 *     KmemoAdvisor.contextOf(request)?.map { it.replace(currentTime, "") }
 * })
 * ```
 *
 * ### What is kept
 *
 * An answer is cached when it is one complete text. One cut off at the token limit, stopped by a content
 * filter or asking for a tool goes back to the caller and is not kept, and neither is an answer built on
 * tool results. The token counts are stored with the answer, so `prices` on the cache turns every hit
 * into money saved.
 *
 * ### Where it goes in the chain
 *
 * The default [order] is after Spring AI's chat memory and tool advisors, which is where it belongs.
 * Put it after an advisor that may refuse a question, so that a refusal is never cached, and before one
 * that adds retrieved documents to the question, which would otherwise be compared along with it.
 *
 * Only the blocking `call()` path is cached; `stream()` passes straight through, so the advisor is safe
 * to register on a client used both ways. The cache is a `suspend` API and the advisor SPI is blocking,
 * so lookups run inside `runBlocking` on the calling request thread.
 *
 * @param cache the semantic cache to serve from.
 * @param context what has to be identical besides the question.
 * @param order the advisor's order in the chain.
 * @param scope who shares answers: a tenant, a locale, a product. [SemanticCache.DEFAULT_SCOPE] by
 *   default. The model and the system prompt are already accounted for. Name the model here only to give
 *   it a threshold or a price of its own.
 */
public class KmemoAdvisor @JvmOverloads constructor(
    private val cache: SemanticCache,
    private val context: RequestContext,
    private val order: Int = 0,
    private val scope: (ChatClientRequest) -> String = { SemanticCache.DEFAULT_SCOPE },
) : CallAdvisor, StreamAdvisor {

    /** The advisor to start with: [contextOf] decides what has to be identical. */
    @JvmOverloads
    public constructor(
        cache: SemanticCache,
        order: Int = 0,
        scope: (ChatClientRequest) -> String = { SemanticCache.DEFAULT_SCOPE },
    ) : this(cache, RequestContext(::contextOf), order, scope)

    override fun getName(): String = "kmemo"

    override fun getOrder(): Int = order

    override fun adviseCall(request: ChatClientRequest, chain: CallAdvisorChain): ChatClientResponse {
        val question = questionOf(request)?.text ?: return chain.nextCall(request)
        val context = context.of(request) ?: return chain.nextCall(request)
        val scope = scope(request)
        return CallsInProgress.enter(listOf(cache, scope, question, context), nested = { chain.nextCall(request) }) {
            var live: ChatClientResponse? = null
            val served = runBlocking {
                cache.getOrCompute(question, context, scope = scope) {
                    chain.nextCall(request).also { live = it }.chatResponse().toComputedAnswer()
                }
            }
            live ?: cachedResponse(served, request)
        }
    }

    /** Streaming is not cached; the request passes straight through the chain. */
    override fun adviseStream(
        request: ChatClientRequest,
        chain: StreamAdvisorChain,
    ): Flux<ChatClientResponse> = chain.nextStream(request)

    private fun cachedResponse(served: ServedAnswer, request: ChatClientRequest): ChatClientResponse {
        val stored = served.hit?.metadata.orEmpty()
        val generation = ChatGenerationMetadata.builder().finishReason(stored[FINISH_REASON]).build()
        val metadata = ChatResponseMetadata.builder().apply { stored[MODEL]?.let(::model) }.build()
        // Spring AI 2.0 marks the response context non-null-valued, while request.context() is nullable-
        // valued; the builder's context(Map<String, ? extends Object>) accepts it without an unchecked cast.
        return ChatClientResponse.builder()
            .chatResponse(ChatResponse(listOf(Generation(AssistantMessage(served.response), generation)), metadata))
            .context(request.context())
            .build()
    }

    public companion object {

        /**
         * Everything in [request] an answer depends on besides the question, one entry per setting or
         * message, or `null` when the request does not end with a question that could be cached or holds
         * something too large to compare.
         *
         * Settings read `option:model="gpt-4o"`, advisor parameters `param:name="value"` and messages
         * `system:You are...`, so an entry can be dropped or rewritten by its beginning. Settings that say
         * who is calling and how the call is made (the API key, the end user, timeouts, retries) are left
         * out, and so is the id of the conversation, whose messages are all here.
         */
        @JvmStatic
        public fun contextOf(request: ChatClientRequest): List<String>? {
            val question = questionOf(request) ?: return null
            return unlessTooLarge {
                buildList {
                    request.prompt().options?.let { addAll(describeOptions(it)) }
                    addAll(describeParameters(request.context()))
                    request.prompt().instructions.dropLast(1).forEach { addAll(describeMessage(it)) }
                    addAll(describeMedia(question))
                }
            }
        }

        private fun questionOf(request: ChatClientRequest): UserMessage? =
            (request.prompt().instructions.lastOrNull() as? UserMessage)?.takeUnless { it.text.isNullOrBlank() }
    }
}

private const val MODEL = "model"
private const val FINISH_REASON = "finishReason"

/** The ways providers spell "I had nothing more to say", without case and punctuation. */
private val COMPLETE = setOf("stop", "endturn", "stopsequence", "complete", "completed", "eos", "eostoken")

private fun ChatResponse?.toComputedAnswer(): ComputedAnswer {
    val generation = this?.results?.singleOrNull()
    val message = generation?.output
    val text = message?.text
    if (text.isNullOrBlank()) return ComputedAnswer("", cacheable = false)

    val finishReason = generation.metadata.finishReason.orEmpty()
    val complete = finishReason.isBlank() || finishReason.lowercase().filter(Char::isLetter) in COMPLETE
    return ComputedAnswer(
        response = text,
        metadata = buildMap {
            val response = this@toComputedAnswer.metadata
            // A provider that says nothing about these leaves an empty name and zeros.
            if (response.model.isNotBlank()) put(MODEL, response.model)
            if (response.usage.promptTokens > 0) put("inputTokens", "${response.usage.promptTokens}")
            if (response.usage.completionTokens > 0) put("outputTokens", "${response.usage.completionTokens}")
            if (finishReason.isNotBlank()) put(FINISH_REASON, finishReason)
        },
        cacheable = complete && !message.hasToolCalls() && message.media.isEmpty(),
    )
}
