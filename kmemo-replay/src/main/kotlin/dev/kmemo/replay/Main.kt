package dev.kmemo.replay

import dev.kmemo.Embedder
import dev.kmemo.calibration.CalibratedPolicy
import dev.kmemo.calibration.PolicyCalibrator
import dev.kmemo.calibration.PolicyOutcome
import dev.kmemo.calibration.ReplayOutcome
import dev.kmemo.calibration.TrafficReplay
import dev.kmemo.embedder.local.LocalEmbedder
import dev.kmemo.guard.MatchGuards
import kotlinx.coroutines.runBlocking
import java.util.Locale
import kotlin.math.floor
import kotlin.system.exitProcess

public fun main(args: Array<String>) {
    if (args.isEmpty() || args.any { it == "--help" || it == "-h" }) return println(USAGE)
    try {
        runBlocking { println(run(parse(args.toList()))) }
    } catch (e: UsageException) {
        System.err.println(e.message)
        exitProcess(2)
    }
}

/** The whole command: reads the log, replays it, and returns what to print. */
internal suspend fun run(options: Options, embedder: Embedder = LocalEmbedder()): String {
    val prompts = readPrompts(options.log, options.field)
    val replay = TrafficReplay.of(prompts, embedder)
    return buildString {
        appendLine("${count(prompts.size)} prompts, ${count(replay.repeats)} of them exact repeats")
        appendLine()
        if (options.labelled != null) calibrated(options, replay) else uncalibrated(options, replay)
    }.trimEnd()
}

/** With no labels there is a hit rate and there is no error rate, and this says which of the two it has. */
private fun StringBuilder.uncalibrated(options: Options, replay: TrafficReplay) {
    appendLine("threshold   answered from cache   the same without guards" + if (options.priced) "   saved" else "")
    for (threshold in THRESHOLDS) {
        val guarded = replay.under(threshold)
        val bare = replay.under(threshold, MatchGuards.none())
        append("%9.2f%22s%26s".format(Locale.ROOT, threshold, percent(guarded.hitRate), percent(bare.hitRate)))
        appendLine(if (options.priced) "   ${options.saved(guarded)}" else "")
    }
    appendLine()
    appendLine("How many of those answers would have been wrong is not in the log.")
    if (options.labelTo == null) {
        appendLine("Write some pairs to label with --label-to pairs.jsonl.")
        return
    }
    val sample = replay.sample(options.pairs)
    if (sample.isEmpty()) {
        appendLine("No two prompts came closer than ${replay.floor}, so there is nothing to label either.")
        return
    }
    writePairs(options.labelTo, sample)
    appendLine("Wrote ${count(sample.size)} pairs to ${options.labelTo}, drawn at random from what a cache")
    appendLine("would consider.")
    appendLine("Set \"same\" to true where the answer to \"cached\" also answers \"prompt\", and to false elsewhere.")
    appendLine("Then: --labelled ${options.labelTo} --max-wrong ${options.maxWrong}")
}

private fun StringBuilder.calibrated(options: Options, replay: TrafficReplay) {
    val labelled = readLabelled(checkNotNull(options.labelled))
    if (labelled.isEmpty()) throw UsageException("${options.labelled} has no line with \"same\" set to true or false")
    val report = try {
        PolicyCalibrator.choose(labelled, maxWrongShare = options.maxWrong)
    } catch (e: IllegalArgumentException) {
        throw UsageException("${count(labelled.size)} labelled pairs are not enough: ${e.message}")
    }
    appendLine(report.summary())
    val policy = report.policy ?: return
    val measured = report.measured ?: return
    if (policy.threshold < replay.floor) {
        appendLine("The threshold is under ${replay.floor}, the lowest this replay looks at, so it stops here.")
        return
    }
    onTheLog(options, replay.under(policy), measured)
    appendLine()
    appendLine("To run it, with LocalEmbedder and no other model:")
    appendLine()
    appendLine(snippet(policy).prependIndent("    "))
}

/** The share of wrong answers is measured on the labels and the number of answers on the log. */
private fun StringBuilder.onTheLog(options: Options, outcome: ReplayOutcome, measured: PolicyOutcome) {
    appendLine("On this log, of every 1,000 prompts:")
    val repeats = perThousand(outcome.repeatRate)
    appendLine("  ${perThousand(outcome.hitRate)} answered from the cache, $repeats of them exact repeats")
    if (measured.served > 0) {
        val likely = perThousand(outcome.wrongRate(measured.wrongShare))
        val most = perThousand(outcome.wrongRate(measured.wrongShareHigh))
        appendLine("  $likely answered wrongly, and no more than $most at 95% confidence")
    }
    if (options.priced) appendLine("  ${options.saved(outcome)} saved over the whole log")
}

/** The policy as code. Guards are named only when some were dropped. */
private fun snippet(policy: CalibratedPolicy): String {
    val standard = MatchGuards.standard().map { it.name }
    val kept = policy.guards.map { it.name }
    // Rounded down, so that the pair the threshold was drawn at still clears it.
    val threshold = "%.4f".format(Locale.ROOT, floor(policy.threshold * 10_000) / 10_000)
    val guards = when (kept) {
        standard -> ""
        emptyList<String>() -> "\n    guards = MatchGuards.none()"
        else -> "\n    guards = MatchGuards.standard().filterNot { it.name in setOf(" +
            (standard - kept.toSet()).joinToString { "\"$it\"" } + ") }"
    }
    return "semanticCache(LocalEmbedder()) {\n    threshold = $threshold$guards\n}"
}

private val ReplayOutcome.repeatRate: Double get() = repeats.toDouble() / lookups

private val Options.priced: Boolean get() = costPerCall != null

private fun Options.saved(outcome: ReplayOutcome): String =
    "%,.2f %s".format(Locale.ROOT, (outcome.repeats + outcome.hits.size) * (costPerCall ?: 0.0), currency)

private fun count(value: Int): String = "%,d".format(Locale.ROOT, value)

private fun percent(share: Double): String = "%.1f%%".format(Locale.ROOT, share * 100)

private fun perThousand(share: Double): String = "%.1f".format(Locale.ROOT, share * 1000)

private val THRESHOLDS = listOf(0.98, 0.95, 0.92, 0.90, 0.88, 0.85, 0.80)
