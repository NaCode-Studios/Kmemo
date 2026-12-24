# What a verifier catches that the guards do not

The guards refuse most near misses on the written corpora and let the rest through. A `Verifier` is for
the rest. `measure.py` runs one named verifier over the lookups in `response-corpus.json` and records what
it decided about each. `VerifierCatchRateTest` turns those verdicts into the published rate, counting only
the lookups the guards still serve.

## Running it

```bash
python3.11 -m venv .venv
.venv/bin/pip install -r requirements.txt
.venv/bin/python measure.py
```

The first run downloads the model, so it needs network access.

## The reference implementation, named

`Verifier` is caller-supplied, so a catch rate is only interpretable against a named implementation and
a named model. This one is `sentence_transformers.CrossEncoder` over
**`cross-encoder/quora-distilroberta-base`**, a duplicate-question classifier, serving when the
duplicate probability reaches 0.5. Both names travel with every number it produces.

It is a cross-encoder rather than a language model because it is free, so anyone can run this again. Your
own verifier will behave differently. What this shows is how much of the rest a model can catch at all when
it reads both prompts.

## It records verdicts, never a rate

When a guard improves, fewer lookups are left for the verifier, and a recorded percentage would describe a
set that no longer exists. So the file holds the verdicts, and the build works out the rate from the lookups
the guards serve on the day it runs.

There is no floor on that rate in CI, since it depends on somebody else's model. The build checks that the
verdicts belong to the current corpus and that every lookup left over has one.

## The paraphrases are scored too

A verifier that refuses everything has a perfect catch rate. The harness scores the paraphrase lookups
the guards keep for the same reason the guard measurements do: the catch rate is worth nothing without
the hit rate it costs beside it.
