# Scoring the corpora with GPTCache

`compare.py` hands GPTCache's own similarity evaluator the labelled pairs the guards are measured on and
writes what it scored each one to `kmemo-core/src/jvmTest/resources/gptcache-comparison.json`.
`ComparativeBenchmarkTest` reads that file and publishes GPTCache with and without the guards in
[`docs/MEASUREMENTS.md`](../../docs/MEASUREMENTS.md#in-front-of-two-caches-somebody-else-ships).

## Running it

Python 3.11 is required. The comments in `requirements.txt` say which library imposes which pin.

```bash
python3.11 -m venv .venv
.venv/bin/pip install -r requirements.txt
.venv/bin/python compare.py
```

The first run downloads an ONNX model from the Hugging Face hub.

GPTCache's evaluator calls `tokenizer.encode_plus`, which transformers 5 removed, and needs the
`token_type_ids` that the ALBERT tokenizer no longer returns by default. `compare.py` forwards both to their
documented replacements. Pinning transformers to 4.57.6 would have worked too, at the price of two
high-severity advisories that have no fix below 5.

## Why this is a script and not a test

It needs a Python toolchain and a model download, for a number that changes only when a corpus does. So the
script and its output are committed and CI checks the link between them: every recorded row carries the
SHA-256 of the corpus it was measured on, and the build fails if a corpus grows without a second run.

## A broken evaluator looks like a strict one

`OnnxModelEvaluation.evaluation` wraps its whole body in `except Exception: return 0`. A missing model file,
a tokenizer method that moved or a tensor of the wrong shape comes back as a similarity of zero, which reads
as GPTCache confidently refusing the pair. A harness that trusted it would report that GPTCache refuses
everything.

So nothing trusts a score until the evaluator has proved it works:

- `verify_evaluator` calls `inference` directly, outside the `try`, so a broken install raises.
- It then requires the evaluator to serve a restated sentence and refuse two unrelated ones, under
  GPTCache's own threshold.
- Any `0.0` produced during the run is scored again through `inference`. A real zero survives and a
  swallowed exception raises.

The check asks whether the evaluator functions. It never asks whether it agrees with the guards about a hard
pair, because disagreement is what is being measured.

## If a figure is wrong

Open an issue, or change `compare.py` and run it. The configuration is GPTCache's own default for that
evaluator, the versions are recorded in the output, and the score of every pair is there to check.

## What is left out

GPTCache's default evaluator, `SearchDistanceEvaluation`, scores the distance the retrieval step already
produced. That is a similarity threshold, and the JVM side measures those on three models.

Nothing is timed, because a JVM figure against a Python one compares runtimes.
