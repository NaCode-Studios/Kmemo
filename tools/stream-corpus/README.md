# Two streams of prompts with an answer key

A labelled pair says whether a guard is right about two prompts. How often a caller gets a wrong answer also
depends on how often two such prompts meet, and that is a property of traffic. `fetch.py` downloads two
public datasets that come as a stream, with a label saying which prompts share an answer.

```bash
python3 -m venv .venv
.venv/bin/pip install -r requirements.txt
.venv/bin/python fetch.py
```

It writes `../../build/stream-corpus/{search,arena}.json`, which `TrafficMeasurementTest` replays. Without
them the test says it was skipped; CI passes `-PstreamCorpusRequired=true` and fails instead.

## What it fetches

The first ten thousand rows of each, in dataset order. Both were assembled for the
[vCache paper](https://arxiv.org/abs/2502.03771) and are published under Apache-2.0.

| | Source | How two prompts come to share a class |
| --- | --- | --- |
| `search` | [`vCache/SemBenchmarkSearchQueries`](https://huggingface.co/datasets/vCache/SemBenchmarkSearchQueries), from the ORCAS log of search engine queries | GPT-4.1-nano judged that one response serves both |
| `arena` | [`vCache/SemBenchmarkLmArena`](https://huggingface.co/datasets/vCache/SemBenchmarkLmArena), from prompts written to chat models | GPT-4.1-nano wrote one as a rewording of the other |

The files are gigabytes, nearly all of it embeddings and responses. The script reads two columns over range
requests, about 13 MB. A range cannot be checked against the hash of the whole file, so what is pinned is the
revision and the hash of the rows that came out.

## What the labels are worth

No person checked them, and the datasets report no accuracy for them.

On `arena` the flaw can be counted. Every class grew from a prompt drawn at random, so when two draws were
the same question, its rewordings are split over two classes and count as wrong answers for each other. The
measurement publishes how often that shows in prompts that are word for word the same, and no error rate
below that share means anything.

On `search` a language model's judgement is the truth. Compare settings with it, and do not quote its error
rate as what people would have said.

## The similarities

`neighbours.py` finds, for each prompt, the earlier ones close to it, and writes their positions and cosines
to `kmemo-core/src/jvmTest/resources/stream-neighbours.txt`. That file is committed so that a build needs no
embedding model. Its header names the model, the revision and the floor. Running it needs
`sentence-transformers` and the 130 MB model it downloads.
