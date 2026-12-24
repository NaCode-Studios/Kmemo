# The near-miss specification

A cache that serves the wrong answer looks, in its own metrics, exactly like a cache that is working. This
directory holds what is needed to measure the difference on any cache, in any language, without taking this
project's word for anything.

| | |
| --- | --- |
| [`corpus/SCHEMA.json`](corpus/SCHEMA.json) | What a labelled corpus of prompt pairs looks like. JSON Schema 2020-12. |
| [`corpus/METRIC.md`](corpus/METRIC.md) | The false-hit rate, the both-directions rule, the confidence interval, and the discipline that has to travel with the data. |
| [`guards/SPEC.md`](guards/SPEC.md) | Eleven rules about text, stated so they can be implemented without reading this repository's Kotlin. |
| [`guards/vectors.json`](guards/vectors.json) | A decided verdict per rule per pair, against the English pack. |
| [`vocabulary/`](vocabulary) | The word lists the rules read, one file per language: English, Italian, Spanish, German and French. |

## Two implementations

The Kotlin library is one. The [Python package](../python) is the other. It reads the same vocabulary files
and shares no code with the first. The build writes down every verdict of the Kotlin guards on every pair of
every corpus and fails when Python disagrees about one of them. Agreement on the published rates would not
be enough, because two mistakes can cancel in a rate.

## Scoring your own cache

Write a function that takes the prompt and the cached prompt and returns whether you would serve, and
[`kmemo score`](../python/README.md#score-your-own-cache) runs it on any file in the shape of
`corpus/SCHEMA.json`.

If a figure this project publishes about somebody else's software is wrong, open an issue with the
configuration that shows it. The harness, the versions and the score of every pair are committed under
[`tools/gptcache-comparison`](../tools/gptcache-comparison), so a correction is a change to a file and a
second run.

## Versioning

The directory ships as one archive, `kmemo-corpus-<version>.zip`, built by `./gradlew corpusBundle` and
attached to each GitHub Release with the corpora and the Python package. Its manifest carries a SHA-256 per
file, so a figure quoted against a version names bytes.

The fetched corpora are not in it, because they are other people's data under their own licences. The
scripts that download them are, under `fetch/`, each pinned to a dataset revision whose bytes it verifies.

## Conformance

An implementation is conformant for a rule when it reproduces that rule's verdict on every vector naming it.
Reason strings, tokenizers and internal structure are outside conformance, and the word lists are data: an
implementation that supplies its own is still conformant. `guards/SPEC.md` says so precisely, and names the
rules whose description could not avoid a particular tokenization.

## The rule that travels with the data

Read `corpus/METRIC.md` before quoting a score. A corpus published without its discipline will be fitted
against and then quoted, and a split whose failures somebody has read is spent whether or not they say so.
The `standing` field in the schema makes that part of the number.
