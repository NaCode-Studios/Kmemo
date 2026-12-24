package dev.kmemo.calibration

import dev.kmemo.Embedder
import dev.kmemo.SemanticCache
import dev.kmemo.Vectors
import dev.kmemo.guard.GuardVerdict
import dev.kmemo.guard.MatchGuard
import dev.kmemo.guard.MatchGuards
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlin.random.Random

/**
 * Runs a log of past prompts through the decisions a cache would have made, in the order they arrived.
 * It serves nothing and calls no model.
 *
 * ```kotlin
 * val replay = TrafficReplay.of(promptsInOrder, embedder)
 *
 * replay.under(threshold = 0.92).hitRate        // what a cache would have answered
 * replay.sample(300)                            // pairs to label, drawn from your own traffic
 * replay.under(report.policy).hits              // every answer a calibrated policy would have reused
 * ```
 *
 * A hit rate needs only the log. Whether the hits were right needs somebody to say so, and [sample] is
 * what to ask them about: pairs drawn at random from the ones a cache would have considered, which is the
 * population [PolicyCalibrator] wants. Hand-picked pairs measure the person who picked them.
 *
 * The embedding and the comparison of every prompt with every earlier one happen once, in [of]. After
 * that each [under] is a pass over what was found, so trying ten settings costs little more than one.
 *
 * What it leaves out: entries never expire and are never evicted, so a store with a TTL or a small
 * capacity answers less than this says.
 */
public class TrafficReplay private constructor(
    /** Every prompt of the log, in order. */
    public val prompts: List<String>,
    /** The lowest threshold this replay can answer for. */
    public val floor: Double,
    /** Position in [prompts] of the first occurrence of each distinct prompt. */
    private val distinct: IntArray,
    /** Per distinct prompt, the earlier distinct prompts at [floor] or above, nearest first. */
    private val neighbours: List<Neighbours>,
) {
    /**
     * Prompts that repeat an earlier one character for character. Any cache answers them, an exact-match
     * one included, so they say nothing about a threshold.
     */
    public val repeats: Int get() = prompts.size - distinct.size

    /** What a cache with [threshold] and [guards] would have done with this log. */
    public fun under(threshold: Double, guards: List<MatchGuard> = MatchGuards.standard()): ReplayOutcome {
        require(threshold in floor..1.0) { "threshold must be within [$floor, 1.0], was $threshold" }
        val stored = BooleanArray(distinct.size)
        val hits = mutableListOf<ReplayedPair>()
        val refusedBy = LinkedHashMap<String, Int>()
        for (index in distinct.indices) {
            val found = neighbours[index]
            var considered = 0
            var firstRefusal: String? = null
            var hit = false
            for (rank in found.of.indices) {
                if (found.similarity[rank] < threshold || considered == SemanticCache.DEFAULT_CANDIDATES) break
                if (!stored[found.of[rank]]) continue
                considered++
                val pair = pair(index, rank)
                val refusal = guards.firstOrNull { it.evaluate(pair.prompt, pair.cached) is GuardVerdict.Reject }
                if (refusal == null) {
                    hits += pair
                    hit = true
                    break
                }
                if (firstRefusal == null) firstRefusal = refusal.name
            }
            // A prompt that was answered from the cache writes nothing, as in the cache itself.
            stored[index] = !hit
            if (!hit && firstRefusal != null) refusedBy[firstRefusal] = (refusedBy[firstRefusal] ?: 0) + 1
        }
        return ReplayOutcome(threshold, prompts.size, repeats, hits, refusedBy)
    }

    /** What a cache running [policy] would have done with this log. */
    public fun under(policy: CalibratedPolicy): ReplayOutcome = under(policy.threshold, policy.guards)

    /**
     * Up to [count] pairs to label: prompts beside the nearest prompt that came before them, drawn
     * uniformly from every prompt that had one at [floor] or above.
     *
     * Uniformly is the point. The share of wrong answers measured on these pairs is then an estimate of
     * the share on the whole log, which it would not be if the doubtful ones had been picked out.
     */
    public fun sample(count: Int, seed: Int = 0): List<ReplayedPair> {
        require(count > 0) { "count must be positive, was $count" }
        return distinct.indices
            .filter { neighbours[it].of.isNotEmpty() }
            .shuffled(Random(seed))
            .take(count)
            .sorted()
            .map { pair(it, 0) }
    }

    private fun pair(index: Int, rank: Int): ReplayedPair {
        val found = neighbours[index]
        val promptIndex = distinct[index]
        val cachedIndex = distinct[found.of[rank]]
        return ReplayedPair(
            promptIndex = promptIndex,
            prompt = prompts[promptIndex],
            cachedIndex = cachedIndex,
            cached = prompts[cachedIndex],
            similarity = found.similarity[rank].toDouble(),
        )
    }

    private class Neighbours(val of: IntArray, val similarity: FloatArray)

    public companion object {
        /** Low enough to include every setting worth trying with the usual embedding models. */
        public const val DEFAULT_FLOOR: Double = 0.8

        /** The nearest this many are kept per prompt: a template used ten thousand times has more. */
        private const val MAX_NEIGHBOURS = 256
        private const val EMBED_BATCH = 64
        private const val COMPARE_BATCH = 256

        /**
         * Embeds every distinct prompt of [prompts] and finds what came close to it earlier in the log.
         *
         * The comparisons grow with the square of the number of distinct prompts. Ten thousand take
         * seconds on a laptop; for a much longer log, pass a contiguous stretch of it. A random sample
         * will not do, because it breaks up the repetition that a cache lives on.
         *
         * @param prompts what callers sent, oldest first.
         * @param floor the lowest similarity worth looking at. Every later question has to stay above it.
         */
        public suspend fun of(
            prompts: List<String>,
            embedder: Embedder,
            floor: Double = DEFAULT_FLOOR,
        ): TrafficReplay {
            require(prompts.isNotEmpty()) { "the log is empty" }
            require(floor > 0.0 && floor <= 1.0) { "floor must be within (0.0, 1.0], was $floor" }
            val distinct = firstOccurrences(prompts)
            val vectors = distinct.map { prompts[it] }.chunked(EMBED_BATCH).flatMap { batch ->
                embedder.embedAll(batch).also {
                    check(it.size == batch.size) { "embedder returned ${it.size} vectors for ${batch.size} texts" }
                }
            }.map { Vectors.normalize(it) }
            val neighbours = coroutineScope {
                vectors.indices.chunked(COMPARE_BATCH).map { batch ->
                    async(Dispatchers.Default) { batch.map { nearest(it, vectors, floor) } }
                }.awaitAll().flatten()
            }
            return TrafficReplay(prompts.toList(), floor, distinct, neighbours)
        }

        /**
         * A replay from similarities already known, which is how a build can hold a figure measured with
         * a model it does not download.
         *
         * @param pairs an earlier position in [prompts], a later one, and their similarity.
         */
        internal fun ofKnown(
            prompts: List<String>,
            pairs: List<Triple<Int, Int, Float>>,
            floor: Double,
        ): TrafficReplay {
            val distinct = firstOccurrences(prompts)
            val rankOf = IntArray(prompts.size) { -1 }
            for ((rank, position) in distinct.withIndex()) rankOf[position] = rank
            val byPrompt = pairs.filter { rankOf[it.first] >= 0 }.groupBy { it.second }
            return TrafficReplay(
                prompts,
                floor,
                distinct,
                distinct.map { position ->
                    val found = byPrompt[position].orEmpty().sortedByDescending { it.third }
                    Neighbours(
                        IntArray(found.size) { rankOf[found[it].first] },
                        FloatArray(found.size) { found[it].third },
                    )
                },
            )
        }

        private fun firstOccurrences(prompts: List<String>): IntArray {
            val seen = HashSet<String>()
            return prompts.indices.filter { seen.add(prompts[it]) }.toIntArray()
        }

        private fun nearest(index: Int, vectors: List<FloatArray>, floor: Double): Neighbours {
            val query = vectors[index]
            val found = mutableListOf<Pair<Int, Float>>()
            for (earlier in 0 until index) {
                val similarity = dot(query, vectors[earlier])
                if (similarity >= floor) found += earlier to similarity
            }
            found.sortByDescending { it.second }
            val kept = found.take(MAX_NEIGHBOURS)
            return Neighbours(
                IntArray(kept.size) { kept[it].first },
                FloatArray(kept.size) { kept[it].second },
            )
        }

        /** Four sums side by side: this loop is where a replay spends its time. */
        private fun dot(a: FloatArray, b: FloatArray): Float {
            var s0 = 0f
            var s1 = 0f
            var s2 = 0f
            var s3 = 0f
            var i = 0
            val end = a.size - a.size % 4
            while (i < end) {
                s0 += a[i] * b[i]
                s1 += a[i + 1] * b[i + 1]
                s2 += a[i + 2] * b[i + 2]
                s3 += a[i + 3] * b[i + 3]
                i += 4
            }
            while (i < a.size) {
                s0 += a[i] * b[i]
                i++
            }
            return minOf(s0 + s1 + s2 + s3, 1f)
        }
    }
}

/** A prompt from a log beside the earlier one whose answer it would have been given. */
public class ReplayedPair(
    /** Position of [prompt] in the log. */
    public val promptIndex: Int,
    /** What was asked. */
    public val prompt: String,
    /** Position of [cached] in the log. */
    public val cachedIndex: Int,
    /** The earlier prompt whose answer is on offer. */
    public val cached: String,
    /** How close the embedder puts them. */
    public val similarity: Double,
) {
    /** This pair as [PolicyCalibrator] takes it, once somebody has said whether one answer serves both. */
    public fun labelled(sameAnswer: Boolean): ScoredPromptPair =
        ScoredPromptPair(PromptPair(a = cached, b = prompt, shouldMatch = sameAnswer), similarity)

    override fun toString(): String = "ReplayedPair(prompt=$prompt, cached=$cached, similarity=$similarity)"
}

/** What a cache would have done with a log. See [TrafficReplay.under]. */
public class ReplayOutcome internal constructor(
    /** The threshold it was asked about. */
    public val threshold: Double,
    /** Prompts in the log. */
    public val lookups: Int,
    /** Prompts answered because they repeat an earlier one character for character. */
    public val repeats: Int,
    /** Prompts answered with the answer to a differently worded one. These are what can be wrong. */
    public val hits: List<ReplayedPair>,
    /** Prompts that had a candidate above the threshold and got none past the guards, by guard. */
    public val refusedBy: Map<String, Int>,
) {
    /** Of all lookups, the share answered without calling the model. */
    public val hitRate: Double get() = if (lookups == 0) 0.0 else (repeats + hits.size).toDouble() / lookups

    /**
     * Of all lookups, the share answered wrongly, if [wrongShare] of [hits] are wrong.
     *
     * [PolicyOutcome.wrongShare] is about the answers served, and this is about the callers: the same
     * policy gives a lower figure on traffic that rarely repeats itself, because it answers less of it.
     */
    public fun wrongRate(wrongShare: Double): Double {
        require(wrongShare in 0.0..1.0) { "wrongShare must be within [0.0, 1.0], was $wrongShare" }
        return if (lookups == 0) 0.0 else hits.size * wrongShare / lookups
    }

    override fun toString(): String =
        "ReplayOutcome(threshold=$threshold, lookups=$lookups, repeats=$repeats, hits=${hits.size}, " +
            "refused=${refusedBy.values.sum()})"
}
