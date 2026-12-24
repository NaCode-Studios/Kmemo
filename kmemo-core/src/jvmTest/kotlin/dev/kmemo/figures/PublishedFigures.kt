package dev.kmemo.figures

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.io.RandomAccessFile

/**
 * Where a test that measures something hands over the exact lines a document publishes for it.
 *
 * A number in prose is guarded by nothing: the corpus floors catch a guard whose rate slips, and nobody
 * notices the sentence that stopped being true three releases ago. So the test that computes a figure
 * renders the line the document must contain, and [check] fails when the document says something else.
 *
 * The lines also go to `docs/figures.json`, from which `tools/figures/check.py` repeats the comparison
 * without Gradle or Kotlin. `-PupdateGuardSpec=true` rewrites an entry when a measurement was meant to
 * move; the documents are always edited by hand, because the sentences around a number may be wrong too.
 */
object PublishedFigures {

    const val MEASUREMENTS: String = "docs/MEASUREMENTS.md"
    const val README: String = "README.md"

    /**
     * Holds [documents] to [claims], the lines this measurement publishes, and to the registry.
     *
     * @param command what a reader runs to get the same figure.
     * @param outsideTheJvm whether `tools/corpus-runner` recomputes it from the specification alone.
     */
    fun check(
        id: String,
        command: String,
        claims: List<String>,
        documents: List<String> = listOf(MEASUREMENTS),
        outsideTheJvm: Boolean = false,
    ) {
        require(claims.isNotEmpty()) { "$id publishes nothing" }
        val entry = JsonObject(
            mapOf(
                "id" to JsonPrimitive(id),
                "command" to JsonPrimitive(command),
                "reproducibleOutsideTheJvm" to JsonPrimitive(outsideTheJvm),
                "claims" to strings(claims),
                "documents" to strings(documents),
            ),
        )
        if (System.getProperty(UPDATE_PROPERTY).toBoolean()) register(entry)
        status(id, "measured")

        val stale = documents.flatMap { name ->
            val text = File("../$name").readText()
            claims.filterNot { it in text }.map { "  $name should say: $it" }
        }
        check(stale.isEmpty()) {
            "$id: the measurement and the documents disagree.\n" + stale.joinToString("\n") +
                "\n\nThe measurement is right and the prose is stale. Edit the documents."
        }
        check(entry == registered()[id]) {
            "$id: docs/figures.json does not describe this measurement. Regenerate it with " +
                "-PupdateGuardSpec=true and read the diff."
        }
    }

    /** Records that [id] could not be measured here, so that the coverage report can say so. */
    fun skipped(id: String, why: String) {
        status(id, "skipped: $why")
        println("figure $id not measured: $why")
    }

    fun registered(): Map<String, JsonObject> =
        Json.parseToJsonElement(REGISTRY.readText()).jsonObject.getValue("figures").jsonArray
            .associate { it.jsonObject.getValue("id").jsonPrimitive.content to it.jsonObject }

    /** Test classes run in several processes, so the file is rewritten under a lock. */
    private fun register(entry: JsonObject) {
        val lock = File("../build/figures.lock").also { it.parentFile.mkdirs() }
        RandomAccessFile(lock, "rw").use { file ->
            file.channel.lock().use {
                val document = Json.parseToJsonElement(REGISTRY.readText()).jsonObject
                val id = entry.getValue("id").jsonPrimitive.content
                val others = document.getValue("figures").jsonArray.map { it.jsonObject }.filterNot { it.id() == id }
                val figures = (others + entry)
                    .sortedBy { it.id() }
                val updated = JsonObject(document + mapOf<String, JsonElement>("figures" to JsonArray(figures)))
                REGISTRY.writeText(PRETTY.encodeToString(JsonObject.serializer(), updated) + "\n")
            }
        }
    }

    private fun status(id: String, text: String) {
        File("build/figures").mkdirs()
        File("build/figures/$id.txt").writeText(text + "\n")
    }

    private fun JsonObject.id(): String = getValue("id").jsonPrimitive.content

    private fun strings(values: List<String>) = JsonArray(values.map { JsonPrimitive(it) })

    private val REGISTRY = File("../docs/figures.json")
    private val PRETTY = Json { prettyPrint = true }
    private const val UPDATE_PROPERTY = "kmemo.updateGuardSpec"
}
