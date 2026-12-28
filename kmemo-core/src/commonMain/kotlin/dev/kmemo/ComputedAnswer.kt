package dev.kmemo

/**
 * What a model call produced, with everything about it that is only known once it is over.
 *
 * [SemanticCache.getOrPut] takes its metadata before the call, which is too early for the token counts
 * that [TokenPrices] turns into a saving and for the finish reason that says whether the text is all
 * there. [SemanticCache.getOrCompute] takes this instead.
 *
 * @param response the text to return and to cache.
 * @param metadata stored with the entry and handed back on every hit. The model that answered and the
 *   tokens it took are what is usually worth keeping.
 * @param cacheable `false` returns [response] to this caller and keeps nothing: an answer cut off at a
 *   token limit, one a content filter replaced, one that asks for a tool to be run. Each of them is the
 *   right thing to hand back once and the wrong thing to hand to somebody else.
 */
public class ComputedAnswer(
    public val response: String,
    public val metadata: Map<String, String> = emptyMap(),
    public val cacheable: Boolean = true,
) {
    override fun toString(): String =
        "ComputedAnswer(response=${response.length} characters, metadata=$metadata, cacheable=$cacheable)"
}

/**
 * What [SemanticCache.getOrCompute] returned, and where it came from.
 *
 * @param response the answer.
 * @param hit the entry that supplied it, or `null` when it was computed for this call.
 */
public class ServedAnswer(
    public val response: String,
    public val hit: CacheLookup.Hit?,
) {
    override fun toString(): String = "ServedAnswer(response=${response.length} characters, hit=$hit)"
}
