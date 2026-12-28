package dev.kmemo

import dev.kmemo.internal.ContextPartition
import dev.kmemo.internal.sha256Hex
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class ContextPartitionTest {

    /** The vectors FIPS 180-4 publishes, plus the two lengths where the padding needs another block. */
    @Test
    fun `sha256 agrees with the published vectors`() {
        val vectors = mapOf(
            "" to "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            "abc" to "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            "abcdbcdecdefdefgefghfghighijhijkijkljklmklmnlmnomnopnopq" to
                "248d6a61d20638b8e5c026930c3e6039a33ce45964ff2167f6ecedd419db06c1",
            "a".repeat(55) to "9f4390f8d30c2dd92ec9f095b65e2b9ae9b0a925a5258e241c9f1e910f734318",
            "a".repeat(64) to "ffe054fe7ae0cb6dc65c3af9b61d5209f439851db43d0ba5997337df154668eb",
            "a".repeat(1_000_000) to "cdc76e5c9914fb9281a1c7e284d73e67f1809a48a497200e046d39ccc7112cd0",
        )
        for ((text, digest) in vectors) {
            assertEquals(digest, sha256Hex(text.encodeToByteArray()), "${text.length} characters")
        }
    }

    @Test
    fun `no context is the scope itself`() {
        assertEquals("support", ContextPartition.of("support", emptyList()))
    }

    @Test
    fun `a partition gives its scope back`() {
        val partition = ContextPartition.of("acme support#1", listOf("anything"))

        assertNotEquals("acme support#1", partition)
        assertEquals("acme support#1", ContextPartition.scopeOf(partition))
    }

    @Test
    fun `a scope that only looks like a partition is left alone`() {
        val hash = "0123456789abcdef".repeat(2)
        val lookalikes = listOf("support", "team#1", "", "#context:", "team#$hash", "team#context:${hash.uppercase()}")
        for (scope in lookalikes) {
            assertEquals(scope, ContextPartition.scopeOf(scope))
        }
    }

    @Test
    fun `the tag of a scope and the tag of a label in it never meet`() {
        val tags = setOf(
            ContextPartition.tagOf("a"),
            ContextPartition.tagOf("a", "b"),
            ContextPartition.tagOf("ab"),
            ContextPartition.tagOf("a", ""),
            ContextPartition.tagOf("", "ab"),
        )

        assertEquals(5, tags.size)
        for (tag in tags) assertEquals(true, tag.all { it in 'a'..'z' || it in '0'..'9' }, tag)
    }
}
