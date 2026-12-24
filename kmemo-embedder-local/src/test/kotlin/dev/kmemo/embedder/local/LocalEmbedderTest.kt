package dev.kmemo.embedder.local

import dev.kmemo.CacheLookup
import dev.kmemo.MissReason
import dev.kmemo.calibration.PolicyCalibrator
import dev.kmemo.calibration.PromptPair
import dev.kmemo.semanticCache
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class LocalEmbedderTest {

    private val embedder = LocalEmbedder()

    @Test
    fun `a paraphrase is served and a different amount is not`() = runTest {
        val cache = semanticCache(embedder) { threshold = LocalEmbedder.THRESHOLD }
        cache.put("Monthly payment on a 300000 mortgage at 6 percent over 30 years?", "about 1,799")

        val paraphrase = "What is the monthly payment on a 300000 mortgage over 30 years at 6 percent?"
        assertIs<CacheLookup.Hit>(cache.lookup(paraphrase))

        val other = "Monthly payment on a 300000 mortgage at 6 percent over 15 years?"
        val miss = assertIs<CacheLookup.Miss>(cache.lookup(other))
        assertEquals(MissReason.REJECTED_BY_GUARD, miss.reason)
    }

    @Test
    fun `a batch gives the vectors one call at a time gives`() = runTest {
        val texts = listOf("how do I reverse a list in python", "what is the capital of france")
        val batch = embedder.embedAll(texts)
        assertEquals(2, batch.size)
        for ((text, vector) in texts.zip(batch)) assertContentEquals(embedder.embed(text), vector)
        assertEquals(emptyList(), embedder.embedAll(emptyList()))
    }

    /**
     * The constant is a measurement, so it moves when the measurement does. The tolerance is for the
     * processor: quantized arithmetic is not identical on two of them.
     */
    @Test
    fun `the suggested threshold is the one calibration picks`() = runTest {
        val pairs = listOf("held-out-corpus.json", "validation-corpus.json").flatMap(::pairs)
        val report = PolicyCalibrator(embedder).calibrate(pairs, maxWrongShare = 0.3)
        println(report.summary())
        val threshold = assertNotNull(report.allGuards).threshold
        assertTrue(
            abs(threshold - LocalEmbedder.THRESHOLD) <= 0.02,
            "calibration picks $threshold, LocalEmbedder.THRESHOLD says ${LocalEmbedder.THRESHOLD}",
        )
    }

    private fun pairs(name: String): List<PromptPair> =
        Json.parseToJsonElement(File("../kmemo-core/src/jvmTest/resources/$name").readText())
            .jsonObject.getValue("pairs").jsonArray.map { it.jsonObject }.map {
                PromptPair(
                    a = it.getValue("a").jsonPrimitive.content,
                    b = it.getValue("b").jsonPrimitive.content,
                    shouldMatch = it.getValue("shouldMatch").jsonPrimitive.boolean,
                )
            }
}
