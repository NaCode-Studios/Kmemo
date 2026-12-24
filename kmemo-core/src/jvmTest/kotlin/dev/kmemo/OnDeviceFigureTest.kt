package dev.kmemo

import dev.kmemo.figures.PublishedFigures
import kotlin.test.Test

/**
 * The half of the on-device figure that is arithmetic: how much work one embedding is, and how much a
 * phone would carry. How long it takes is measured by `OnDeviceEmbeddingTest` on a native target, prints
 * there, and is too dependent on the machine to hold a document to.
 */
class OnDeviceFigureTest {

    @Test
    fun `publish the size of one forward pass`() {
        val encoder = LAYERS * (4L * HIDDEN * HIDDEN + 2L * HIDDEN * FEED_FORWARD)
        PublishedFigures.check(
            id = "ondevice.size",
            command = "./gradlew :kmemo-core:jvmTest --tests '*OnDeviceFigureTest*' :kmemo-core:macosArm64Test",
            claims = listOf(
                "| Work per call | ${2 * encoder * TOKENS / MILLION} MFLOP over a $TOKENS-token sequence |",
                "| Encoder weights | ${encoder * 4 / MILLION} MB fp32, ${encoder / MILLION} MB int8 |",
                "| Vocabulary table | ${VOCABULARY * HIDDEN * 4 / MILLION} MB fp32 on top |",
            ),
        )
    }

    /** The shape of `all-MiniLM-L6-v2`, which is the one the native test runs. */
    private companion object {
        private const val LAYERS = 6L
        private const val HIDDEN = 384L
        private const val FEED_FORWARD = 1_536L
        private const val TOKENS = 32L
        private const val VOCABULARY = 30_522L
        private const val MILLION = 1_000_000L
    }
}
