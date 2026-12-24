package dev.kmemo.fixtures

import dev.kmemo.calibration.PromptPair
import dev.kmemo.calibration.ScoredPromptPair
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * What three public embedding models score every labelled pair, computed once by
 * `tools/embedder-similarities/embed.py` and committed, so that a build can say what a threshold does
 * without downloading a model.
 */
object EmbedderSimilarities {

    const val BGE_SMALL = "BAAI/bge-small-en-v1.5"
    const val MINILM = "sentence-transformers/all-MiniLM-L6-v2"

    /** Trained on Quora Question Pairs: not evidence on `qqp`. The default of Spring AI's cache. */
    const val LANGCACHE = "redis/langcache-embed-v1"

    val MODELS = listOf(BGE_SMALL, MINILM, LANGCACHE)

    private val byModel: Map<String, Map<String, DoubleArray>> by lazy {
        val text = checkNotNull(javaClass.getResource("/embedder-similarities.json")).readText()
        Json.parseToJsonElement(text).jsonObject.getValue("models").jsonObject.mapValues { (_, model) ->
            model.jsonObject.getValue("similarities").jsonObject.mapValues { (_, scores) ->
                DoubleArray(scores.jsonArray.size) { scores.jsonArray[it].jsonPrimitive.double }
            }
        }
    }

    /** The pairs of [corpus] beside what [model] scores them, in corpus order. */
    fun scored(model: String, corpus: Corpus): List<ScoredPromptPair> {
        val scores = byModel.getValue(model).getValue(corpus.name)
        check(scores.size == corpus.pairs.size) {
            "$model has ${scores.size} similarities for ${corpus.name}, which has ${corpus.pairs.size} pairs. " +
                "Run tools/embedder-similarities/embed.py."
        }
        return corpus.pairs.mapIndexed { index, pair ->
            ScoredPromptPair(PromptPair(pair.a, pair.b, pair.shouldMatch), scores[index])
        }
    }
}
