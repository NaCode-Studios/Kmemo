# kmemo for Python

A semantic cache answers a new prompt with the answer stored for a similar one. "Convert 250 USD to EUR" is
very similar to "Convert 100 USD to EUR", and the answer to one is wrong for the other. This package is the
check that goes between finding a candidate and serving it: eleven rules that read the two prompts and look
for a different amount, name, unit, date, negation or direction.

```bash
pip install https://github.com/NaCode-Studios/Kmemo/releases/download/v2.4.0/kmemo-2.4.0-py3-none-any.whl
```

```python
from kmemo import Guards

guards = Guards()
guards.allows("How can I reverse a Python list?", "How do I reverse a list in Python?")   # True
guards.allows("Convert 250 USD to EUR", "Convert 100 USD to EUR")                         # False
str(guards.check("Convert 250 USD to EUR", "Convert 100 USD to EUR"))                     # 'refused by numeric'
```

It has no dependencies, loads no model and makes no network call.

It is not a cache. Keep the one you have and ask the guards before you serve. For the cache itself, with
stores, single-flight, invalidation and a calibrator that picks the threshold and the guards on your own
pairs, see the [Kotlin library](https://github.com/NaCode-Studios/Kmemo).

## Inside GPTCache

`GuardedEvaluation` goes in front of whichever evaluation you already use. A refused candidate never reaches
it, so its model does not run for that candidate either.

```python
from gptcache import cache
from gptcache.similarity_evaluation import OnnxModelEvaluation
from kmemo.gptcache import GuardedEvaluation

cache.init(similarity_evaluation=GuardedEvaluation(OnnxModelEvaluation()))
```

What that changes on two labelled sets of prompt pairs, with GPTCache 0.1.44:

| | Wrong answers served | Right answers served |
| --- | --- | --- |
| held-out, GPTCache | 19 of 86 | 20 of 42 |
| held-out, with the guards | 9 of 86 | 19 of 42 |
| validation, GPTCache | 11 of 102 | 23 of 51 |
| validation, with the guards | 5 of 102 | 21 of 51 |

The rules were adjusted while looking at those pairs, so expect less on your own.
[The measurements](https://github.com/NaCode-Studios/Kmemo/blob/main/docs/MEASUREMENTS.md) include text
nobody read while writing the rules, and there the gain is smaller and sometimes not worth its cost. Score
your own traffic before you turn anything on.

## Score your own cache

A corpus is a JSON file of labelled pairs:

```json
{ "pairs": [
  { "a": "Convert 250 USD to EUR", "b": "Convert 100 USD to EUR", "shouldMatch": false },
  { "a": "What causes jet lag?", "b": "Why do people get jet lag?", "shouldMatch": true }
] }
```

A decider is a function that takes the prompt and the cached prompt and says whether you would serve:

```python
# mycache.py
def serve(prompt, cached):
    return similarity(prompt, cached) > 0.92
```

```bash
kmemo score pairs.json                              # the guards
kmemo score pairs.json --decider mycache:serve      # your cache
```

Each line reports the share of near misses refused and of paraphrases kept, with 95% intervals. Every pair is
asked both ways round, because either prompt could be the one already cached. The corpora this project
publishes are attached to each [release](https://github.com/NaCode-Studios/Kmemo/releases) in this format.

## Options

`Guards("short-questions")` also reads differences in prompts of three words.
`Guards("public-questions")` compares names whatever their case or ending, for text typed in a hurry.
`Guards(language="de")` reads German; there are packs for `en`, `it`, `es`, `de` and `fr`, and
`Vocabulary.load` takes one of your own. `Guards(without=["substitution"])` leaves a guard out.

## The same rules as the library

The rules are [published as a specification](https://github.com/NaCode-Studios/Kmemo/tree/main/spec), and this
package shares no code with the Kotlin one. On every change the build compares the verdicts of the two, guard
by guard, on every pair of every corpus it has, and one disagreement fails it. The two are released together
under one version number.

Apache-2.0.
