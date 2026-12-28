# What has been measured

Kmemo's argument is that a semantic cache can refuse the wrong answer, and an argument like that is only
worth what its evidence is worth. The README carries the headline figures. This document carries the
rest: the methodology, the per-axis breakdowns, and the results that came out badly.

Every table here is written by the test under it: the test renders the rows, records them in
[figures.json](figures.json), and fails when this page says anything else. The sentences around the tables
are still written by people. [CORPUS.md](CORPUS.md) describes the labelled data and the rules that keep it
honest.

## The guard chain, per corpus

Five splits, and the column that matters most is the one saying what each number is worth. Every rate
carries its 95% Wilson interval, because a rate from 102 pairs and a rate from 4,464 are not the same
kind of number and a table that prints them in one column says they are.

| Split | Standing | Written by |
| --- | --- | --- |
| tuned | in-sample | this project, with the guards in view |
| held-out | retired | this project, after the guards existed; failures since read |
| validation | retired | this project, blind; failures since read |
| qqp | blind | the public, on Quora, labelled by Quora, 2015 to 2017 |
| external | blind | Google Research, 2019, PAWS-Wiki `test` |

| Split | Near misses rejected | Paraphrases kept |
| --- | --- | --- |
| tuned | in-sample, not evidence | in-sample, not evidence |
| held-out | 71% ±9 (61/86) | 88% ±10 (37/42) |
| validation | 68% ±9 (69/102) | 88% ±9 (45/51) |
| qqp | 65% ±2 (1634/2500) | 79% ±1 (2219/2796) |
| external | 14% ±1 (647/4464) | 79% ±1 (2807/3536) |

Guard-only: no `Verifier` is in the loop, so these describe the free lexical layer rather than the cache
as a whole.

Three things in that table were not knowable before `2.3.0`.

**The question-register figure survives at scale.** The written splits reported 68% and 71% on 86 and
102 near misses, which supports an interval nine points wide in each direction. On 2,500 external near
misses in the same register the chain catches 65%, inside both. The small numbers were not lucky.

**Paraphrase retention was overstated.** The written splits say 88%; external questions say 79%. A fifth
of genuine hits are refused and paid for with a model call, and the small splits did not show it.

**Two of the old rows are retired rather than blind.** Their failures have been read, which cannot be
undone. They keep their floors as regression gates, and they stop being the number to quote.

```bash
./gradlew :kmemo-core:jvmTest --tests '*CorpusTest*'
python tools/external-corpus/fetch.py && ./gradlew :kmemo-core:jvmTest --tests '*ExternalCorpusTest*'
python tools/qqp-corpus/fetch.py && ./gradlew :kmemo-core:jvmTest --tests '*QqpCorpusTest*'
```

## What each guard contributes inside the chain

Every guard has been scored alone since `1.0` and never as a member, so an argument about whether
eleven guards earn their place had numbers on neither side. **Alone** is what a third party installing
one guard would get. **Unique** is what the chain would lose if it were removed, computed by holding
each pair against the chain with that guard taken out.

On the two blind splits:

| Guard | qqp: alone | qqp: unique | external: alone | external: unique |
| --- | --- | --- | --- | --- |
| numeric | 206 | 82 | 29 | 26 |
| unit | 1 | 0 | 0 | 0 |
| temporal | 2 | 1 | 0 | 0 |
| negation | 30 | 25 | 0 | 0 |
| antonym | 8 | 4 | 0 | 0 |
| entity | 1,003 | 214 | 524 | 511 |
| substitution | 1,193 | 339 | 42 | 38 |
| scope | 0 | 0 | 0 | 0 |
| direction | 2 | 2 | 26 | 26 |
| sub-span | 94 | 75 | 39 | 33 |
| lexical-divergence | 0 | 0 | 0 | 0 |

Read on the 188 pairs of the two written splits, the same measurement says eight guards contribute
nothing unique. Read on 6,964 it says seven of the eleven carry unique catches on questions and five on
PAWS. **The claim that most of the chain is redundant was a sample-size artefact**, and it is the
clearest thing the larger splits have corrected.

`lexical-divergence` is the exception and it stays. It has never caught anything on any split and has
cost five paraphrases in 6,471, and that zero is not evidence: every pair in every corpus was written or
selected *as a pair*, so two prompts sharing almost nothing never appear, and the only way they reach a
guard is when an embedder proposes one for the other. No corpus here can contain the case it exists
for. The argument is in the guard's own documentation, where somebody proposing to delete it will read
it.

### What the chain costs

The other half of that argument, which nothing here had measured either. Wall clock on one JVM over
2,410 pairs in both directions, every guard run on every candidate:

| | Per candidate |
| --- | --- |
| the whole chain | ~24 µs |
| the most expensive single guard (`sub-span`) | ~3.4 µs |
| the chain without `lexical-divergence` | ~22 µs |

`SemanticCache` stops at the first rejection, so a lookup pays the full figure only when every guard
abstains, which is the case that ends in a hit. Against an embedding round trip of 50 to 200 ms, the
guard layer is not where a lookup's time goes, and performance is not a reason to remove a guard.

```bash
./gradlew :kmemo-core:jvmTest --tests '*GuardChainCostTest*'
```

## The substitution floor, argued and then measured

`SubstitutionGuard` refuses to look below four content words, and the reason written beside it was a
verb: `define recursion` against `explain recursion` is a synonym rather than a swap. That is an
argument about **which** word differs, applied as a bound on **how many** words there are. Real
questions are short, so the proxy silences the guard on much of the traffic it exists for.

Read from the mechanism the floor is a crossover: the evidence is the *agreeing* part, which grows with
every extra word, against the risk that the one differing position is a synonym, which does not shrink
with length. That settles two things and not a third. A floor must exist, and two is below it, because
one agreeing word is no agreement. Where three sits against four is where a structural quantity crosses
an empirical one, and no reasoning about the guard produces it.

So it was measured, on the splits nobody here can tune.

| Split | minTokens 4 | minTokens 3 | 3, first position exempt |
| --- | --- | --- | --- |
| tuned | 76, 46 | 76, 45 | 76, 46 |
| held-out | 61, 37 | 65, 37 | 64, 37 |
| validation | 69, 45 | 84, 44 | 81, 45 |
| qqp | 1,634, 2,219 | 1,711, 2,165 | 1,699, 2,187 |
| external | 647, 2,807 | 647, 2,807 | 647, 2,807 |

Each cell is near misses caught, then paraphrases kept.

**Three is a trade, not a gain, and the trade is worse than one already declined.** It buys 77 catches
on the question split and pays 54 paraphrases for them, and costs the tuned split a paraphrase it has
never lost. That ratio is 1.4 to 1, against the 2.9 to 1 this project refused for `WordOrderGuard` in
`2.2.0`. The floor stays at four.

The validation column is why M54 came first. Read there alone, the change looks like fourteen points of
catch rate for one paraphrase, and that split's failures had been read while the hypothesis was being
formed. A number that large, published and then found to be an artefact of the corpus it was chosen
against, is the specific embarrassment the larger blind splits exist to prevent.

**What the mechanism does point at ships as a preset.** If the floor's subject is the verb, the bound
belongs on the verb, and in a question the verb sits at the head. `SubstitutionGuard.withHeadFloor`
applies the old floor only to a difference in the first content word:

| Split | Near misses caught | Paraphrases kept |
| --- | --- | --- |
| qqp | 1634 → 1699 | 2219 → 2187 |

Free on the tuned split, three and twelve extra catches on the two retired splits for no paraphrase at
all, and on external questions sixty-five wrong answers stopped for thirty-two extra API calls.
`MatchGuards.shortQuestions()` is the chain that opts in and `standard()` is untouched, because whether
that trade is worth it is a question about a domain rather than about a corpus.

```bash
./gradlew :kmemo-core:jvmTest --tests '*SubstitutionFloorTest*'
```

## Against a tuned threshold

The alternative to a guard is a better threshold, so the comparison has to give the threshold its best
chance. Each model below gets the threshold that keeps exactly as many genuine paraphrases as the guards
keep, chosen with the answers in view, which is more than a deployment can do. The remaining columns are
the share of near misses each side stops at that price.

| Split | Paraphrases kept by both | Guards | bge-small | MiniLM | langcache |
| --- | --- | --- | --- | --- | --- |
| held-out | 88% | 71% | 14% | 16% | 24% |
| validation | 88% | 68% | 41% | 31% | 64% |
| qqp | 79% | 65% | 81% | 74% | 95% |
| external | 79% | 14% | 30% | 34% | 48% |

The models are `BAAI/bge-small-en-v1.5`, `sentence-transformers/all-MiniLM-L6-v2` and
`redis/langcache-embed-v1`, the default of the semantic cache in Spring AI. That last one was trained on
Quora Question Pairs, so its `qqp` cell says nothing about questions it has not seen.

The result has two halves. On prompts that differ by one term, which is how the written splits were
built, the guards stop up to five times what the best threshold does. On questions typed by the public and
on PAWS, a tuned threshold stops more than the guards do alone. A fixed chain is therefore the right
default for one kind of traffic and the wrong one for another, and which kind you have cannot be read off
a table here. The next section is what to do about it.

The similarities are computed once by [tools/embedder-similarities](../tools/embedder-similarities) and
committed, one number per pair, so that checking this needs no model.

```bash
./gradlew :kmemo-core:jvmTest --tests '*ThresholdBaselineTest*'
```

## Choosing the threshold and the guards together

`PolicyCalibrator` takes labelled pairs and the share of wrong answers you accept among those served. It
starts from every guard, drops the ones that cost more hits than they are worth on your pairs, picks the
threshold beside them, and then measures the result on pairs that had no part in the choice. Every number
below is from that second half.

| Pairs | Embedder | Budget | Threshold alone | Every guard | Chosen together |
| --- | --- | --- | --- | --- | --- |
| written | bge-small-en-v1.5 | 30% | none | 72% reused, 31% wrong | 76% reused, 33% wrong |
| written | all-MiniLM-L6-v2 | 30% | none | 70% reused, 29% wrong | 76% reused, 27% wrong |
| written | langcache-embed-v1 | 30% | none | 63% reused, 17% wrong | 63% reused, 17% wrong |
| qqp | bge-small-en-v1.5 | 10% | 59% reused, 10% wrong | 56% reused, 10% wrong | 62% reused, 10% wrong |
| qqp | all-MiniLM-L6-v2 | 10% | 40% reused, 10% wrong | 49% reused, 9% wrong | 51% reused, 9% wrong |
| qqp | langcache-embed-v1 | 10% | 92% reused, 9% wrong | 74% reused, 9% wrong | 92% reused, 10% wrong |
| qqp | bge-small-en-v1.5 | 20% | 82% reused, 20% wrong | 74% reused, 19% wrong | 81% reused, 20% wrong |
| qqp | all-MiniLM-L6-v2 | 20% | 73% reused, 21% wrong | 74% reused, 19% wrong | 80% reused, 20% wrong |
| qqp | langcache-embed-v1 | 20% | 99% reused, 18% wrong | 78% reused, 19% wrong | 98% reused, 19% wrong |
| external | bge-small-en-v1.5 | 30% | 11% reused, 30% wrong | 9% reused, 29% wrong | 11% reused, 29% wrong |
| external | all-MiniLM-L6-v2 | 30% | 14% reused, 28% wrong | 13% reused, 29% wrong | 15% reused, 30% wrong |
| external | langcache-embed-v1 | 30% | 30% reused, 27% wrong | 19% reused, 26% wrong | 31% reused, 27% wrong |

`written` is the held-out and validation splits together. "None" means that no threshold met the budget.

No row is a large win over both alternatives. What the table shows is that neither alternative is safe to
pick blind: a threshold alone cannot meet the budget on the first population at all, every guard costs 18
points of reuse on the second with one of the models, and the choice made from data stays within a point
or two of whichever is better.

The budgets are large because these pairs are hard on purpose: half to two thirds of them are near misses,
where ordinary traffic has a few per cent. They are not the share of wrong answers a deployment would see.
PAWS shows the limit in the other direction. At 30% wrong, nothing here reuses even a third of the genuine
paraphrases, and that needs a `Verifier`.

```bash
./gradlew :kmemo-core:jvmTest --tests '*PolicyMeasurementTest*'
```

## On a stream of prompts, per lookup

Everything above is about pairs, and callers do not send pairs. How often one of them gets a wrong answer
also depends on how often two confusable prompts meet, and on what is in the cache when they do. So here
two public streams of ten thousand prompts are replayed in order through `TrafficReplay`, which makes the
decisions the cache makes. The first half fills the cache and the second half is measured.

`search` is real search engine queries, a few words each. `arena` is prompts written to chat models, each
followed by rewordings of it. [The fetch script's README](../tools/stream-corpus/README.md) says where they
come from and what their labels are worth. The embedder is bge-small-en-v1.5.

| Stream | Setting | Reused | Wrong, of the answers served | Wrong, per 1,000 prompts |
| --- | --- | --- | --- | --- |
| `search` | 0.90 alone | 43% | 47% | 127 |
| `search` | 0.90, every guard | 36% | 45% | 96 |
| `search` | 0.95 alone | 23% | 28% | 29 |
| `search` | 0.95, every guard | 19% | 27% | 23 |
| `search` | calibrated, at most 30% wrong | 20% | 27% | 24 |
| `arena` | 0.90 alone | 81% | 9% | 65 |
| `arena` | 0.90, every guard | 67% | 8% | 51 |
| `arena` | 0.95 alone | 59% | 8% | 40 |
| `arena` | 0.95, every guard | 49% | 8% | 35 |
| `arena` | calibrated, at most 15% wrong | 80% | 9% | 65 |

"Reused" is the share of the prompts an earlier answer could have served that got one. Exact repeats are
left out of it, because any cache answers those.

The guards do not earn their place on either stream. On `search` they do about what a slightly higher
threshold does. On `arena` they refuse a sixth of the good answers and the share of wrong ones hardly
moves. Prompts that differ by one amount or one name are what the guards are for, and these streams have
few of them.

A fixed threshold does no better, because the two streams want opposite ones: 0.90 is right for `arena`
and serves almost as many wrong answers as right ones on `search`. The calibrated rows had 300 labelled
pairs from the first half to go on and no other hint. On `search` they come out strict and on `arena` they
drop most of the guards and lower the threshold. Each is the middle of twenty draws of 300 pairs. The upper
bound the report gave before anything was served held for the second half in 20 of the 20 on `search` and
20 of the 20 on `arena`.

Read the `arena` error as a ceiling. Its labels contradict themselves: of the prompts that repeat an
earlier one but for case and punctuation, 46 of 490 are filed under a different answer. That is as large as
the error in the table, so this stream says what a setting costs in reuse and cannot say how often a good
setting is wrong.

The error also falls as the cache fills, since at first the right answer is often not there yet and a wrong
one is the nearest thing. A sample from the start of a log therefore overstates it.

```bash
python tools/stream-corpus/fetch.py
./gradlew :kmemo-core:jvmTest --tests '*TrafficMeasurementTest*'
```

## A preset for questions typed by the public

`entity` refuses when each prompt names something the other does not, and it reads a name as written. On
Quora questions outside every published split, four out of five of the pairs it refused alone were
genuine paraphrases: people type `Hire` and `hire`, `India` and `Indian`.
`MatchGuards.publicQuestions()` compares names whatever their case or ending.

| Split | Near misses caught | Paraphrases kept |
| --- | --- | --- |
| qqp | 1634 → 1614 | 2219 → 2243 |
| external | 647 → 551 | 2807 → 2897 |

It changes nothing on the three written splits. It does give up catches on both external ones, so it is a
preset rather than the default: a floor in this repository only moves up.

`substitution` had the same problem with words that mean the same thing in a question, `best` and
`greatest` for one. Treating thirty small groups of generic words as interchangeable recovers fourteen
paraphrases on `qqp` and loses no catch on any split, so that change is in every preset that runs the
guard.

```bash
./gradlew :kmemo-core:jvmTest --tests '*PublicQuestionsPresetTest*'
```

## In front of two caches somebody else ships

Both caches are handed the same pair, `a` arriving while `b` is cached, and asked only whether to serve it.
Then the same thing with the guards asked first.

| Corpus | Configuration | Wrong answers served | Right answers served | Precision |
| --- | --- | --- | --- | --- |
| held-out | GPTCache | 19 of 86 | 20 of 42 | 0.51 |
| held-out | GPTCache, with the guards | 9 of 86 | 19 of 42 | 0.68 |
| held-out | Spring AI | 23 of 86 | 21 of 42 | 0.48 |
| held-out | Spring AI, with the guards | 6 of 86 | 19 of 42 | 0.76 |
| validation | GPTCache | 11 of 102 | 23 of 51 | 0.68 |
| validation | GPTCache, with the guards | 5 of 102 | 21 of 51 | 0.81 |
| validation | Spring AI | 18 of 102 | 32 of 51 | 0.64 |
| validation | Spring AI, with the guards | 6 of 102 | 30 of 51 | 0.83 |

Precision is the share of the served answers that were right. The guards remove between half and three
quarters of the wrong answers either cache serves and cost at most two right ones. Both splits are
[retired](CORPUS.md#retirement-and-why-two-splits-are-in-it), so expect less on text the guards were not
built around: [the two streams](#on-a-stream-of-prompts-per-lookup) show how much less.

GPTCache is 0.1.44 with `OnnxModelEvaluation`, its cross-encoder, under its own model and its own threshold.
What GPTCache uses when you configure nothing is `SearchDistanceEvaluation`, a similarity threshold, and
[the section on thresholds](#against-a-tuned-threshold) measures those on three models.

Spring AI is the `SemanticCacheAdvisor` of 2.1.1 as it is configured by default: the nearest entry above
0.95 under `redis/langcache-embed-v1`. That number is not a cosine. The Redis store reports
`(2 - distance) / 2`, and the distance is one minus the cosine, so the default serves anything above a
cosine of 0.90. That model was trained on Quora's question pairs, which is why `qqp` is not in this table.

```bash
./gradlew :kmemo-core:jvmTest --tests '*ComparativeBenchmarkTest*'
```

GPTCache is a Python package that downloads a model, so [a script](../tools/gptcache-comparison) runs it and
its score for every pair is committed. The build fails when a corpus changes and the script has not been run
again. Nothing here is timed, because a JVM figure beside a Python one compares runtimes.

## German, Spanish and French

The guards read word lists, and there is [a pack per language](../spec/vocabulary). This is what the packs
are worth on PAWS-X, the PAWS sentences translated by people, which nobody here has read or written. Each
cell goes from the English lists to the language's own.

| Language | Near misses refused | Paraphrases kept |
| --- | --- | --- |
| German | 690 → 89 of 1073 | 339 → 756 of 895 |
| Spanish | 261 → 269 of 1092 | 718 → 689 of 907 |
| French | 242 → 247 of 1083 | 723 → 695 of 903 |

German is the one that needs its pack. It capitalizes every noun, so guards that take a capital for a name
refuse 556 of the 895 paraphrases, and most of what they refuse on the other side is refused for the same
bad reason. The German pack says that nouns are capitalized, and there the entity guard refuses only when an
acronym differs or when the nouns are the whole difference between the two prompts.

For Spanish and French the packs do not pay on this corpus: a few more catches, and three paraphrases lost
in a hundred. They exist for what it does not contain. It was built by moving words around, and in none of
the three languages does the unit, the temporal or the negation guard fire on it once. What those guards do
with translated questions is tested on
[pairs written here](../kmemo-core/src/jvmTest/kotlin/dev/kmemo/guard/LocalizedGuardsTest.kt), which shows
that they work and not how often.

There is no figure for Italian, because no labelled Italian pairs were found. If your traffic is not in
English, label some of it and let [the calibrator](#choosing-the-threshold-and-the-guards-together) choose
which guards stay.

```bash
python3 tools/language-corpus/fetch.py     # needs pyarrow
./gradlew :kmemo-core:jvmTest --tests '*LanguagePackTest*'
```

## The PAWS target, registered before the attempt

`2.1.0` published a number this project has to answer for: PAWS rejects 647 of 4,464 near misses, 14%,
against roughly 68% on the blind internal splits. The release notes explained it, and the explanation is
sound as far as it goes and is not a defence. Deliberately high lexical overlap is the precise case this
library exists for, and answering "that corpus is hard" concedes the thesis.

So there are two honest outcomes and this section commits to finding out which one is true rather than to
a particular one. Either a guard chain can be built that holds on high-overlap pairs, in which case the
current one is undertuned. Or it cannot, in which case the library needs a stated boundary: it catches
the near misses that arise in traffic, it does not catch adversarially constructed ones, and here is
where the line is.

**The target is written down here before any guard was changed**, because a number chosen after seeing
the result is a description rather than a target. What is already known, and what informs it, is the
per-register and per-length work above: register does not explain the gap, length explains much of it,
and `entity` alone already catches 11.8% of the declarative near misses at 73% precision where the whole
chain catches 14.5%.

| Outcome | Definition |
| --- | --- |
| **Success** | PAWS near-miss rejection reaches **25%**, roughly a doubling, **and** paraphrase retention stays at or above today's 79%, **and** no written split loses a catch or a paraphrase. |
| **Boundary** | Rejection improves but retention on PAWS falls below 79%, or any written split regresses. The gain was bought from the API-bill column, which is not an improvement this project counts. |
| **Failure** | Rejection stays under 25% under those constraints. |

25% rather than the 68% the internal splits reach, because PAWS is adversarial by construction and
parity with realistic traffic is not a reasonable bar. A doubling is falsifiable, it is far short of
parity, and it is stated before the attempt rather than after it.

**Failure is publishable and will be published.** The failure mode to avoid is the quiet one: a guard
tuned until PAWS improves, shipped without checking what it did to the other three splits. A cache that
rejects more paraphrases has not got better, it has moved cost from the wrong-answer column to the
API-bill column, and those two columns are not interchangeable.

### The result: the boundary case

The attempt was `WordOrderGuard`, and it was chosen from how PAWS is built rather than from what its
pairs contain. PAWS is Paraphrase Adversaries from Word Scrambling: its near misses carry the same words
in a different arrangement, which is the one shape the chain is structurally blind to, because every
guard in it but one compares sets and that one requires the order to match. `Flights from New York to
Miami` and `Flights from Miami to New York` differ in nothing any of them can see.

| Split | Near misses caught | Paraphrases kept |
| --- | --- | --- |
| tuned | 76 → 76 (91.6% → 91.6%) | 46 → 46 (100.0% → 100.0%) |
| held-out | 61 → 61 (70.9% → 70.9%) | 37 → 36 (88.1% → 85.7%) |
| validation | 69 → 70 (67.6% → 68.6%) | 45 → 45 (88.2% → 88.2%) |
| external | 647 → 1,772 (14.5% → 39.7%) | 2,807 → 2,417 (79.4% → 68.4%) |

**The target was cleared and the constraint was not.** PAWS rejection reached 39.7%, well past the 25%
registered, and it was paid for with 390 paraphrases there and one on held-out. That is the boundary case
as it was defined before the attempt: the gain came out of the API-bill column, and this project does not
count that as an improvement.

So the guard ships and **no preset carries it**. `MatchGuards.standard()` is byte-for-byte what it was, so
every figure above it is still the figure it was. A caller whose domain makes a wrong answer expensive
enough to buy at that price can add `WordOrderGuard()` to their chain deliberately, with the trade in
front of them.

### The boundary this draws

The honest statement the milestone asked for, now that it has a measurement behind it rather than a
guess. **Kmemo catches near misses that arise in traffic. It does not catch adversarially constructed
ones at a price worth paying.** The line is at roughly 40%: reaching it costs a ninth of the genuine
paraphrases on the same corpus, and the guard chain has no way to tell a reversed relation from a
reordered clause without reading the sentence, which is what a cross-encoder does and what a lexical
chain by definition does not.

That is not an argument for stopping. It is the number that says what the next thing would have to be:
something that reads structure rather than tokens, at a cost between a regular expression and a
transformer, and nothing in this repository is that yet.

```bash
python tools/external-corpus/fetch.py && ./gradlew :kmemo-core:jvmTest --tests '*PawsTargetTest*'
```

## Whether anything reads structure between a regular expression and a transformer

M34 closed with a sentence rather than a number: what would have to come next is something that reads
structure rather than tokens, at a cost between a regular expression and a transformer, and nothing
here was that. Two candidates were built and measured, both pure Kotlin, neither with a model file or
a dependency.

**`slot-order` reads argument roles.** A relation word splits a prompt into what sits on each side of
it, so `from London to Tokyo` and `from Tokyo to London` are one relation with its arguments
exchanged, and a fronted phrase is not. It is the cheap approximation of the part-of-speech tagger
that would do this properly.

**`learned` is a linear classifier over eight cheap features**, weights fitted by full-batch gradient
descent on the tuned split alone, with the classes balanced because every corpus here is two thirds
near misses by construction.

| On the external question split | Near misses caught | Paraphrases kept |
| --- | --- | --- |
| the lexical chain | 1,634 of 2,500 | 2,219 of 2,796 (79%) |
| chain + `slot-order` | 1,634 of 2,500 | 2,219 of 2,796 (79%) |
| `learned` alone | 1,964 of 2,500 | 786 of 2,796 (28%) |

**Both fail, and they fail differently.** `slot-order` adds nothing: zero unique catches on 6,964
blind pairs, because `direction` reaches the same reversals first and the cases it would add are ones
no corpus here contains. `learned` catches a great deal and refuses nearly three quarters of genuine
paraphrases, which is worse than the cross-encoder this project already priced at 45% and 69%
retention. A cheap classifier is not a cheaper transformer; it is a worse one, and being cheaper than
something that lands outside the useful region is not an argument.

The boundary M34 drew therefore stands, with two measurements under it rather than an assumption. The
search is not exhausted: what has been shown is that the two cheapest things anybody would try do not
land inside the region, not that nothing does.

```bash
./gradlew :kmemo-core:jvmTest --tests '*StructureReadingTest*'
```

## Eleven vetoes, or one calibrated decision

A guard returns Accept or Reject and the chain is an OR, so one guard that is sure vetoes and ten that
are mildly suspicious serve the answer. Combining weak signals is the standard answer to that, and the
chain has eleven going unused.

The scoring chain reads the same mechanisms the guards read and reports what each of them nearly
concluded, summed, against **one** threshold calibrated on the tuned split by the rule every default
here follows: the lowest value that rejects no tuned paraphrase. One parameter rather than eleven
weights, because eleven weights on 129 pairs is a good way to fit noise and the section above measures
what that produces.

| Split | Veto: caught, kept | Scoring: caught, kept |
| --- | --- | --- |
| held-out | 61, 37 | 19, 36 |
| validation | 69, 45 | 21, 51 |
| qqp | 1,634, 2,219 | 1,271, 2,480 |
| external | 647, 2,807 | 429, 3,258 |

**The veto chain wins on the axis this library is judged on**, and neither dominates. The sum is the
more conservative decision everywhere: it catches a fifth fewer near misses on the question split and
keeps nine points more paraphrases. A deployment that wants that trade already has it, by running fewer
guards.

Two other things settle it. A sum cannot say which guard fired, so `CacheLookup.Miss` would name its
strongest term instead of a rule and a reason, which is a real loss on a library that argues an
untunable cache is a useless one. And `MatchGuard` is a public interface with a conformance suite and
a third-party contract behind it, so the change is not free even where the numbers are close.
`GuardVerdict` keeps its two states, and `ScoringChainTest` asserts that so the decision has to be
argued with rather than walked past.

```bash
./gradlew :kmemo-core:jvmTest --tests '*ScoringChainTest*'
```

## What register does to the guards, and what it does not explain

Register is a property of a deployment, not of a benchmark. A support assistant sees questions, a command
palette sees imperatives, a search box sees noun phrases, and a retrieval-augmented pipeline compares
retrieved passages, which are prose. The guards were tuned on the first of those. Every corpus pair is
filed by register, by the published rules in
[`Registers.kt`](../kmemo-core/src/jvmTest/kotlin/dev/kmemo/fixtures/Registers.kt) rather than by hand,
and every guard is scored per register.

**Register does not explain the PAWS gap.** The three written splits are 72% to 90% questions and PAWS is
99% declarative prose, so the two are almost never compared like for like. Where they do overlap, PAWS
has 43 questions, and on those the chain catches **9%** against 65% on validation's questions. PAWS is
harder in both registers, and slightly harder in the one the guards were tuned for. Whatever the gap is,
it is difficulty; calling it register was a guess, and it has now been checked.

**One guard is responsible for most of the register spread.** On declarative prose `substitution` rejects
493 genuine paraphrases to catch 42 near misses, a precision of **8%**. On the written question corpora
the same guard runs at 98 to 100% and is the strongest in the chain. That is a mechanism that does not
hold on the register rather than a tuning problem: the guard rejects when two prompts have the same
content words in the same order and differ in exactly one position, which in a question means a swapped
term and in prose means a synonym.

`MatchGuards.prose()` is `standard()` without it. The trade, in both directions:

| Split | Near misses caught | Paraphrases kept |
| --- | --- | --- |
| tuned (questions) | 76 → 75 | 46 → 46 |
| held-out (questions) | 61 → 22 | 37 → 38 |
| validation (questions) | 69 → 27 | 45 → 47 |
| external, declarative only | 645 → 607 | 2,787 → 3,254 |

Twelve paraphrases kept for each catch lost on prose; two thirds of the protection given up for one or
two on questions. That asymmetry is why it is a preset and `standard()` is untouched.

```bash
./gradlew :kmemo-core:jvmTest --tests '*GuardRegisterTest*' --tests '*RegisterPresetTest*'
```

## What prompt length does to the guards

Prompt length explains part of the gap between the external row and the written ones. The written splits
run from 19 to 85 characters and PAWS runs from 32 to 214. Filing every paraphrase by the mean length of
its two prompts, this is the share `substitution` refuses:

| Characters | written splits | external |
| --- | --- | --- |
| under 48 | 0% (0 of 69) | 0% (0 of 27) |
| 48 to 95 | 4% (3 of 70) | 12% (128 of 1,071) |
| 96 and up | none | 15% (370 of 2,438) |

Seventy written pairs in the one band both populations fill are too few to call 4% and 12% different. What
the external column shows by itself is that the guard refuses more as prompts grow.

The mechanism is the guard's own arithmetic: one differing word out of five is a term somebody swapped,
one out of forty is a word somebody chose differently, and the guard counts differing positions without
asking what share of the prompt one position is. `MatchGuards.longPrompts()` bounds it at twelve content
words. On the external split that gives up 12 of 647 catches and keeps 125 more of 3,536 paraphrases,
about ten kept for each one lost, and it changes nothing on the three written splits.

**There is no cliff further up.** Wrapping both sides of every PAWS pair in an identical retrieval
envelope, which leaves the difference between them untouched and only buries it, holds `substitution` at
15% at 512, 1,024 and 2,048 characters. What does move is a different pair of guards, and no preset can
bound it away: `entity` goes from 6% to 10% and `direction` from 0% to 4%, because both treat the first
word of the text they are handed as a sentence opener and stop exempting it once a question has passages
in front of it. Fixing that needs a way to tell a guard where the question starts, which this API does
not have.

Two limits. The envelope splits are derived from PAWS rather than written, so they measure dilution and
are not a fifth independent score. And **nothing here measures a written prompt longer than 214
characters**: every long figure comes from wrapping short pairs, which is why the report prints its empty
bands instead of stopping at the last one with data in it.

```bash
python tools/external-corpus/fetch.py && ./gradlew :kmemo-core:jvmTest --tests '*GuardLengthTest*'
```

## What the verifier catches

About a third of near misses get past the guards on the blind splits: 25 of 86 on held-out, 33 of 102 on
validation. That residual is what an optional `Verifier` exists for.

| Corpus | Residual the guards serve | The verifier stops | False-hit rate | Paraphrases kept |
| --- | --- | --- | --- | --- |
| held-out | 50 lookups | 40 (80%) | 0.291 → **0.058** | 0.881 → **0.452** |
| validation | 66 lookups | 51 (77%) | 0.324 → **0.074** | 0.882 → **0.686** |

Measured against a named reference model rather than a hypothetical one, and it fails closed: a timeout
or an error rejects rather than serving something unconfirmed.

### And what it costs

A cache sold on saving model calls owes the reader the price of its safety net. The catch rate above says
how many wrong answers the verifier prevents; on its own it lets a reader construct a worst case and gives
them no way to rule it out.

| Split | Lookups | Invocations | Per lookup | Tokens per call | Tokens spent |
| --- | --- | --- | --- | --- | --- |
| tuned | 129 | 53 | 0.41 | 17.7 | 938 |
| held-out | 128 | 62 | 0.48 | 20.8 | 1,292 |
| validation | 153 | 78 | 0.51 | 16.6 | 1,296 |
| external | 8,000 | 6,624 | 0.83 | 37.3 | 247,059 |

On the residual the reference verifier was actually shown, across held-out and validation: 116
invocations, **91 false hits avoided**, 1,996 tokens, which is **22 tokens per avoided false hit**.

**Every invocation rate in that table is an upper bound, and the reason is the corpora rather than the
chain.** These splits are 56% to 67% near misses by construction, because a corpus of realistic traffic
would be almost all paraphrases and would measure nothing. The verifier runs on what the guards could not
settle, so a corpus built out of hard pairs sends it most of the lookups. Traffic whose near-miss share is
a few per cent sends it a few per cent.

Tokens are counted the way the guards tokenize, which is the count this repository can state exactly. A
provider's tokenizer differs by a constant nobody here can know, so convert with your own before comparing
22 tokens against what a wrong answer costs you. That comparison is the decision this figure exists to
hand back.

```bash
./gradlew :kmemo-core:jvmTest --tests '*VerifierCostTest*'
```

### And what the caller can now do about it

45% paraphrase retention is a cache doing half its job, and until `2.3.0` the only dial was off. Two
directions were measured and only one of them is a gain.

**Invoking it where the chain is uncertain rather than where it is silent does not work.** Gating on
how close the guards came to rejecting cuts invocations from 280 to 228 on the residual and cuts
catches from 91 to 69 with them. The reason is worth more than the attempt: the verifier's catches are
not concentrated in the uncertain slice. A quarter of them sit where the chain has no signal at all,
which is exactly the population a verifier exists for, because a lexical chain with a signal there
would have used it.

**Putting the refusals on a scale does work, and it is what ships.** A cross-encoder produces a
probability and then throws it away at a threshold somebody else chose. `ConfidenceVerifier` returns
it, with a threshold the caller sets, on the residual across both written splits:

| Serve at confidence | Near misses stopped | Paraphrases kept |
| --- | --- | --- |
| 0.05 | 69 of 116 | 76% |
| 0.10 | 80 of 116 | 73% |
| 0.30 | 87 of 116 | 66% |
| 0.50, the usual default | 91 of 116 | 66% |
| 0.90 | 95 of 116 | 57% |

**There is no free point on that curve, and that is the answer rather than a disappointment.** Every
wrong answer avoided past the default costs genuine hits. What a library can stop doing is choosing
for the caller, because how expensive a wrong answer is depends on a deployment and on nothing this
code can see. The similarity threshold has always been the caller's; the verifier's is now the same
kind of thing.

Fail-closed is unchanged and asserted. `verify` compares a confidence against a threshold and does not
catch, so a check that could not complete propagates and the lookup refuses.

```bash
./gradlew :kmemo-core:jvmTest --tests '*VerifierGateTest*'
```

## What admission costs

`AdmissionPolicy` stores an answer on the second sighting of a prompt rather than the first. Replayed
over 20,000 requests across 4,000 distinct prompts drawn Zipf(s=1.0) over rank, exact repeats only, one
entry per distinct prompt and no eviction:

| Policy | Hit rate | Store size | Writes held back |
| --- | --- | --- | --- |
| none (the default) | 85.2% | 2,965 | 0 |
| admit on the 2nd sighting | 76.1% | 1,907 | 2,883 |
| admit on the 3rd | 70.2% | 1,224 | 4,738 |

A third off the store for nine points of hit rate, or three fifths off for fifteen. On a flatter
distribution than this one it is worth less.

```bash
./gradlew :kmemo-core:jvmTest --tests '*AdmissionWorkloadTest*'
```

## What a cache removes from a retrieval pipeline, and what it gets wrong there

Every other number here comes from a benchmark this repository wrote for itself, against corpora chosen
to exercise the guards. None of them answers the question a reader arrives with: on a
retrieval-augmented pipeline, how much does this remove, and how much of what it serves is wrong because
the retrieved context differed while the question did not. That second failure is one this project's own
corpora are **structurally unable to produce**, because their pairs are two prompts and a verdict and a
RAG false hit needs two prompts that are the same and two documents that are not.

SQuAD v1.1 dev: 400 Wikipedia paragraphs, 2,410 questions asked about them, with the answer marked inside
the paragraph, so whether a generated answer was right is a lookup rather than a judgement and no model
has to be trusted or paid. Retrieval is nearest-paragraph, generation returns the labelled answer for
whatever it retrieved, and the cache sits in front of generation at a threshold of 0.90.

| Keyed on | Model calls, cold | Model calls, warm | Removed | Wrong answers served |
| --- | --- | --- | --- | --- |
| the question, no guards | 2,360 | 0 | 100% | 12 |
| the question, guarded | 2,374 | 0 | 100% | 6 |
| the question and the document as one text | 1,044 | 13 | 99% | 380 |
| the question, for the same document | 2,378 | 0 | 100% | 3 |

Three findings, and the third is the one that decides how a pipeline should call the cache.

**The saving on this workload is the whole generation step.** A second run of the same questions makes no
model calls at all, which is the shape an evaluation suite, a regression run or any replayed traffic has.

**The guards survive contact with retrieved context, and halve the wrong answers.** That was unknown, and
the worry was specific: a threshold tuned on bare questions could be wrong once retrieval decides what a
question is about.

**The document has to match, and must not be compared.** Handing the cache the whole prompt, document
included, serves 380 wrong answers. The document is most of that text, so any two questions about one
paragraph score as the same prompt, and a guard that reads a question has nothing left to read. Passing the
document as `context` instead asks for an answer given from that same document and compares only the
question. That leaves 3. One of them is a miss by the embedder, which reads "When was the most recent Super
Bowl hosted in the South Florida/Miami area?" and "What was the most recent Super Bowl hosted in the South
Florida/Miami area?" as one question. The other two are questions the corpus asks twice under two labels: one
is "2014" and "2014.", the other a shorter and a longer phrase for the same thing. Both answers served are
right, and the count is strict.

```bash
python tools/rag-corpus/fetch.py && ./gradlew :examples:test --tests '*RagPipelineTest*'
```

## What a cached evaluation suite saves

An evaluation suite replays identical prompts by construction, so the hit rate is high and the false-hit
risk is at its lowest. Measured against [Dokimos](https://github.com/dokimos-dev/dokimos) on a golden set
run twice through one cache: a model call per case on the first run and **none on the second**, with the
suite reaching the same verdict either way.

```bash
./gradlew :examples:test --tests '*Dokimos*'
```

## On-device embedding, and why it is not offered

`Embedder` names four places to get an implementation. Three are network providers and the fourth runs
only on the JVM, so on the native targets and on wasm embedding is always a round trip. The alternative
was measured rather than assumed: one forward pass at `all-MiniLM-L6-v2` shape, arithmetic only, in
ordinary Kotlin, on `macosArm64`.

| | |
| --- | --- |
| Work per call | 679 MFLOP over a 32-token sequence |
| Fastest of three runs | **2.5 seconds** |
| Throughput | 274 MFLOP/s |
| Encoder weights | 42 MB fp32, 10 MB int8 |
| Vocabulary table | 46 MB fp32 on top |

An embedding API answers in 50 to 200 ms, from a phone, which is slower hardware than the machine that
produced this. A pure-Kotlin on-device embedder is an order of magnitude slower than the call it exists
to avoid, and no amount of tuning closes a gap that size. A viable one wraps a platform inference
runtime, which means per-platform native binaries, a model format, a tokenizer and a licence conversation
about weights: a different project from a cache.

```bash
./gradlew :kmemo-core:macosArm64Test
```

## Turning a hit rate into money

The cache does the first part itself. Declare what a call costs in a scope and `CacheStats.savings`
reports what the hits in it did not cost, from the token counts on the entries that were served rather
than from an average applied to a hit count. Only hits ever add to the figure, never writes.

The rest needs an input no library has. At **Q** queries a day, a hit rate of **H**, and a model call
costing **C**:

```
saved per day      = Q × H × C
false hits per day = Q × H × (near-miss share of your traffic) × false-hit rate
```

At 100,000 queries a day, a 40% hit rate and $0.002 a call, the cache saves $80 a day. If 5% of those
40,000 candidates are near misses that cleared the threshold, `standard()` serves about 650 of the 2,000
at the validation rate, and `responseAware()` about 600.

The GPTCache row cannot be read off the false-hit rate alone, which is why the saving sits beside it.
Facing the same 2,000 near misses its evaluator serves about 220, a third of `standard()`. It also refuses
half the genuine paraphrases, so the $80 falls to about $41 a day: roughly $39 a day of extra model calls,
and a transformer inference on every candidate, to avoid around 440 wrong answers.

Whether that trade is acceptable depends on what a wrong answer costs in your domain, which is the one
input no benchmark can supply. Shadow mode puts *your* traffic on that axis before you serve a single
cached answer.
