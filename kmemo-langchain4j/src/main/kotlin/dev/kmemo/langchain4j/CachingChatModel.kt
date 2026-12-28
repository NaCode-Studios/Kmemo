package dev.kmemo.langchain4j

import dev.kmemo.ComputedAnswer
import dev.kmemo.SemanticCache
import dev.kmemo.ServedAnswer
import dev.langchain4j.data.message.AiMessage
import dev.langchain4j.data.message.ChatMessageSerializer
import dev.langchain4j.data.message.TextContent
import dev.langchain4j.data.message.UserMessage
import dev.langchain4j.model.ModelProvider
import dev.langchain4j.model.chat.Capability
import dev.langchain4j.model.chat.ChatModel
import dev.langchain4j.model.chat.ChatRequestOptions
import dev.langchain4j.model.chat.request.ChatRequest
import dev.langchain4j.model.chat.request.ChatRequestParameters
import dev.langchain4j.model.chat.response.ChatResponse
import dev.langchain4j.model.output.FinishReason
import kotlinx.coroutines.runBlocking
import java.util.concurrent.CompletableFuture

/**
 * A LangChain4j [ChatModel] that puts a [SemanticCache] in front of another model.
 *
 * Wrap the model you already have, and a question that means the same as an earlier one is served from
 * the cache, with kmemo's guards stopping the answer for `250 USD` from being served to a request about
 * `100`.
 *
 * ```kotlin
 * val model: ChatModel = CachingChatModel(openAiChatModel, cache)
 * val answer = model.chat("What is the capital of France?")
 * ```
 *
 * ### What is compared
 *
 * The question, which is the text of the last message, is compared by meaning. Everything else the
 * answer depends on has to be identical: the model and its parameters, the system message, the earlier
 * messages, the tools, the response format and the images. [contextOf] is the list. Two wrapped models can
 * therefore share one cache, and a long system message does not make two unrelated questions look alike.
 *
 * Something that changes on every call, such as the time in a system message, means nothing is ever
 * served. Take it out with [context]:
 *
 * ```kotlin
 * CachingChatModel(model, cache, context = { request ->
 *     CachingChatModel.contextOf(request)?.map { it.replace(currentTime, "") }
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
 * The cache is a `suspend` API and `ChatModel.chat` is blocking, so lookups run inside `runBlocking` on
 * the calling thread. `chatAsync` goes straight to the wrapped model, uncached.
 *
 * @param delegate the model to cache in front of.
 * @param cache the semantic cache to serve from.
 * @param context what has to be identical besides the question. The request it is given already carries
 *   the model's own parameters, and which model that is counts whatever it returns.
 * @param scope who shares answers: a tenant, a locale, a product. [SemanticCache.DEFAULT_SCOPE] by
 *   default. The model and the system message are already accounted for. Name the model here only to give
 *   it a threshold or a price of its own.
 */
public class CachingChatModel(
    private val delegate: ChatModel,
    private val cache: SemanticCache,
    private val context: RequestContext,
    private val scope: (ChatRequest) -> String = { SemanticCache.DEFAULT_SCOPE },
) : ChatModel {

    /** The wrapper to start with: [contextOf] decides what has to be identical. */
    @JvmOverloads
    public constructor(
        delegate: ChatModel,
        cache: SemanticCache,
        scope: (ChatRequest) -> String = { SemanticCache.DEFAULT_SCOPE },
    ) : this(delegate, cache, RequestContext(::contextOf), scope)

    override fun chat(request: ChatRequest): ChatResponse = cached(request) { delegate.chat(request) }

    override fun chat(request: ChatRequest, options: ChatRequestOptions?): ChatResponse =
        cached(request) { delegate.chat(request, options) }

    /** Not cached; the request goes straight to the wrapped model. */
    override fun chatAsync(request: ChatRequest): CompletableFuture<ChatResponse> = delegate.chatAsync(request)

    /** Not cached; the request goes straight to the wrapped model. */
    override fun chatAsync(request: ChatRequest, options: ChatRequestOptions?): CompletableFuture<ChatResponse> =
        delegate.chatAsync(request, options)

    override fun defaultRequestParameters(): ChatRequestParameters = delegate.defaultRequestParameters()

    override fun supportedCapabilities(): Set<Capability> = delegate.supportedCapabilities()

    override fun provider(): ModelProvider = delegate.provider()

    private fun cached(request: ChatRequest, call: () -> ChatResponse): ChatResponse {
        val question = questionOf(request)?.let(::textOf) ?: return call()
        val effective = ChatRequest.builder()
            .messages(request.messages())
            .parameters(delegate.defaultRequestParameters().overrideWith(request.parameters()))
            .build()
        val context = listOf(identityOf(effective)) + (context.of(effective) ?: return call())
        val scope = scope(request)
        return CallsInProgress.enter(listOf(cache, scope, question, context), nested = call) {
            var live: ChatResponse? = null
            val served = runBlocking {
                cache.getOrCompute(question, context, scope = scope) {
                    call().also { live = it }.toComputedAnswer()
                }
            }
            live ?: cachedResponse(served)
        }
    }

    /** A model that does not say its name is told apart from others by its class. */
    private fun identityOf(request: ChatRequest): String =
        "model:${delegate.provider()}:${request.parameters().modelName() ?: delegate.javaClass.name}"

    private fun cachedResponse(served: ServedAnswer): ChatResponse {
        val stored = served.hit?.metadata.orEmpty()
        return ChatResponse.builder()
            .aiMessage(AiMessage.from(served.response))
            .modelName(stored[MODEL])
            .finishReason(FinishReason.entries.find { it.name == stored[FINISH_REASON] })
            .build()
    }

    public companion object {

        /**
         * Everything in [request] an answer depends on besides the question, one entry per parameter or
         * message, or `null` when the request does not end with a question that could be cached or holds
         * something too large to compare.
         *
         * Parameters read `parameter:temperature=0.2` and messages are LangChain4j's own JSON, so an entry
         * can be dropped or rewritten. Parameters that say who is calling (the end user, metadata) are left
         * out.
         */
        @JvmStatic
        public fun contextOf(request: ChatRequest): List<String>? {
            val question = questionOf(request) ?: return null
            return unlessTooLarge {
                buildList {
                    addAll(describeParameters(request.parameters()))
                    request.messages().dropLast(1).forEach { add("message:${ChatMessageSerializer.messageToJson(it)}") }
                    question.name()?.let { add("name:$it") }
                    if (question.contents().size > 1) add("layout:${question.contents().map { it.type() }}")
                    val attached = question.contents().filter { it !is TextContent }
                    if (attached.isNotEmpty()) {
                        add("attached:${ChatMessageSerializer.messageToJson(UserMessage.from(attached))}")
                    }
                }
            }
        }

        private fun questionOf(request: ChatRequest): UserMessage? =
            (request.messages().lastOrNull() as? UserMessage)?.takeIf { textOf(it).isNotBlank() }

        private fun textOf(message: UserMessage): String =
            message.contents().filterIsInstance<TextContent>().joinToString("\n") { it.text() }
    }
}

private const val MODEL = "model"
private const val FINISH_REASON = "finishReason"

private fun ChatResponse.toComputedAnswer(): ComputedAnswer {
    val message = aiMessage()
    val text = message?.text()
    if (text.isNullOrBlank()) return ComputedAnswer("", cacheable = false)
    return ComputedAnswer(
        response = text,
        metadata = buildMap {
            modelName()?.takeIf(String::isNotBlank)?.let { put(MODEL, it) }
            tokenUsage()?.inputTokenCount()?.let { put("inputTokens", it.toString()) }
            tokenUsage()?.outputTokenCount()?.let { put("outputTokens", it.toString()) }
            finishReason()?.let { put(FINISH_REASON, it.name) }
        },
        cacheable = (finishReason() == null || finishReason() == FinishReason.STOP) &&
            !message.hasToolExecutionRequests() && message.images().isEmpty() && message.audios().isEmpty(),
    )
}
