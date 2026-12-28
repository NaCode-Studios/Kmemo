package dev.kmemo

import kotlinx.coroutines.flow.Flow

/**
 * A [SemanticCache] bound to one tenant, through which nothing can reach another tenant's entries.
 *
 * ```kotlin
 * val cache = semanticCache(embedder) { requireTenant = true }
 *
 * val forThisRequest = cache.forTenant(request.customerId)
 * forThisRequest.getOrPut(prompt) { llm.complete(it) }
 * ```
 *
 * ### The failure this closes
 *
 * The cache key carried the prompt, the conversation and, since `2.1.0`, the embedder. It did not carry
 * who was asking, so a deployment serving more than one customer had one key space shared between all of
 * them. Two tenants asking a byte-identical question got one entry, and on the exact-match fast path the
 * second was served the first one's answer **without similarity, without guards and without the
 * verifier**, because that path exists precisely to skip all three. Every safety layer in this library
 * sat downstream of a key collision it could not see.
 *
 * The identical-prompt case is the obvious one and not the dangerous one. The dangerous one is a prompt
 * carrying retrieved context: two tenants ask the same question of different documents, the question is
 * what gets embedded, and the answer that comes back belongs to somebody else's data. That is a data leak
 * with a cache hit's latency and no log line.
 *
 * ### Why a view rather than a parameter
 *
 * A `tenant` parameter on every method would be a parameter somebody can omit, and an isolation property
 * that depends on nobody making a mistake later is the thing this library refuses to accept anywhere
 * else. A view cannot be used without naming the tenant, because obtaining one is how you name it.
 *
 * With [SemanticCacheBuilder.requireTenant] on, the untenanted methods on [SemanticCache] throw, so a
 * call that forgot the tenant is a failure at the call site rather than a hit belonging to somebody
 * else. A missing tenant is a distinct state, never a default, because a default is what silently
 * reintroduces the shared space.
 *
 * ### What it does to the store
 *
 * The tenant is folded into the scope the [CacheStore] sees, ahead of the caller's own scope name. That
 * puts the isolation inside this library rather than in the wiring: every store partitions by scope
 * already, including one somebody else wrote, so nothing has to be re-implemented per backend and
 * nothing can be configured wrongly. `scope` keeps meaning what it meant, and a tenanted lookup simply
 * never asks the store about a scope belonging to anybody else.
 *
 * `stats()` is deliberately not on this view. The counters belong to the cache, not to a tenant, and a
 * per-tenant hit rate is a metrics question a [CacheListener] answers with the scope it is already
 * given.
 */
public class TenantedCache internal constructor(
    private val cache: SemanticCache,
    private val tenant: String,
) {

    /** Which tenant this view is bound to. */
    public fun tenant(): String = tenant

    /** @see SemanticCache.getOrPut */
    public suspend fun getOrPut(
        prompt: String,
        scope: String = SemanticCache.DEFAULT_SCOPE,
        metadata: Map<String, String> = emptyMap(),
        compute: suspend (String) -> String,
    ): String = cache.getOrPut(prompt, partitioned(scope), metadata, compute)

    /** @see SemanticCache.getOrPut */
    public suspend fun getOrPut(
        prompt: String,
        context: List<String>,
        tags: Set<String> = emptySet(),
        scope: String = SemanticCache.DEFAULT_SCOPE,
        metadata: Map<String, String> = emptyMap(),
        compute: suspend (String) -> String,
    ): String = cache.getOrPut(prompt, context, tags, partitioned(scope), metadata, compute)

    /** @see SemanticCache.getOrCompute */
    public suspend fun getOrCompute(
        prompt: String,
        context: List<String> = emptyList(),
        tags: Set<String> = emptySet(),
        scope: String = SemanticCache.DEFAULT_SCOPE,
        compute: suspend (String) -> ComputedAnswer,
    ): ServedAnswer = cache.getOrCompute(prompt, context, tags, partitioned(scope), compute)

    /** @see SemanticCache.getOrPut */
    public suspend fun <T> getOrPut(
        prompt: String,
        codec: ResponseCodec<T>,
        scope: String = SemanticCache.DEFAULT_SCOPE,
        metadata: Map<String, String> = emptyMap(),
        compute: suspend (String) -> T,
    ): T = cache.getOrPut(prompt, codec, partitioned(scope), metadata, compute)

    /** @see SemanticCache.explain */
    public suspend fun explain(
        prompt: String,
        scope: String = SemanticCache.DEFAULT_SCOPE,
        context: List<String> = emptyList(),
    ): CacheExplanation = cache.explain(prompt, partitioned(scope), context)

    /** @see SemanticCache.getOrPutAll */
    public suspend fun getOrPutAll(
        prompts: List<String>,
        scope: String = SemanticCache.DEFAULT_SCOPE,
        metadata: Map<String, String> = emptyMap(),
        compute: suspend (String) -> String,
    ): List<String> = cache.getOrPutAll(prompts, partitioned(scope), metadata, compute)

    /** @see SemanticCache.getOrPutStreaming */
    public suspend fun getOrPutStreaming(
        prompt: String,
        scope: String = SemanticCache.DEFAULT_SCOPE,
        metadata: Map<String, String> = emptyMap(),
        compute: suspend (String) -> Flow<String>,
    ): Flow<String> = cache.getOrPutStreaming(prompt, partitioned(scope), metadata, compute)

    /** @see SemanticCache.getOrPutStreaming */
    public suspend fun getOrPutStreaming(
        prompt: String,
        replay: StreamReplay,
        scope: String = SemanticCache.DEFAULT_SCOPE,
        metadata: Map<String, String> = emptyMap(),
        compute: suspend (String) -> Flow<String>,
    ): Flow<String> = cache.getOrPutStreaming(prompt, replay, partitioned(scope), metadata, compute)

    /** @see SemanticCache.lookup */
    public suspend fun lookup(
        prompt: String,
        scope: String = SemanticCache.DEFAULT_SCOPE,
        context: List<String> = emptyList(),
    ): CacheLookup = cache.lookup(prompt, partitioned(scope), context)

    /** @see SemanticCache.get */
    public suspend fun get(
        prompt: String,
        scope: String = SemanticCache.DEFAULT_SCOPE,
        context: List<String> = emptyList(),
    ): String? = cache.get(prompt, partitioned(scope), context)

    /** @see SemanticCache.put */
    public suspend fun put(
        prompt: String,
        response: String,
        scope: String = SemanticCache.DEFAULT_SCOPE,
        metadata: Map<String, String> = emptyMap(),
        tags: Set<String> = emptySet(),
    ): String = cache.put(prompt, response, partitioned(scope), metadata, tags)

    /** @see SemanticCache.explain */
    public suspend fun explain(
        prompt: String,
        scope: String = SemanticCache.DEFAULT_SCOPE,
    ): CacheExplanation = cache.explain(prompt, partitioned(scope))

    /** @see SemanticCache.warm */
    public suspend fun warm(entries: List<WarmEntry>): List<String> =
        cache.warm(entries.map { WarmEntry(it.prompt, it.response, partitioned(it.scope), it.metadata) })

    /**
     * @see SemanticCache.invalidateByTag
     *
     * Scoped to this tenant even when [scope] is `null`, which is the one place the view's behaviour
     * differs in shape from the cache's rather than only in the scope string. A tenant clearing a tag
     * across "everything" means everything of theirs.
     */
    public suspend fun invalidateByTag(tag: String, scope: String? = null): Int =
        cache.invalidateByTag(tag, partitioned(scope ?: SemanticCache.DEFAULT_SCOPE))

    /** @see SemanticCache.clear */
    public suspend fun clear(scope: String = SemanticCache.DEFAULT_SCOPE) {
        cache.clear(partitioned(scope))
    }

    /** @see SemanticCache.size */
    public suspend fun size(scope: String = SemanticCache.DEFAULT_SCOPE): Int =
        cache.size(partitioned(scope))

    /** @see SemanticCache.invalidate */
    public suspend fun invalidate(id: String): Boolean = cache.invalidate(id)

    /**
     * The scope the store actually sees: the tenant, then the caller's scope.
     *
     * Separated by a character no scope name can contain, for the reason every key in this library is:
     * a tenant and a scope joined by an ordinary character would let one pair of them spell another, and
     * a tenant that can spell another tenant's partition is the whole failure back again.
     */
    private fun partitioned(scope: String): String = "$tenant $scope"
}
