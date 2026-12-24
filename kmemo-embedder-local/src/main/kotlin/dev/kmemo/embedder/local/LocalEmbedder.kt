package dev.kmemo.embedder.local

import dev.kmemo.Embedder
import dev.langchain4j.data.segment.TextSegment
import dev.langchain4j.model.embedding.onnx.bgesmallenv15q.BgeSmallEnV15QuantizedEmbeddingModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * An embedder that runs in this process: `bge-small-en-v1.5`, quantized, with its weights in the jar.
 *
 * It asks for no key, opens no connection and downloads nothing when it runs, so a cache can be tried,
 * tested and replayed over a log before anybody chooses a provider.
 *
 * ```kotlin
 * val cache = semanticCache(LocalEmbedder()) { threshold = LocalEmbedder.THRESHOLD }
 * ```
 *
 * It is also a reasonable choice in production for English prompts: an embedding costs a few
 * milliseconds of CPU instead of a network call. Three limits decide whether it is yours.
 *
 * - **English only.** For other languages supply a multilingual model through [Embedder].
 * - **512 tokens.** A longer prompt is split and its parts averaged, which blurs exactly the detail two
 *   long prompts differ by.
 * - **Size.** The model is 24 MB and ONNX Runtime, which executes it, is several times that.
 *
 * To move to another provider, pass its embedder instead of this one and calibrate again: similarities
 * from two models are not comparable, and [identity] keeps one model's entries from being served through
 * the other.
 *
 * Loading the weights takes a moment and happens once per instance, on construction. Share one.
 *
 * @param dispatcher where the model runs. The work is CPU-bound, so [Dispatchers.Default] is the default.
 */
public class LocalEmbedder(
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
) : Embedder {

    private val model = BgeSmallEnV15QuantizedEmbeddingModel(Runnable::run)

    override val identity: String get() = "local:bge-small-en-v1.5-q:384"

    override suspend fun embed(text: String): FloatArray =
        withContext(dispatcher) { model.embed(text).content().vector() }

    override suspend fun embedAll(texts: List<String>): List<FloatArray> {
        if (texts.isEmpty()) return emptyList()
        return withContext(dispatcher) {
            model.embedAll(texts.map(TextSegment::from)).content().map { it.vector() }
        }
    }

    public companion object {
        /**
         * Where to start with this model, before there are pairs of your own to calibrate on.
         *
         * A threshold belongs to a model: the default in `SemanticCache` is meant for one whose scores
         * crowd near 1, and this model puts most paraphrases below it. This value is the one
         * [dev.kmemo.calibration.PolicyCalibrator] picks on the labelled prompts in the Kmemo repository,
         * with every guard running. Yours will differ.
         */
        public const val THRESHOLD: Double = 0.9
    }
}
