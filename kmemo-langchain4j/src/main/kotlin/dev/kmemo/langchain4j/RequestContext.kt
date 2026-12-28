package dev.kmemo.langchain4j

import dev.langchain4j.model.chat.request.ChatRequest

/**
 * Everything besides the question that has to be identical for a cached answer to be reused.
 *
 * [CachingChatModel.contextOf] is the one used unless another is given, and the place to start from:
 *
 * ```kotlin
 * RequestContext { request -> CachingChatModel.contextOf(request)?.filterNot { it.startsWith("...") } }
 * ```
 */
public fun interface RequestContext {

    /**
     * What the answer to [request] depends on, compared part by part and in order, or `null` to leave the
     * request uncached.
     */
    public fun of(request: ChatRequest): List<String>?
}
