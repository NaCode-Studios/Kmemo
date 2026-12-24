package dev.kmemo.examples

import kotlinx.coroutines.runBlocking
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals

/**
 * Every Kotlin block in the README is a region of a file this module compiles, and the output shown under
 * the first one is what it prints.
 */
class ReadmeSamplesTest {

    private val readme = File("../README.md").readText()
    private val version = checkNotNull(System.getProperty("kmemo.version")) { "run this through Gradle" }

    @Test
    fun `every sample is compiled code`() {
        val regions = File("src/main/kotlin/dev/kmemo/examples/readme").listFiles().orEmpty()
            .flatMap { file -> regionsOf(file.readText()) }
        val samples = blocks("kotlin").filterNot { it.startsWith("dependencies {") }
        assertEquals(regions.toSet(), samples.toSet(), "the README and examples/readme disagree")
    }

    @Test
    fun `the first sample prints what the README says`() {
        val printed = ByteArrayOutputStream()
        val console = System.out
        System.setOut(PrintStream(printed, true))
        try {
            runBlocking { dev.kmemo.examples.readme.main() }
        } finally {
            System.setOut(console)
        }
        assertEquals(blocks("").first(), printed.toString().trim())
    }

    /** A coordinate that was never published, or a version that is not this one, fails on somebody else's machine. */
    @Test
    fun `every artifact it names is published at this version`() {
        val named = ARTIFACT.findAll(readme).map { it.groupValues[1] to it.groupValues[2] }.toList()
        assertContains(named.map { it.first }, "kmemo-core")
        for ((module, shown) in named) {
            assertEquals(version, shown, module)
            assertPublished(module)
        }
        val listed = readme.substringAfter("## Architecture").substringBefore("## Correctness")
        for (module in MODULE.findAll(listed).map { it.groupValues[1] }.toSet()) assertPublished(module)
    }

    private fun assertPublished(module: String) =
        assertContains(File("../$module/build.gradle.kts").readText(), "mavenPublishing {", message = module)

    /** The fenced blocks opened with [language], without their fences. */
    private fun blocks(language: String): List<String> =
        Regex("(?ms)^```(\\w*)\\n(.*?)^```$").findAll(readme)
            .filter { it.groupValues[1] == language }
            .map { it.groupValues[2].trimEnd() }
            .toList()

    private fun regionsOf(source: String): List<String> =
        Regex("(?ms)^ *// region \\w+\\n(.*?)^ *// endregion$").findAll(source)
            .map { it.groupValues[1].trimIndent().trimEnd() }
            .toList()

    private companion object {
        private val ARTIFACT = Regex("io\\.github\\.nacode-studios:(kmemo-[a-z0-9-]+):([0-9.]+)")
        private val MODULE = Regex("`(kmemo-[a-z0-9-]+)`")
    }
}
