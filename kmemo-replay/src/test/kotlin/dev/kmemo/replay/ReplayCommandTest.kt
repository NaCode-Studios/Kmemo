package dev.kmemo.replay

import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The command as somebody runs it: a file in, text out, with the real model in between. */
class ReplayCommandTest {

    private val folder: File = Files.createTempDirectory("kmemo-replay").toFile()

    @AfterTest
    fun clean() {
        folder.deleteRecursively()
    }

    private val years = listOf(10, 15, 20, 25, 30)
    private val rates = listOf(3, 4, 5, 6)

    /** Twenty mortgages, each asked about twice in different words, and one question asked twice the same. */
    private val prompts: List<String> = buildList {
        for (year in years) for (rate in rates) {
            add("Monthly payment on a 300000 mortgage at $rate percent over $year years?")
            add("What is the monthly payment on a 300000 mortgage at $rate percent over $year years?")
        }
        add("What causes jet lag?")
        add("What causes jet lag?")
    }

    private fun log(name: String, lines: List<String>): String =
        File(folder, name).apply { writeText(lines.joinToString("\n")) }.path

    private fun command(vararg args: String): String = runBlocking { run(parse(args.toList())) }

    @Test
    fun `a plain log gives a hit rate and no error rate`() {
        val output = command(log("log.txt", prompts), "--cost", "0.01")
        assertContains(output, "42 prompts, 1 of them exact repeats")
        assertContains(output, "How many of those answers would have been wrong is not in the log.")
        // One repeat and twenty rewordings, whatever the threshold; without guards, far more.
        assertContains(output, Regex("""0\.90 +50\.0% +(8|9)\d\.\d% +0\.21 USD"""))
    }

    @Test
    fun `labels turn it into a policy with its error on the log`() {
        val pairs = File(folder, "pairs.jsonl")
        val log = log("log.jsonl", prompts.map { """{"at": 1, "question": "$it"}""" })
        val first = command(log, "--field", "question", "--label-to", pairs.path)
        assertContains(first, "Wrote 39 pairs to")

        // Labelled the way a person would: same rate and same term, same answer.
        pairs.writeText(
            pairs.readLines().joinToString("\n") { line ->
                val same = numbers(line, "cached") == numbers(line, "prompt")
                line.replace("\"same\":null", "\"same\":$same")
            },
        )
        val second = command(log, "--field", "question", "--labelled", pairs.path, "--max-wrong", "0.1")
        assertContains(second, "On this log, of every 1,000 prompts:")
        assertContains(second, "answered wrongly, and no more than")
        assertContains(second, "semanticCache(LocalEmbedder()) {")
        assertFalse("saved" in second)

        val again = assertFailsWith<UsageException> { command(log, "--label-to", pairs.path) }
        assertContains(again.message.orEmpty(), "labels are not overwritten")
    }

    @Test
    fun `mistakes are named in words`() {
        val log = log("log.jsonl", listOf("""{"prompt": "a"}""", """{"text": "b"}"""))
        assertContains(failure(log), "line 2 has no text in \"prompt\"")
        assertContains(failure("nowhere.txt"), "no such file: nowhere.txt")
        assertContains(failure(log, "--cots", "1"), "unknown option --cots")
        assertContains(failure(log, "--cost", "cheap"), "--cost needs a number from 0.0 up, not cheap")
        assertContains(failure(log("bad.jsonl", listOf("not json"))), "line 1 is not JSON")
        assertTrue(USAGE.lines().all { it.length <= 110 })
    }

    @Test
    fun `every option is in the help`() {
        val help = Regex("--[a-z-]+").findAll(USAGE).map { it.value }.toSet()
        assertEquals(
            setOf("--field", "--cost", "--currency", "--label-to", "--pairs", "--labelled", "--max-wrong"),
            help,
        )
    }

    private fun failure(vararg args: String): String =
        assertFailsWith<UsageException> { command(*args) }.message.orEmpty()

    private fun numbers(line: String, field: String): List<String> {
        val text = checkNotNull(Regex("\"$field\":\"([^\"]*)\"").find(line)).groupValues[1]
        return Regex("\\d+").findAll(text).map { it.value }.toList()
    }
}
