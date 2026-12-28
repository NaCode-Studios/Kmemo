package dev.kmemo.internal

/**
 * The partition of a scope that a context opens, and the way back from it to the scope.
 *
 * A context has to match exactly while the prompt matches by meaning, and the one exact comparison every
 * [dev.kmemo.CacheStore] already makes is on the scope. So the context travels there, as a digest after
 * the scope's own name: `support#context:9f86d081884c7d659a2feaa0c55ad015`. A digest and not the text, as
 * a scope is written in the clear next to entries that may be encrypted, and a context is whatever the
 * users said.
 *
 * Everything that names a scope to a caller goes through [scopeOf], so a threshold, a price, an event and
 * a cipher keep meaning the scope and nobody outside this package has to know that partitions exist. A
 * caller's own scope may not be written this way, which is what makes the way back certain.
 */
internal object ContextPartition {

    fun of(scope: String, context: List<String>): String =
        if (context.isEmpty()) scope else "$scope$MARKER${digest(context)}"

    /** The scope [partition] was opened in, or [partition] itself when no context opened it. */
    fun scopeOf(partition: String): String = if (isPartition(partition)) partition.dropLast(SUFFIX) else partition

    fun isPartition(scope: String): Boolean {
        val digest = scope.length - DIGEST_CHARS
        if (digest < MARKER.length || !scope.startsWith(MARKER, digest - MARKER.length)) return false
        for (i in digest until scope.length) {
            if (scope[i] !in '0'..'9' && scope[i] !in 'a'..'f') return false
        }
        return true
    }

    /**
     * The tag every entry in a partition of [scope] carries, or the one it carries for [tag] in it.
     *
     * A store clears one exact scope and cannot list the partitions of one. It can find a tag, so this
     * is how clearing, counting and invalidating a scope still reach all of it. Digests as well, since a
     * scope and a tag are free text and some stores give a comma in a tag a meaning.
     */
    fun tagOf(scope: String, tag: String? = null): String =
        TAG_PREFIX + digest(if (tag == null) listOf(scope) else listOf(scope, tag))

    /** The tag of no scope at all, so nothing carries it and asking a store for it changes nothing. */
    val tagOfNothing: String = TAG_PREFIX + digest(emptyList())

    /** Each part is preceded by its length, or `["a", "b"]` and `["ab"]` would be one context. */
    private fun digest(parts: List<String>): String {
        val encoded = parts.map { it.encodeToByteArray() }
        val message = ByteArray(encoded.sumOf { it.size + Int.SIZE_BYTES })
        var at = 0
        for (part in encoded) {
            for (i in 0 until Int.SIZE_BYTES) message[at++] = (part.size ushr (i * Byte.SIZE_BITS)).toByte()
            part.copyInto(message, at)
            at += part.size
        }
        return sha256Hex(message).take(DIGEST_CHARS)
    }

    /** Spelled out, because `#` and an MD5 is how people name a scope for one user. */
    private const val MARKER = "#context:"
    private const val TAG_PREFIX = "kmemoscope"

    /** 128 bits: enough that a second context with the same digest cannot be constructed. */
    private const val DIGEST_CHARS = 32
    private const val SUFFIX = MARKER.length + DIGEST_CHARS
}
