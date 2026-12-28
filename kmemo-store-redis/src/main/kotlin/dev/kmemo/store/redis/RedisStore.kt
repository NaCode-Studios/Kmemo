package dev.kmemo.store.redis

import dev.kmemo.CacheEntry
import dev.kmemo.CacheStore
import dev.kmemo.Embedder
import dev.kmemo.ScoredEntry
import io.lettuce.core.RedisClient
import io.lettuce.core.RedisCommandExecutionException
import io.lettuce.core.api.StatefulRedisConnection
import io.lettuce.core.codec.ByteArrayCodec
import io.lettuce.core.output.NestedMultiOutput
import io.lettuce.core.output.StatusOutput
import io.lettuce.core.protocol.CommandArgs
import io.lettuce.core.protocol.ProtocolKeyword
import io.lettuce.core.protocol.ProtocolVersion
import kotlinx.coroutines.future.await
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.SetSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets.US_ASCII
import java.nio.charset.StandardCharsets.UTF_8
import java.security.MessageDigest
import kotlin.time.Clock
import kotlin.time.Instant
import kotlin.time.Duration

/**
 * A [CacheStore] backed by Redis with the **RediSearch** module, for a cache shared across processes.
 *
 * kmemo splits responsibilities so this adapter stays thin: the [dev.kmemo.SemanticCache] owns whether
 * a candidate is good enough to serve (threshold, guards, verification); this store only keeps vectors
 * and returns the nearest `k` in a scope. It therefore reimplements **no** match logic — the
 * nearest-neighbour search is Redis's `FT.SEARCH ... KNN`, on an exact `FLAT` index so results match
 * the conformance suite's ordering.
 *
 * **Layout.** Each entry is a Redis hash at `"<keyPrefix><id>"`. The embedding is a `FLOAT32` `VECTOR` field,
 * expiry a numeric `expiresAt` (epoch millis) field, and the scope and the tags are found by a digest of each
 * in a `TAG` field, because RediSearch ignores case in a tag, splits it at a comma and ends it at a NUL. A
 * single RediSearch index covers all of them. The first [put] creates it, once the embedding dimension is
 * known, and every other process finds it there.
 *
 * Entries written before `2.5.0` have no digests, so they are never served. They go when their TTL ends, or
 * with [clear] on every scope.
 *
 * **Expiry.** TTL is enforced two ways that agree in production and stay testable: every read filters on
 * `expiresAt > now(clock)`, so expiry follows the injected [clock] deterministically; and a real Redis
 * key TTL is set for reclamation, so dead keys do not accumulate. An entry with no TTL stores
 * `expiresAt = Long.MAX_VALUE`.
 *
 * **Requirements.** Redis with the RediSearch module (e.g. `redis/redis-stack`). If the module is
 * absent, the first call fails fast with a clear message rather than silently degrading to no search.
 *
 * @param connection an open Lettuce connection with a **byte-array** codec, speaking **RESP2** (this
 *   store parses `FT.SEARCH` replies as classic RESP2 arrays; RESP3 returns a map it does not decode).
 *   The [RedisClient] secondary constructor handles both for you — prefer it.
 * @param indexName RediSearch index name; give each logical cache its own.
 * @param keyPrefix prefix for this cache's hash keys; the index only sees keys under it.
 * @param ttl how long an entry stays valid, or `null` to keep it until removed.
 * @param clock time source; substitute a fixed clock in tests instead of sleeping.
 * @param closeConnection whether [close] should also close [connection].
 */
public class RedisStore(
    private val connection: StatefulRedisConnection<ByteArray, ByteArray>,
    private val indexName: String = "kmemo-idx",
    private val keyPrefix: String = "kmemo:",
    private val ttl: Duration? = null,
    private val clock: Clock = Clock.System,
    private val closeConnection: Boolean = false,
) : CacheStore, AutoCloseable {

    /**
     * Connects to [client] with a byte-array codec, **pinning RESP2** (RediSearch replies are parsed as
     * RESP2 arrays), and owns the connection (closed by [close]).
     */
    public constructor(
        client: RedisClient,
        indexName: String = "kmemo-idx",
        keyPrefix: String = "kmemo:",
        ttl: Duration? = null,
        clock: Clock = Clock.System,
    ) : this(connectResp2(client), indexName, keyPrefix, ttl, clock, closeConnection = true)

    init {
        require(ttl == null || ttl.isPositive()) { "ttl must be positive, was $ttl" }
        require(keyPrefix.isNotEmpty()) { "keyPrefix must not be empty" }
    }

    private val commands = connection.async()
    private val json = Json

    private val indexMutex = Mutex()

    /** What is known of the index, or `null` while there is none. */
    @Volatile private var index: Index? = null

    override suspend fun put(entry: CacheEntry) {
        createIndexIfMissing(entry.dimensions)

        val nowMillis = clock.now().toEpochMilliseconds()
        val expiresAtMillis = ttl?.let { nowMillis + it.inWholeMilliseconds } ?: Long.MAX_VALUE

        val fields = linkedMapOf(
            field(SCOPE) to entry.scope.toByteArray(UTF_8),
            field(SCOPE_KEY) to keyOf(entry.scope).toByteArray(US_ASCII),
            field(PROMPT) to entry.prompt.toByteArray(UTF_8),
            field(RESPONSE) to entry.response.toByteArray(UTF_8),
            field(CREATED_AT) to entry.createdAt.toEpochMilliseconds().toString().toByteArray(US_ASCII),
            field(EXPIRES_AT) to expiresAtMillis.toString().toByteArray(US_ASCII),
            field(METADATA) to encodeMetadata(entry.metadata),
            field(TAGS) to json.encodeToString(TAGS_SERIALIZER, entry.tags).toByteArray(UTF_8),
            field(TAG_KEYS) to entry.tags.joinToString(",", transform = ::keyOf).toByteArray(US_ASCII),
            // Stored, never indexed. Nothing queries by embedder: the cache compares it after the
            // search, on entries it already has in hand, and an index on a field with one value per
            // deployment would cost writes and buy nothing.
            field(EMBEDDER) to entry.embedder.toByteArray(UTF_8),
            // Empty for every entry that was never streamed, which is most of them.
            field(CHUNKS) to entry.chunkLengths.joinToString(",").toByteArray(US_ASCII),
            field(EMBEDDING) to encodeVector(entry.embedding),
        )

        val key = keyFor(entry.id)
        commands.hset(key, fields).await()
        // A real key TTL, relative to server time, only reclaims memory — correctness comes from the
        // expiresAt filter driven by [clock]. Set generously so the fake-clock tests are unaffected.
        if (ttl != null) commands.pexpire(key, ttl.inWholeMilliseconds).await()
    }

    override suspend fun search(scope: String, embedding: FloatArray, limit: Int): List<ScoredEntry> {
        require(limit > 0) { "limit must be positive, was $limit" }
        val dimensions = (findIndex() ?: return emptyList()).dimensions
        check(dimensions == null || embedding.size == dimensions) {
            "query embedding has ${embedding.size} dimensions but the store holds " +
                "$dimensions-dimensional vectors; the embedding model likely changed."
        }

        val query = "(${inScope(scope)} ${live()})" +
            "=>[KNN $limit @$EMBEDDING \$BLOB AS $SCORE]"
        val args = CommandArgs(CODEC)
            .add(indexName)
            .add(query)
            .add("PARAMS").add(2L).add("BLOB").add(encodeVector(embedding))
            .add("SORTBY").add(SCORE)
            .add("RETURN").add(10L)
            .add(SCOPE).add(PROMPT).add(RESPONSE).add(CREATED_AT).add(EMBEDDING).add(METADATA)
            .add(TAGS).add(EMBEDDER).add(CHUNKS).add(SCORE)
            .add("LIMIT").add(0L).add(limit.toLong())
            .add("DIALECT").add(2L)

        val reply = commands.dispatch(Ft.SEARCH, NestedMultiOutput(CODEC), args).await()
        return parseSearch(reply)
    }

    override suspend fun remove(id: String): Boolean = commands.del(keyFor(id)).await() > 0L

    override suspend fun invalidateByTag(tag: String, scope: String?): Int =
        deleteMatching(if (scope == null) tagged(tag) else "(${tagged(tag)} ${inScope(scope)})")

    override suspend fun clear(scope: String?) {
        deleteMatching(if (scope == null) "*" else inScope(scope))
    }

    override suspend fun size(scope: String?): Int =
        count(if (scope == null) live() else "(${inScope(scope)} ${live()})")

    override suspend fun sizeByTag(tag: String): Int = count("(${tagged(tag)} ${live()})")

    private suspend fun count(filter: String): Int {
        if (findIndex() == null) return 0
        val args = CommandArgs(CODEC)
            .add(indexName).add(filter)
            .add("LIMIT").add(0L).add(0L)
            .add("DIALECT").add(2L)
        val reply = commands.dispatch(Ft.SEARCH, NestedMultiOutput(CODEC), args).await()
        return ((reply.firstOrNull() as? Long) ?: 0L).toInt()
    }

    override fun close() {
        if (closeConnection) connection.close()
    }

    // ---- index -----------------------------------------------------------------------------------

    /** @property dimensions the width of its vectors, or `null` where RediSearch does not say, before 2.10. */
    private class Index(val dimensions: Int?)

    private suspend fun createIndexIfMissing(dimensions: Int) {
        val found = findIndex() ?: indexMutex.withLock { index ?: createIndex(dimensions).also { index = it } }
        require(found.dimensions == null || found.dimensions == dimensions) {
            "embedding dimension mismatch: this store's index holds ${found.dimensions}-dimensional " +
                "vectors, but an entry has $dimensions. One embedding model per store."
        }
        // An index that does not say its width is held to that of the first entry this process writes.
        if (found.dimensions == null) index = Index(dimensions)
    }

    /** The index this process or any other made, asked of Redis until there is one. */
    private suspend fun findIndex(): Index? =
        index ?: indexMutex.withLock { index ?: openIndex()?.also { index = it } }

    /**
     * Opens the index that is already there, adding the fields an earlier version did not have.
     *
     * Redis is asked what exists rather than told to create it and its refusal read: the wording of a
     * refusal differs between commands and between versions.
     */
    private suspend fun openIndex(): Index? {
        val names = try {
            commands.dispatch(Ft.LIST, NestedMultiOutput(CODEC), CommandArgs(CODEC)).await()
        } catch (e: RedisCommandExecutionException) {
            throw if (e.message.orEmpty().contains("unknown command", ignoreCase = true)) noSearchModule(e) else e
        }
        if (names.none { textOf(it) == indexName }) return null

        val attributes = attributes()
        val missing = listOf(SCOPE_KEY, TAG_KEYS) - attributes.keys
        if (missing.isNotEmpty()) {
            val args = CommandArgs(CODEC).add(indexName).add("SCHEMA").add("ADD")
            missing.forEach { args.add(it).add("TAG") }
            try {
                commands.dispatch(Ft.ALTER, StatusOutput(CODEC), args).await()
            } catch (e: RedisCommandExecutionException) {
                // Another process may have added them in the meantime.
                if (!attributes().keys.containsAll(missing)) throw e
            }
        }
        return Index(attributes[EMBEDDING])
    }

    /** The fields of the index, each with the width of its vectors where it has one. */
    private suspend fun attributes(): Map<String, Int?> {
        val info = commands.dispatch(Ft.INFO, NestedMultiOutput(CODEC), CommandArgs(CODEC).add(indexName)).await()
        val attributes = info.getOrNull(info.indexOfFirst { textOf(it) == "attributes" } + 1) as? List<*>
        return attributes.orEmpty().filterIsInstance<List<*>>().associate { attribute ->
            fun valueOf(name: String) =
                attribute.indices.firstOrNull { it % 2 == 0 && textOf(attribute[it]) == name }
                    ?.let { textOf(attribute.getOrNull(it + 1)) }
            valueOf("attribute").orEmpty() to valueOf("dim")?.toIntOrNull()
        }
    }

    private suspend fun createIndex(dimensions: Int): Index {
        val args = CommandArgs(CODEC)
            .add(indexName)
            .add("ON").add("HASH")
            .add("PREFIX").add(1L).add(keyPrefix)
            .add("SCHEMA")
            .add(SCOPE_KEY).add("TAG")
            .add(TAG_KEYS).add("TAG")
            .add(EXPIRES_AT).add("NUMERIC")
            .add(EMBEDDING).add("VECTOR").add("FLAT").add(6L)
            .add("TYPE").add("FLOAT32")
            .add("DIM").add(dimensions.toLong())
            .add("DISTANCE_METRIC").add("COSINE")
        return try {
            commands.dispatch(Ft.CREATE, StatusOutput(CODEC), args).await()
            Index(dimensions)
        } catch (e: RedisCommandExecutionException) {
            // Another process may have created it in the meantime.
            openIndex() ?: throw e
        }
    }

    private fun noSearchModule(cause: Throwable) = IllegalStateException(
        "Redis does not have the RediSearch module. kmemo-store-redis needs RediSearch: run " +
            "redis/redis-stack, or a Redis with the search module loaded.",
        cause,
    )

    // ---- filters ---------------------------------------------------------------------------------

    private fun inScope(scope: String): String = "@$SCOPE_KEY:{${keyOf(scope)}}"

    private fun tagged(tag: String): String = "@$TAG_KEYS:{${keyOf(tag)}}"

    private fun live(): String = "@$EXPIRES_AT:[(${clock.now().toEpochMilliseconds()} +inf]"

    /**
     * What a scope or a tag is found by: 128 bits of its SHA-256, after a letter.
     *
     * Nothing in it has a meaning to RediSearch, in the field or in a query, so two names are one only when
     * they are the same name. The letter keeps a digest that is all digits from being read as a number.
     */
    private fun keyOf(name: String): String =
        MessageDigest.getInstance("SHA-256").digest(name.toByteArray(UTF_8))
            .take(KEY_BYTES).joinToString("", prefix = "k") { "%02x".format(it) }

    // ---- search reply parsing --------------------------------------------------------------------

    private fun parseSearch(reply: List<Any?>): List<ScoredEntry> {
        if (reply.isEmpty()) return emptyList()
        val results = ArrayList<ScoredEntry>()
        var i = 1 // reply[0] is the total count
        while (i + 1 < reply.size) {
            val key = reply[i] as ByteArray
            val rawFields = reply[i + 1] as List<*>
            i += 2

            val fields = HashMap<String, ByteArray>(rawFields.size)
            var j = 0
            while (j + 1 < rawFields.size) {
                fields[String(rawFields[j] as ByteArray, UTF_8)] = rawFields[j + 1] as ByteArray
                j += 2
            }

            val id = String(key, UTF_8).removePrefix(keyPrefix)
            val entry = CacheEntry(
                id = id,
                scope = fields.string(SCOPE),
                prompt = fields.string(PROMPT),
                response = fields.string(RESPONSE),
                embedding = decodeVector(fields.getValue(EMBEDDING)),
                createdAt = Instant.fromEpochMilliseconds(fields.string(CREATED_AT).toLong()),
                metadata = decodeMetadata(fields[METADATA]),
                tags = json.decodeFromString(TAGS_SERIALIZER, fields.string(TAGS)),
                // An entry written before 2.1.0 carries no embedder field, and `undeclared` is the
                // honest reading of it: nothing recorded what produced that vector.
                embedder = fields[EMBEDDER]?.toString(UTF_8)?.takeIf { it.isNotEmpty() }
                    ?: Embedder.UNDECLARED,
                chunkLengths = decodeChunkLengths(fields[CHUNKS]),
            )
            // RediSearch COSINE returns a distance in [0, 2]; similarity is 1 - distance.
            val similarity = 1.0 - fields.string(SCORE).toDouble()
            results += ScoredEntry(entry, similarity)
        }
        return results
    }

    /** Deletes everything [filter] finds, a page at a time, and returns how much it was. */
    private suspend fun deleteMatching(filter: String): Int {
        if (findIndex() == null) return 0
        var deleted = 0
        while (true) {
            val args = CommandArgs(CODEC)
                .add(indexName).add(filter)
                .add("NOCONTENT")
                .add("LIMIT").add(0L).add(DELETE_PAGE.toLong())
                .add("DIALECT").add(2L)
            // With NOCONTENT the reply is [total, key1, key2, ...].
            val reply = commands.dispatch(Ft.SEARCH, NestedMultiOutput(CODEC), args).await()
            val keys = reply.drop(1).filterIsInstance<ByteArray>()
            val gone = if (keys.isEmpty()) 0 else commands.del(*keys.toTypedArray()).await().toInt()
            deleted += gone
            if (keys.size < DELETE_PAGE || gone == 0) return deleted
        }
    }

    // ---- encoding helpers ------------------------------------------------------------------------

    private fun keyFor(id: String): ByteArray = (keyPrefix + id).toByteArray(UTF_8)

    private fun field(name: String): ByteArray = name.toByteArray(UTF_8)

    private fun encodeVector(vector: FloatArray): ByteArray {
        val buffer = ByteBuffer.allocate(vector.size * Float.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        for (value in vector) buffer.putFloat(value)
        return buffer.array()
    }

    private fun decodeVector(bytes: ByteArray): FloatArray {
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        return FloatArray(bytes.size / Float.SIZE_BYTES) { buffer.float }
    }

    private fun encodeMetadata(metadata: Map<String, String>): ByteArray =
        json.encodeToString(METADATA_SERIALIZER, metadata).toByteArray(UTF_8)

    private fun decodeMetadata(bytes: ByteArray?): Map<String, String> {
        if (bytes == null || bytes.isEmpty()) return emptyMap()
        return json.decodeFromString(METADATA_SERIALIZER, String(bytes, UTF_8))
    }

    /**
     * Reads the streamed chunk boundaries, or none.
     *
     * "None" covers three cases that all mean the same thing to a replay: an entry written before
     * `2.1.0`, an entry that was never streamed, and a field that survived as an empty string. Each
     * gives back an answer replayed whole, which is correct rather than degraded.
     */
    private fun decodeChunkLengths(bytes: ByteArray?): List<Int> {
        val text = bytes?.toString(US_ASCII).orEmpty()
        if (text.isEmpty()) return emptyList()
        return text.split(",").mapNotNull { it.toIntOrNull() }
    }

    private fun Map<String, ByteArray>.string(name: String): String = String(getValue(name), UTF_8)

    /** A name or a number in a reply: RediSearch sends either as text or as an integer. */
    private fun textOf(value: Any?): String? = when (value) {
        is ByteArray -> String(value, UTF_8)
        is Long -> value.toString()
        else -> null
    }

    /**
     * A RediSearch command keyword. Deliberately not an enum: Lettuce 7 added `name()` to
     * [ProtocolKeyword], and a Kotlin enum's implicit `name` property compiles to the same JVM
     * signature, so the two clash and the class no longer compiles.
     */
    private class Ft private constructor(private val keyword: String) : ProtocolKeyword {
        private val encoded = ("FT.$keyword").toByteArray(US_ASCII)

        override fun getBytes(): ByteArray = encoded

        companion object {
            val CREATE = Ft("CREATE")
            val SEARCH = Ft("SEARCH")
            val ALTER = Ft("ALTER")
            val INFO = Ft("INFO")
            val LIST = Ft("_LIST")
        }
    }

    private companion object {
        private val CODEC = ByteArrayCodec.INSTANCE

        private const val SCOPE = "scope"
        private const val PROMPT = "prompt"
        private const val RESPONSE = "response"
        private const val CREATED_AT = "createdAt"
        private const val EXPIRES_AT = "expiresAt"
        private const val METADATA = "metadata"
        private const val TAGS = "tags"
        private const val SCOPE_KEY = "scopeKey"
        private const val TAG_KEYS = "tagKeys"
        private const val EMBEDDER = "embedder"
        private const val CHUNKS = "chunkLengths"
        private const val EMBEDDING = "embedding"
        private const val SCORE = "__score"

        private const val DELETE_PAGE = 10_000
        private const val KEY_BYTES = 16

        private val METADATA_SERIALIZER = MapSerializer(String.serializer(), String.serializer())
        private val TAGS_SERIALIZER = SetSerializer(String.serializer())
    }
}

/**
 * Opens a byte-array connection pinned to RESP2. Lettuce 6 negotiates RESP3 by default, and RediSearch
 * returns `FT.SEARCH` as a RESP3 *map* rather than the classic RESP2 array this store parses — so the
 * protocol is fixed before connecting.
 */
private fun connectResp2(client: RedisClient): StatefulRedisConnection<ByteArray, ByteArray> {
    client.setOptions(client.options.mutate().protocolVersion(ProtocolVersion.RESP2).build())
    return client.connect(ByteArrayCodec.INSTANCE)
}
