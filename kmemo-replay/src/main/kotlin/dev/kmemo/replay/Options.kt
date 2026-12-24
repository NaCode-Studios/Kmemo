package dev.kmemo.replay

import java.io.File

/** What was asked for on the command line. */
internal class Options(
    val log: File,
    val field: String,
    val costPerCall: Double?,
    val currency: String,
    val labelTo: File?,
    val pairs: Int,
    val labelled: File?,
    val maxWrong: Double,
)

/** Something the person at the keyboard can fix. The message is all they are shown. */
internal class UsageException(message: String) : Exception(message)

internal val USAGE: String = """
    Replays a log of past prompts and reports what a semantic cache would have answered from it.
    Nothing is served, nothing leaves this machine, and no API key is needed.

      java -jar kmemo-replay.jar LOG [options]

    LOG holds one prompt per line, oldest first. A name ending in .jsonl or .ndjson holds one JSON object
    per line instead.

      --field NAME       the JSON field with the prompt in it                     (prompt)
      --cost AMOUNT      what one model call costs you, to show the saving
      --currency CODE    the currency of that amount                              (USD)

    Whether an answer would have been right is not in the log. To find out, label a sample of it:

      --label-to FILE    write pairs to label here
      --pairs N          how many                                                 (300)

    Set "same" to true or false on each line of that file, then pass it back:

      --labelled FILE    choose a threshold and guards on those pairs
      --max-wrong SHARE  of the answers reused, the share you accept to be wrong  (0.02)
""".trimIndent()

internal fun parse(args: List<String>): Options {
    val values = mutableMapOf<String, String>()
    val logs = mutableListOf<String>()
    val rest = args.iterator()
    while (rest.hasNext()) {
        val arg = rest.next()
        when {
            arg in OPTIONS -> values[arg] = value(arg, rest)
            arg.startsWith("--") -> throw UsageException("unknown option $arg")
            else -> logs += arg
        }
    }
    val log = logs.singleOrNull() ?: throw UsageException("one log is needed, and ${logs.size} were given")
    return Options(
        log = existing(log),
        field = values["--field"] ?: "prompt",
        costPerCall = values["--cost"]?.let { number("--cost", it) },
        currency = values["--currency"] ?: "USD",
        labelTo = values["--label-to"]?.let(::absent),
        pairs = number("--pairs", values["--pairs"] ?: "300", 1.0..MOST_PAIRS).toInt(),
        labelled = values["--labelled"]?.let(::existing),
        maxWrong = number("--max-wrong", values["--max-wrong"] ?: "0.02", 0.0..1.0),
    )
}

private fun value(option: String, rest: Iterator<String>): String =
    if (rest.hasNext()) rest.next() else throw UsageException("$option needs a value")

private fun existing(path: String): File =
    File(path).also { if (!it.isFile) throw UsageException("no such file: $path") }

/** Labels take somebody an afternoon, so a second run never writes over them. */
private fun absent(path: String): File =
    File(path).also { if (it.exists()) throw UsageException("$path exists; labels are not overwritten") }

private fun number(
    option: String,
    value: String,
    range: ClosedFloatingPointRange<Double> = 0.0..Double.MAX_VALUE,
): Double =
    value.toDoubleOrNull()?.takeIf { it in range }
        ?: throw UsageException("$option needs a number from ${range.start} up, not $value")

private val OPTIONS =
    setOf("--field", "--cost", "--currency", "--label-to", "--pairs", "--labelled", "--max-wrong")
private const val MOST_PAIRS = 1_000_000.0
