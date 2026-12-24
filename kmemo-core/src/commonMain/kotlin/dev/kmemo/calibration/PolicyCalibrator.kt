package dev.kmemo.calibration

import dev.kmemo.Embedder
import dev.kmemo.Vectors
import dev.kmemo.guard.GuardVerdict
import dev.kmemo.guard.MatchGuard
import dev.kmemo.guard.MatchGuards
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

/**
 * Chooses a threshold **and** the guards to run beside it, on your pairs, and tells you what share of
 * the answers it would serve are wrong before you turn it on.
 *
 * A fixed set of guards is a bet that your traffic resembles the traffic they were written for. On
 * prompts that differ by one term, a currency, a country, a flag, they stop wrong answers no threshold
 * can. On questions typed by the public, an embedder tuned on such questions already separates most of
 * them, and a guard that refuses one more genuine paraphrase is only a cost. Which of the two you have
 * is a fact about your model and your prompts, so this measures it:
 *
 * ```kotlin
 * val report = PolicyCalibrator(embedder).calibrate(labelledPairs, maxWrongShare = 0.02)
 * println(report.summary())
 *
 * val cache = semanticCache(embedder) {
 *     use(report.policy ?: error("no setting meets the budget; add a Verifier"))
 * }
 * ```
 *
 * ### What it does
 *
 * The pairs are divided in two. On the first part it finds the threshold that serves the most correct
 * answers while at most `maxWrongShare` of everything served is wrong, starting with every guard on and
 * dropping one only when that serves measurably more. A guard that never fired on your pairs stays: no
 * evidence against it is not evidence that you do not need it. The second part never influences a
 * choice, and [PolicyReport.measured] is the result on it.
 *
 * It leaves one standard error between the setting and the budget where the pairs allow it. The best
 * setting that only just fits the first part goes over on the second about half the time.
 *
 * Pairs that share a prompt always land in the same part. Otherwise the policy would be examined on
 * questions it had already seen, and the reported share would be better than the one you get. When a
 * chain of near-identical prompts is too long to fit in one part it is cut, and the pairs across the cut
 * are left out of both.
 *
 * ### Which pairs
 *
 * The share is about the pairs you pass, so they should be the ones your cache would consider: each
 * prompt beside its nearest earlier prompt, labelled with whether one answer serves both. Pairs picked
 * because they are tricky measure tricky pairs. Two or three hundred give a rough answer, and
 * [PolicyOutcome.wrongShareHigh] says how rough.
 *
 * @param embedder the model you intend to cache with. A policy does not transfer between models.
 * @param guards the guards to choose from. At most 62.
 */
public class PolicyCalibrator(
    private val embedder: Embedder,
    private val guards: List<MatchGuard> = MatchGuards.standard(),
) {
    init {
        require(guards.size <= MAX_GUARDS) { "at most $MAX_GUARDS guards, was ${guards.size}" }
    }

    /**
     * Embeds every distinct prompt once, then chooses and measures a policy.
     *
     * @param maxWrongShare of the answers served, the share you accept to be wrong. `0.02` is one in
     *   fifty.
     * @param heldOut the share of the pairs kept aside to measure on, within `0.1..0.9`.
     * @param seed decides which pairs are kept aside. The same seed and pairs give the same report.
     * @throws IllegalArgumentException if either part would lack a pair that should match or one that
     *   should not, since a share measured without both means nothing.
     */
    public suspend fun calibrate(
        pairs: List<PromptPair>,
        maxWrongShare: Double,
        heldOut: Double = DEFAULT_HELD_OUT,
        seed: Int = 0,
    ): PolicyReport {
        require(pairs.isNotEmpty()) { "need labelled pairs to calibrate" }
        val texts = pairs.flatMap { listOf(it.a, it.b) }.distinct()
        val vectors = embedder.embedAll(texts)
        check(vectors.size == texts.size) { "embedder returned ${vectors.size} vectors for ${texts.size} texts" }
        val byText = texts.zip(vectors.map { Vectors.normalize(it) }).toMap()
        val scored = pairs.map {
            // Rounding can put two equal vectors a hair above one, which is no threshold a cache accepts.
            val similarity = Vectors.dot(byText.getValue(it.a), byText.getValue(it.b)).coerceIn(-1.0, 1.0)
            ScoredPromptPair(it, similarity)
        }
        return choose(scored, guards, maxWrongShare, heldOut, seed)
    }

    public companion object {
        /** Half to choose on, half to measure on. */
        public const val DEFAULT_HELD_OUT: Double = 0.5

        private const val MAX_GUARDS = 62

        /** A guard is dropped only for at least this many more correct answers on the choosing part. */
        private const val MIN_GAIN = 2
        private const val MIN_GAIN_SHARE = 0.005

        /**
         * [calibrate] for pairs whose similarity is already known, such as the ones a replayed log
         * produced. Calls no embedder.
         */
        public fun choose(
            pairs: List<ScoredPromptPair>,
            guards: List<MatchGuard> = MatchGuards.standard(),
            maxWrongShare: Double,
            heldOut: Double = DEFAULT_HELD_OUT,
            seed: Int = 0,
        ): PolicyReport {
            require(guards.size <= MAX_GUARDS) { "at most $MAX_GUARDS guards, was ${guards.size}" }
            require(maxWrongShare in 0.0..1.0) { "maxWrongShare must be within [0.0, 1.0], was $maxWrongShare" }
            require(heldOut in 0.1..0.9) { "heldOut must be within [0.1, 0.9], was $heldOut" }

            val judged = pairs.map { JudgedPair(it.similarity, it.pair.shouldMatch, vetoes(guards, it.pair)) }
            val (fitting, measuring) = PairSplit.of(pairs.map { it.pair }, heldOut, seed)
            val fit = Fit(fitting.map { judged[it] })
            val held = measuring.map { judged[it] }
            for ((name, part) in listOf("choosing" to fitting, "measuring" to measuring)) {
                val matching = part.count { pairs[it].pair.shouldMatch }
                require(matching > 0 && matching < part.size) {
                    "the $name part has $matching of ${part.size} pairs that should match; both kinds are " +
                        "needed in each. Pass more pairs, or more pairs that do not share a prompt."
                }
            }

            val everyGuard = (1L shl guards.size) - 1
            val chosen = fit.choose(everyGuard, maxWrongShare)
            val thresholdOnly = fit.alone(0L, maxWrongShare)
            val allGuards = fit.alone(everyGuard, maxWrongShare)
            return PolicyReport(
                maxWrongShare = maxWrongShare,
                policy = chosen?.let { setting ->
                    CalibratedPolicy(setting.threshold, guards.filterIndexed { i, _ -> setting.runs(i) })
                },
                chosenOn = chosen?.let { outcome(fit.pairs, it) },
                measured = chosen?.let { outcome(held, it) },
                thresholdOnly = thresholdOnly?.let { Alternative(it.threshold, outcome(held, it)) },
                allGuards = allGuards?.let { Alternative(it.threshold, outcome(held, it)) },
                guards = guards.mapIndexed { i, guard ->
                    GuardEvidence(
                        guard = guard.name,
                        kept = chosen == null || chosen.runs(i),
                        refusedWrong = fit.pairs.count { it.vetoes and (1L shl i) != 0L && !it.shouldMatch },
                        refusedCorrect = fit.pairs.count { it.vetoes and (1L shl i) != 0L && it.shouldMatch },
                    )
                },
            )
        }

        /** The direction a lookup uses: the later prompt is the query, the earlier one is cached. */
        private fun vetoes(guards: List<MatchGuard>, pair: PromptPair): Long {
            var bits = 0L
            for ((index, guard) in guards.withIndex()) {
                if (guard.evaluate(pair.b, pair.a) is GuardVerdict.Reject) bits = bits or (1L shl index)
            }
            return bits
        }

        private fun outcome(pairs: List<JudgedPair>, setting: Setting): PolicyOutcome {
            var correct = 0
            var wrong = 0
            for (pair in pairs) {
                if (pair.similarity < setting.threshold || pair.vetoes and setting.guards != 0L) continue
                if (pair.shouldMatch) correct++ else wrong++
            }
            return PolicyOutcome(pairs.size, pairs.count { it.shouldMatch }, correct, wrong)
        }
    }

    private class JudgedPair(val similarity: Double, val shouldMatch: Boolean, val vetoes: Long)

    /** A threshold and the guards beside it, as bits. [correct] is what it served on the choosing part. */
    private class Setting(val threshold: Double, val guards: Long, val correct: Int) {
        fun runs(index: Int): Boolean = guards and (1L shl index) != 0L
    }

    /** The choosing part, sorted once so that every candidate setting is one pass over it. */
    private class Fit(pairs: List<JudgedPair>) {
        val pairs: List<JudgedPair> = pairs.sortedByDescending { it.similarity }
        private val minGain = max(MIN_GAIN, (pairs.count { it.shouldMatch } * MIN_GAIN_SHARE).toInt())

        /** [best] with a margin if some threshold leaves one, and without it if none does. */
        fun alone(guards: Long, budget: Double): Setting? =
            best(guards, budget, STANDARD_ERROR) ?: best(guards, budget, NO_MARGIN)

        /** The threshold serving the most correct answers within [budget] beside [guards], if any does. */
        private fun best(guards: Long, budget: Double, margin: Double): Setting? {
            var correct = 0
            var wrong = 0
            var best: Setting? = null
            for ((index, pair) in pairs.withIndex()) {
                if (pair.vetoes and guards == 0L) {
                    if (pair.shouldMatch) correct++ else wrong++
                }
                // Equal similarities cannot be told apart by a threshold, so only the last of a run is one.
                if (index + 1 < pairs.size && pairs[index + 1].similarity == pair.similarity) continue
                if (correct == 0 || wilsonHigh(wrong, correct + wrong, margin) > budget) continue
                if (best == null || correct > best.correct) best = Setting(pair.similarity, guards, correct)
            }
            return best
        }

        /** Every guard on, then one fewer for as long as that is worth at least [minGain] answers. */
        fun choose(everyGuard: Long, budget: Double): Setting? =
            choose(everyGuard, budget, STANDARD_ERROR) ?: choose(everyGuard, budget, NO_MARGIN)

        private fun choose(everyGuard: Long, budget: Double, margin: Double): Setting? {
            var running = everyGuard
            var current = best(running, budget, margin)
            while (running != 0L) {
                var candidate: Setting? = null
                for (index in 0 until Long.SIZE_BITS) {
                    val bit = 1L shl index
                    if (running and bit == 0L) continue
                    val without = best(running and bit.inv(), budget, margin) ?: continue
                    if (candidate == null || without.correct > candidate.correct) candidate = without
                }
                if (candidate == null || candidate.correct < (current?.correct ?: 0) + minGain) break
                current = candidate
                running = candidate.guards
            }
            return current
        }

        private companion object {
            private const val STANDARD_ERROR = 1.0
            private const val NO_MARGIN = 0.0
        }
    }
}

/** A labelled pair with the similarity your embedder gave it. */
public data class ScoredPromptPair(
    public val pair: PromptPair,
    public val similarity: Double,
)

/** Divides pairs in two without letting one prompt appear on both sides. */
internal object PairSplit {

    /** Indices to choose on, and indices to measure on. */
    fun of(pairs: List<PromptPair>, heldOut: Double, seed: Int): Pair<List<Int>, List<Int>> {
        val links = Links(pairs)
        val largerPart = (pairs.size * max(heldOut, 1.0 - heldOut)).toInt()
        val chained = links.groups(largest = pairs.size)
        // Prompts written from one template are all near one another, and the chain can take in the whole
        // log. Then it has to be cut, and the pairs across the cut belong to neither part.
        val groups = if (chained.values.none { it.size > largerPart }) {
            chained
        } else {
            links.groups(largest = max(1, (pairs.size * min(heldOut, 1.0 - heldOut)).toInt() / PIECES))
        }

        val parts = listOf(Part(1.0 - heldOut), Part(heldOut))
        val partOf = HashMap<Int, Part>()
        for ((group, members) in groups.entries.shuffled(Random(seed)).sortedByDescending { it.value.size }) {
            val matching = members.count { pairs[it].shouldMatch }
            // The part furthest behind its share of this group's majority label takes it, which keeps
            // both the sizes and the balance of labels close to what was asked for.
            val part = if (matching * 2 >= members.size) {
                parts.minBy { it.matching / it.share }
            } else {
                parts.minBy { it.different / it.share }
            }
            part.matching += matching
            part.different += members.size - matching
            partOf[group] = part
        }
        for (index in pairs.indices) {
            val (a, b) = links.groupsOf(index)
            // A prompt met only across a cut is in no group of its own, and follows the other side.
            val part = partOf[a] ?: partOf[b] ?: parts.minBy { it.indices.size / it.share }
            if (partOf.getOrPut(a) { part } === partOf.getOrPut(b) { part }) part.indices += index
        }
        return parts[0].indices to parts[1].indices
    }

    /** Prompts joined by the pairs they appear in, however long the chain. */
    private class Links(private val pairs: List<PromptPair>) {
        private val ids = HashMap<String, Int>()
        private val ends = pairs.map { pair -> id(pair.a) to id(pair.b) }
        private var parent = IntArray(0)

        private fun id(prompt: String): Int = ids.getOrPut(prompt) { ids.size }

        /** Pairs by the group both their prompts are in, leaving out any that would make one too large. */
        fun groups(largest: Int): Map<Int, List<Int>> {
            parent = IntArray(ids.size) { it }
            val size = IntArray(ids.size)
            val inside = mutableListOf<Int>()
            for ((index, end) in ends.withIndex()) {
                val a = root(end.first)
                val b = root(end.second)
                val joined = if (a == b) size[a] + 1 else size[a] + size[b] + 1
                if (joined > largest) continue
                parent[a] = b
                size[b] = joined
                inside += index
            }
            return inside.groupBy { root(ends[it].first) }
        }

        fun groupsOf(pair: Int): Pair<Int, Int> = root(ends[pair].first) to root(ends[pair].second)

        private fun root(of: Int): Int {
            var node = of
            while (parent[node] != node) {
                parent[node] = parent[parent[node]]
                node = parent[node]
            }
            return node
        }
    }

    private class Part(val share: Double) {
        val indices = mutableListOf<Int>()
        var matching = 0
        var different = 0
    }

    /** Groups small enough for a part to be made of at least this many, so that labels still balance. */
    private const val PIECES = 4
}
