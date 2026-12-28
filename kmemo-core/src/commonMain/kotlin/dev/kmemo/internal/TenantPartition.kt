package dev.kmemo.internal

/**
 * The scope a store sees behind [dev.kmemo.SemanticCache.forTenant]: the tenant, then the caller's own scope.
 *
 * They are joined by a NUL, which a tenant may not contain. An ordinary character would let one tenant and
 * one scope spell another pair, and a tenant that can spell another tenant's partition is the shared key
 * space back again.
 */
internal object TenantPartition {

    const val SEPARATOR: Char = '\u0000'

    fun of(tenant: String, scope: String): String = "$tenant$SEPARATOR$scope"

    fun isTenanted(scope: String): Boolean = SEPARATOR in scope

    /** The scope as the caller named it, which is what a threshold or a price is set for. */
    fun scopeOf(scope: String): String = scope.substringAfter(SEPARATOR)

    /** What an entry of a tenant carries for each of its tags, so that one tag finds it in every scope. */
    fun tagsOf(scope: String, tags: Set<String>): List<String> =
        if (isTenanted(scope)) tags.map { tagOf(scope.substringBefore(SEPARATOR), it) } else emptyList()

    fun tagOf(tenant: String, tag: String): String = TAG_PREFIX + ContextPartition.digest(listOf(tenant, tag))

    private const val TAG_PREFIX = "kmemotenant"
}
