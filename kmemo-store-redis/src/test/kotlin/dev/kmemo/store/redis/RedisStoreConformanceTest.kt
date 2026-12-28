package dev.kmemo.store.redis

import dev.kmemo.CacheStore
import dev.kmemo.tck.CacheStoreContract
import io.lettuce.core.RedisClient
import io.lettuce.core.codec.ByteArrayCodec
import io.lettuce.core.output.StatusOutput
import io.lettuce.core.protocol.CommandArgs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeAll
import org.testcontainers.DockerClientFactory
import org.testcontainers.containers.GenericContainer
import org.testcontainers.utility.DockerImageName
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration

/**
 * Runs the shared [CacheStoreContract] against a real Redis (RediSearch) in Docker. Skipped — not
 * failed — when Docker is unavailable, so `./gradlew build` stays green off CI; runs in CI where Docker
 * is present. Each store gets its own index + key prefix, so the container is shared but tests do not
 * see each other's data.
 *
 * What only Redis can get wrong is tested here as well: sharing an index, and an index already there.
 */
class RedisStoreConformanceTest : CacheStoreContract() {

    override fun createStore(ttl: Duration?): CacheStore = open(counter.incrementAndGet(), ttl)

    /** Another store on the same index, which is what a second process or a restarted one has. */
    private fun open(n: Int, ttl: Duration? = null): RedisStore = RedisStore(
        client = client,
        indexName = "kmemo-it-$n",
        keyPrefix = "kmemo:it:$n:",
        ttl = ttl,
        clock = clock,
    )

    @Test
    fun `a second process reads, writes and clears what the first one stored`() = runTest {
        val n = counter.incrementAndGet()
        open(n).put(entry("a", tags = setOf("price-list")))

        assertEquals(listOf("a"), open(n).search("default", query, 10).map { it.entry.id })
        assertEquals(1, open(n).size())
        val second = open(n)
        second.put(entry("b"))
        assertEquals(setOf("a", "b"), open(n).search("default", query, 10).map { it.entry.id }.toSet())
        assertEquals(1, open(n).invalidateByTag("price-list"))
        open(n).clear("default")
        assertEquals(0, second.size())
    }

    @Test
    fun `two processes can start on an empty Redis together`() = runTest {
        val n = counter.incrementAndGet()
        withContext(Dispatchers.Default) {
            (0 until 8).map { i -> async { open(n).put(entry("entry-$i")) } }.awaitAll()
        }

        assertEquals(8, open(n).size())
    }

    /** The index and the hash as 2.4 wrote them. */
    @Test
    fun `an index made by an earlier version is brought up to date`() = runTest {
        val n = counter.incrementAndGet()
        val legacy = "kmemo:it:$n:old".toByteArray()
        val connection = client.connect(ByteArrayCodec.INSTANCE)
        val schema = "FT.CREATE kmemo-it-$n ON HASH PREFIX 1 kmemo:it:$n: SCHEMA scope TAG expiresAt NUMERIC " +
            "embedding VECTOR FLAT 6 TYPE FLOAT32 DIM 2 DISTANCE_METRIC COSINE"
        val words = schema.split(" ")
        connection.sync().dispatch(
            { words.first().toByteArray() },
            StatusOutput(ByteArrayCodec.INSTANCE),
            CommandArgs(ByteArrayCodec.INSTANCE).also { args -> words.drop(1).forEach(args::add) },
        )
        connection.sync().hset(
            legacy,
            mapOf(
                "scope".toByteArray() to "default".toByteArray(),
                "expiresAt".toByteArray() to "${Long.MAX_VALUE}".toByteArray(),
                "tags".toByteArray() to "price-list".toByteArray(),
                "embedding".toByteArray() to byteArrayOf(0, 0, -128, 63, 0, 0, 0, 0),
            ),
        )

        val store = open(n)
        store.put(entry("new", tags = setOf("price-list")))

        assertEquals(listOf("new"), store.search("default", query, 10).map { it.entry.id })
        assertEquals(1, store.sizeByTag("price-list"))
        assertEquals(1, open(n).size("default"))
        store.clear()
        connection.use { assertEquals(0, it.sync().exists(legacy)) }
    }

    @Test
    fun `an index of another width is refused before anything is written to it`() = runTest {
        val n = counter.incrementAndGet()
        open(n).put(entry("a"))
        val wide = entry("b", vector = floatArrayOf(1f, 0f, 0f))

        assertFailsWith<IllegalArgumentException> { open(n).put(wide) }
        assertFailsWith<IllegalStateException> { open(n).search("default", wide.embedding, 1) }
        assertEquals(1, open(n).size())
    }

    /** One search returns at most 10,000 keys, and a scope can hold more. */
    @Test
    fun `invalidating and clearing do not stop at one page`() = runTest {
        val store = open(counter.incrementAndGet())
        store.put(entry("first"))
        withContext(Dispatchers.Default) {
            (0 until 10_050).chunked(500).forEach { chunk ->
                chunk.map { async { store.put(entry("entry-$it", tags = setOf("price-list"))) } }.awaitAll()
            }
        }

        assertEquals(10_050, store.invalidateByTag("price-list"))
        assertEquals(1, store.size())
    }

    private val query = floatArrayOf(1f, 0f)

    companion object {
        // Overridable so CI can pin / matrix the image.
        private val image = System.getenv("REDIS_IMAGE") ?: "redis/redis-stack:latest"
        private val container = RedisStackContainer(image).withExposedPorts(6379)
        private val counter = AtomicInteger(0)
        private lateinit var client: RedisClient

        @BeforeAll
        @JvmStatic
        fun startContainer() {
            assumeTrue(
                DockerClientFactory.instance().isDockerAvailable,
                "Docker not available; skipping Redis conformance test",
            )
            container.start()
            client = RedisClient.create("redis://${container.host}:${container.getMappedPort(6379)}")
        }

        @AfterAll
        @JvmStatic
        fun stopContainer() {
            if (::client.isInitialized) client.shutdown()
            if (container.isRunning) container.stop()
        }
    }

    private class RedisStackContainer(image: String) :
        GenericContainer<RedisStackContainer>(DockerImageName.parse(image))
}
