package dev.kmemo.calibration

import dev.kmemo.guard.MatchGuard
import dev.kmemo.internal.Format
import kotlin.math.sqrt

/** A threshold and the guards to run beside it, chosen together by [PolicyCalibrator]. */
public class CalibratedPolicy(
    /** Minimum similarity for a cached prompt to be considered. */
    public val threshold: Double,
    /** The guards that earned their place on your pairs, in the order they run. */
    public val guards: List<MatchGuard>,
) {
    override fun toString(): String =
        "CalibratedPolicy(threshold=${Format.fixed(threshold, 4)}, guards=${guards.map { it.name }})"
}

/** What a setting served over a set of pairs. */
public class PolicyOutcome(
    /** Pairs judged. */
    public val pairs: Int,
    /** Pairs one answer really does serve. */
    public val matching: Int,
    /** Answers served that were right. */
    public val servedCorrect: Int,
    /** Answers served that were wrong. */
    public val servedWrong: Int,
) {
    /** Answers served, right or wrong. */
    public val served: Int get() = servedCorrect + servedWrong

    /** Of the answers served, the share that was wrong. Zero when nothing was served. */
    public val wrongShare: Double get() = if (served == 0) 0.0 else servedWrong.toDouble() / served

    /**
     * The highest [wrongShare] this sample is still compatible with: the upper end of its 95% Wilson
     * interval. `1.0` when nothing was served, because nothing was measured.
     */
    public val wrongShareHigh: Double get() = wilsonHigh(servedWrong, served, Z_95)

    /** Of the pairs that could have been served, the share that was. */
    public val recall: Double get() = if (matching == 0) 0.0 else servedCorrect.toDouble() / matching

    override fun toString(): String = "PolicyOutcome(served=$served, wrong=$servedWrong, recall=$recall)"

    private companion object {
        private const val Z_95 = 1.959964
    }
}

/** The upper end of Wilson's score interval for [count] of [trials], [z] standard errors out. */
internal fun wilsonHigh(count: Int, trials: Int, z: Double): Double {
    if (trials == 0) return 1.0
    val n = trials.toDouble()
    val p = count / n
    val z2 = z * z
    val spread = z * sqrt(p * (1 - p) / n + z2 / (4 * n * n))
    return ((p + z2 / (2 * n) + spread) / (1 + z2 / n)).coerceAtMost(1.0)
}

/** A simpler setting measured on the same pairs, so the chosen one has something to be better than. */
public class Alternative(
    /** The threshold this alternative chose for itself, on the choosing part. */
    public val threshold: Double,
    /** What it served on the pairs kept aside. */
    public val measured: PolicyOutcome,
)

/** What one guard did, alone, on the pairs the policy was chosen on. */
public class GuardEvidence(
    /** [MatchGuard.name]. */
    public val guard: String,
    /** Whether the chosen policy runs it. */
    public val kept: Boolean,
    /** Pairs it refused that needed a different answer. */
    public val refusedWrong: Int,
    /** Pairs it refused that could have been served. */
    public val refusedCorrect: Int,
)

/** What [PolicyCalibrator] chose, and what that is worth on pairs that had no part in the choice. */
public class PolicyReport(
    /** The budget asked for: of the answers served, the share accepted to be wrong. */
    public val maxWrongShare: Double,
    /**
     * The policy to run, or `null` when no threshold met the budget with any guards. A
     * [dev.kmemo.Verifier] or a better embedder is what helps then; a lower bar for "correct" is not.
     */
    public val policy: CalibratedPolicy?,
    /** The policy on the pairs it was chosen on. Optimistic by construction. */
    public val chosenOn: PolicyOutcome?,
    /** The policy on the pairs kept aside. **This is the number to believe.** */
    public val measured: PolicyOutcome?,
    /** The best threshold with no guards, on the same pairs kept aside. */
    public val thresholdOnly: Alternative?,
    /** The best threshold with every guard, on the same pairs kept aside. */
    public val allGuards: Alternative?,
    /** What each guard did, in the order they run. */
    public val guards: List<GuardEvidence>,
) {
    /** Whether the share observed on the pairs kept aside is within the budget. */
    public val meetsBudget: Boolean get() = measured != null && measured.wrongShare <= maxWrongShare

    /**
     * Whether the pairs kept aside are enough to say so at 95%, rather than only consistent with it.
     *
     * A small budget needs many pairs. With no wrong answer at all among them, showing that at most 2%
     * are wrong still takes 189 answers served.
     */
    public val confirmsBudget: Boolean get() = measured != null && measured.wrongShareHigh <= maxWrongShare

    /** A printable account: what was chosen, what it is worth, and what each guard did. */
    public fun summary(): String = buildString {
        if (policy == null || measured == null) {
            appendLine("No threshold keeps wrong answers within ${percent(maxWrongShare)} of those served.")
            appendLine("Add a Verifier, try another embedder, or accept a larger share.")
        } else {
            appendLine("threshold ${Format.fixed(policy.threshold, 3)}, ${policy.guards.size} of ${guards.size} guards")
            appendLine()
            appendLine("On ${measured.pairs} pairs that had no part in the choice:")
            appendLine("                       served   wrong   wrong share   reused")
            appendLine(row("this policy", measured))
            allGuards?.let { appendLine(row("every guard", it.measured)) }
            thresholdOnly?.let { appendLine(row("threshold alone", it.measured)) }
            appendLine()
            appendLine(verdict(measured))
        }
        appendLine()
        appendLine("guard                  kept   refused rightly   refused wrongly")
        for (guard in guards) {
            appendLine(
                "  " + guard.guard.padEnd(NAME_WIDTH) +
                    Format.padStart(if (guard.kept) "yes" else "no", 4) +
                    Format.padStart(guard.refusedWrong.toString(), 18) +
                    Format.padStart(guard.refusedCorrect.toString(), 18),
            )
        }
    }

    private fun verdict(measured: PolicyOutcome): String {
        val budget = percent(maxWrongShare)
        val high = percent(measured.wrongShareHigh)
        return when {
            measured.served == 0 -> "It served nothing there, so nothing was measured. Pass more pairs."
            confirmsBudget -> "Within the $budget budget: at most $high wrong, at 95% confidence."
            meetsBudget -> "Within the $budget budget on these pairs, but this few cannot rule out $high."
            else -> "Over the $budget budget: expect ${percent(measured.wrongShare)} wrong, up to $high."
        }
    }

    private fun row(name: String, outcome: PolicyOutcome): String =
        "  " + name.padEnd(NAME_WIDTH) +
            Format.padStart(outcome.served.toString(), 7) +
            Format.padStart(outcome.servedWrong.toString(), 8) +
            Format.padStart(percent(outcome.wrongShare), 14) +
            Format.padStart(percent(outcome.recall), 9)

    private fun percent(share: Double): String = Format.fixed(share * PERCENT, 1) + "%"

    private companion object {
        private const val NAME_WIDTH = 19
        private const val PERCENT = 100.0
    }
}
