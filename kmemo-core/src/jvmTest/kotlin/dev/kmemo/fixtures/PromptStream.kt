package dev.kmemo.fixtures

import dev.kmemo.calibration.TrafficReplay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File

/**
 * Ten thousand prompts in the order they came, and for each the class of prompts one answer serves.
 *
 * Fetched by `tools/stream-corpus/fetch.py`. The similarities are committed, computed once by
 * `tools/stream-corpus/neighbours.py`, so a build replays the stream without an embedding model.
 */
class PromptStream private constructor(
    private val prompts: List<String>,
    private val classes: List<Int>,
    val replay: TrafficReplay,
) {
    val size: Int get() = classes.size

    /** Whether the answer to one position also answers the other, as the dataset has it. */
    fun sameAnswer(a: Int, b: Int): Boolean = classes[a] == classes[b]

    /** Prompts from [from] on that repeat nobody's words and that some earlier prompt could have answered. */
    fun answerable(from: Int): Int {
        val seenPrompts = HashSet<String>()
        val seenClasses = HashSet<Int>()
        return prompts.indices.count { index ->
            val reworded = seenPrompts.add(prompts[index])
            !seenClasses.add(classes[index]) && reworded && index >= from
        }
    }

    /**
     * Of the prompts that repeat an earlier one but for case and punctuation, how many the dataset puts in
     * another class than the one they repeat, and how many there are. Every one of them is a label that
     * contradicts itself, and no error rate below that share can be measured here.
     */
    fun contradictions(): Pair<Int, Int> {
        val lastWith = HashMap<String, Int>()
        var contradicted = 0
        var repeated = 0
        for ((index, prompt) in prompts.withIndex()) {
            val words = WORD.findAll(prompt.lowercase()).joinToString(" ") { it.value }
            val earlier = lastWith.put(words, index) ?: continue
            repeated++
            if (!sameAnswer(earlier, index)) contradicted++
        }
        return contradicted to repeated
    }

    companion object {
        const val SEARCH = "search"
        const val ARENA = "arena"

        private val WORD = Regex("[\\p{L}\\p{N}_]+")

        /** The stream called [name], or `null` when it is not fetched and does not have to be. */
        fun load(name: String): PromptStream? {
            val file = File(System.getProperty("kmemo.streamCorpus") ?: "../build/stream-corpus", "$name.json")
            if (!file.isFile) {
                check(!System.getProperty("kmemo.streamCorpus.required").toBoolean()) {
                    "$file is missing and required. Run tools/stream-corpus/fetch.py."
                }
                return null
            }
            val document = Json.parseToJsonElement(file.readText()).jsonObject
            val prompts = document.getValue("prompts").jsonArray.map { it.jsonPrimitive.content }
            val classes = document.getValue("classes").jsonArray.map { it.jsonPrimitive.int }
            return PromptStream(prompts, classes, replay(name, prompts))
        }

        private fun replay(name: String, prompts: List<String>): TrafficReplay {
            val text = checkNotNull(PromptStream::class.java.getResource("/stream-neighbours.txt")).readText()
            val lines = text.lines().dropWhile { !it.startsWith("# $name ") }
            val header = lines.first()
            check("prompts=${prompts.size}" in header) { "$header, but $name has ${prompts.size} prompts" }
            val pairs = lines.drop(1).takeWhile { it.isNotEmpty() && !it.startsWith("#") }.flatMap { line ->
                val fields = line.split(' ')
                fields.drop(1).map { field ->
                    val (earlier, similarity) = field.split(':')
                    Triple(earlier.toInt(), fields[0].toInt(), similarity.toFloat())
                }
            }
            val floor = header.substringAfter("floor=").substringBefore(' ').toDouble()
            return TrafficReplay.ofKnown(prompts, pairs, floor)
        }
    }
}
