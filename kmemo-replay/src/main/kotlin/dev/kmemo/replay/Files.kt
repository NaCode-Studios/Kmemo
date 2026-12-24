package dev.kmemo.replay

import dev.kmemo.calibration.ReplayedPair
import dev.kmemo.calibration.ScoredPromptPair
import dev.kmemo.calibration.PromptPair
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import java.io.File

/** The prompts of a log, in order, without the blank ones. */
internal fun readPrompts(log: File, field: String): List<String> {
    val lines = log.readLines()
    val prompts = if (log.extension.lowercase() in JSON_LINES) {
        lines.mapIndexedNotNull { index, line ->
            if (line.isBlank()) return@mapIndexedNotNull null
            jsonObject(log, index, line).text(field)
                ?: throw UsageException("$log line ${index + 1} has no text in \"$field\"; name it with --field")
        }
    } else {
        lines
    }
    return prompts.map { it.trim() }.filter { it.isNotEmpty() }
        .ifEmpty { throw UsageException("$log has no prompts in it") }
}

/** One object per line, so that a text editor, `jq` and a spreadsheet import can all fill in the label. */
internal fun writePairs(file: File, pairs: List<ReplayedPair>) {
    file.absoluteFile.parentFile.mkdirs()
    file.writeText(
        pairs.joinToString("\n", postfix = "\n") { pair ->
            JsonObject(
                linkedMapOf(
                    "same" to JsonNull,
                    "cached" to JsonPrimitive(pair.cached),
                    "prompt" to JsonPrimitive(pair.prompt),
                    "similarity" to JsonPrimitive(pair.similarity),
                ),
            ).toString()
        },
    )
}

/** The pairs somebody has labelled. The ones left at `null` are skipped, so a half-finished file works. */
internal fun readLabelled(file: File): List<ScoredPromptPair> =
    file.readLines().mapIndexedNotNull { index, line ->
        if (line.isBlank()) return@mapIndexedNotNull null
        val pair = jsonObject(file, index, line)
        val same = (pair["same"] as? JsonPrimitive)?.booleanOrNull ?: return@mapIndexedNotNull null
        val similarity = (pair["similarity"] as? JsonPrimitive)?.doubleOrNull
        val cached = pair.text("cached")
        val prompt = pair.text("prompt")
        if (cached == null || prompt == null || similarity == null) {
            throw UsageException("$file line ${index + 1} needs \"cached\", \"prompt\" and \"similarity\"")
        }
        ScoredPromptPair(PromptPair(cached, prompt, same), similarity)
    }

private fun jsonObject(file: File, index: Int, line: String): JsonObject {
    val element = try {
        Json.parseToJsonElement(line)
    } catch (e: SerializationException) {
        throw UsageException("$file line ${index + 1} is not JSON: ${e.message?.lineSequence()?.first()}")
    }
    return element as? JsonObject ?: throw UsageException("$file line ${index + 1} is not a JSON object")
}

private fun JsonObject.text(field: String): String? =
    (this[field] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

private val JSON_LINES = setOf("jsonl", "ndjson")
