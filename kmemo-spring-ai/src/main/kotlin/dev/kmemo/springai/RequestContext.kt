package dev.kmemo.springai

import org.springframework.ai.chat.client.ChatClientRequest

/**
 * Everything besides the question that has to be identical for a cached answer to be reused.
 *
 * [KmemoAdvisor.contextOf] is the one used unless another is given, and the place to start from:
 *
 * ```kotlin
 * RequestContext { request -> KmemoAdvisor.contextOf(request)?.filterNot { it.startsWith("...") } }
 * ```
 */
public fun interface RequestContext {

    /**
     * What the answer to [request] depends on, compared part by part and in order, or `null` to leave the
     * request uncached.
     */
    public fun of(request: ChatClientRequest): List<String>?
}
