<p align="center">
  <img src="docs/kmemo-hero.png" alt="Kmemo, a Kotlin Multiplatform semantic cache for LLM calls with guards against false cache hits" width="100%">
</p>

# Kmemo

**A Kotlin Multiplatform semantic cache for LLM calls that tells you how many answers it will get wrong before you turn it on.**

[![CI](https://github.com/NaCode-Studios/Kmemo/actions/workflows/ci.yml/badge.svg)](https://github.com/NaCode-Studios/Kmemo/actions/workflows/ci.yml)
[![Maven Central](https://img.shields.io/maven-central/v/io.github.nacode-studios/kmemo-core?label=Maven%20Central&labelColor=080C18&color=5B9CFF)](https://central.sonatype.com/artifact/io.github.nacode-studios/kmemo-core)
[![License](https://img.shields.io/badge/license-Apache%202.0-1E2A45?labelColor=080C18)](LICENSE)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.4-7F52FF?logo=kotlin&logoColor=white&labelColor=080C18)](https://kotlinlang.org)
[![API docs](https://img.shields.io/badge/API%20docs-Dokka-1E2A45?labelColor=080C18)](https://nacode-studios.github.io/Kmemo/)
[![Website](https://img.shields.io/badge/website-nacodestudios.it-1E2A45?labelColor=080C18)](https://nacodestudios.it/en/project/kmemo)

A semantic cache answers a prompt with the answer it stored for a similar one, so the model is paid once for
two questions that mean the same thing. What goes wrong is in the word "similar":

| Two prompts | One answer? | bge-small | MiniLM | langcache |
| --- | --- | --- | --- | --- |
| "Monthly payment on a 300000 mortgage at 6 percent over 30 years?" and "... over 15 years?" | no | 0.967 | 0.963 | 0.948 |
| "What causes jet lag?" and "Why do people get jet lag?" | yes | 0.927 | 0.887 | 0.928 |

On all three embedding models the pair that needs two answers scores higher than the pair that needs one.
Any threshold that reuses the jet lag answer also tells somebody that a 15-year mortgage costs 1,799 dollars
a month, when it costs 2,532. There is no error, and nothing in the logs.

Kmemo reads the prompts as well as comparing their vectors. A chain of guards refuses a candidate when an
amount, a name, a unit, a date or a negation differs. Whether those guards are worth having depends on your
traffic, so a calibrator chooses them, and the threshold, on pairs from your own log, and reports what share
of the reused answers was wrong on pairs it had not seen.

```kotlin
import dev.kmemo.CacheLookup
import dev.kmemo.embedder.local.LocalEmbedder
import dev.kmemo.semanticCache

suspend fun main() {
    val cache = semanticCache(LocalEmbedder()) { threshold = LocalEmbedder.THRESHOLD }

    cache.put("What causes jet lag?", "Your body clock is still on the time you left.")
    cache.put("Monthly payment on a 300000 mortgage at 6 percent over 30 years?", "1,799 dollars")

    val prompts = listOf(
        "Why do people get jet lag?",
        "Monthly payment on a 300000 mortgage at 6 percent over 15 years?",
    )
    for (prompt in prompts) {
        when (val found = cache.lookup(prompt)) {
            is CacheLookup.Hit -> println("from the cache: ${found.response}")
            is CacheLookup.Miss -> println("ask the model: ${found.detail}")
        }
    }
}
```

```
from the cache: Your body clock is still on the time you left.
ask the model: numeric: numbers differ: [15, 300000, 6] vs [30, 300000, 6]
```

That runs as it is, with one dependency and no API key: `LocalEmbedder` carries a small English model in its
jar. For another model, pass your provider's embedding call in its place.

Kmemo does not call a model and depends on no provider SDK. It sits in front of the call you already make.

> **Status — `2.4`, stable.** The public API follows SemVer, and [STABILITY.md](STABILITY.md) says what that
> covers. [docs/MIGRATION.md](docs/MIGRATION.md) lists every hop between versions, and the plan is on the
> [board](https://github.com/orgs/NaCode-Studios/projects/5).

## Why Kmemo

- **You see the error before your users do.** `PolicyCalibrator` takes labelled pairs and the share of wrong
  answers you accept, and gives you a policy with an upper bound on its error. On two public streams of
  prompts that bound held on the traffic that followed in 40 draws out of 40.
- **It catches what a threshold cannot.** The guards need no model and no network. Put in front of
  GPTCache's cross-encoder or of Spring AI's cache, they remove between half and three quarters of the wrong
  answers those serve on this project's pairs, and at most two of the right ones.
- **It says when it is not worth having.** On those two streams the full set of guards does no better than a
  slightly higher threshold, and on adversarial paraphrases it catches one near miss in seven. Both results
  are [published with the rest](docs/MEASUREMENTS.md), and they are why the calibrator may switch guards off.
- **The core runs where Kotlin does.** `kmemo-core` needs only `kotlinx-coroutines-core`, on the JVM,
  Android, iOS, macOS, Linux, Windows, JS and WasmJS, and there is a store that writes to a file on all of
  them.

## Try it on your own log

One command replays past prompts and shows what a cache would have answered. Nothing is served, nothing
leaves your machine, and it needs Java 17 and no key.

```bash
curl -LO https://github.com/NaCode-Studios/Kmemo/releases/latest/download/kmemo-replay.jar
java -jar kmemo-replay.jar prompts.txt --cost 0.002
```

A log shows how often the cache would have answered and cannot show whether it was right. For that, let the
command write out pairs to label, mark each as the same answer or not, and hand the file back:

```bash
java -jar kmemo-replay.jar prompts.txt --label-to pairs.jsonl
java -jar kmemo-replay.jar prompts.txt --labelled pairs.jsonl --max-wrong 0.02
```

It prints the threshold and the guards to use, and the error to expect from them.

## Installation

```kotlin
dependencies {
    implementation("io.github.nacode-studios:kmemo-core:2.4.1")
    implementation("io.github.nacode-studios:kmemo-embedder-local:2.4.1")  // the local model, JVM only
}
```

Artifacts are on Maven Central. Every module past `kmemo-core` is optional, and `kmemo-bom` pins one version
for all of them. In Python, [the guards are a package](python) that goes in front of the cache you have.

The library jars and the JS and Wasm klibs carry a signed [SLSA build provenance](https://slsa.dev/)
attestation since `2.0.0`, and every published file does from `2.4.1`:

```bash
gh attestation verify <file> --repo NaCode-Studios/Kmemo
```

## Usage

This is the shape of the library. The [API documentation](https://nacode-studios.github.io/Kmemo/) covers
every option and what each one trades.

### Caching a call

```kotlin
val cache = semanticCache(Embedder { text -> openAi.embed(text) }) {
    store = InMemoryStore(maxEntries = 10_000, ttl = 1.hours)
    threshold = 0.95
}
```

`getOrPut` embeds the prompt once for the lookup and the write. Callers asking the same thing at the same
time share one model call.

```kotlin
val answer = cache.getOrPut(prompt) { llm.complete(it) }
```

### Choosing the threshold and the guards

A threshold belongs to an embedding model and guards belong to a kind of traffic, so neither has a value
that is right for everybody. Label two or three hundred pairs, each a prompt beside its nearest earlier one,
and let the calibrator choose:

```kotlin
val report = PolicyCalibrator(embedder).calibrate(labelledPairs, maxWrongShare = 0.02)
println(report.summary())

val cache = semanticCache(embedder) {
    use(report.policy ?: error("no setting stays under 2% wrong on these pairs"))
}
```

Until then, every guard runs. Other sets exist for traffic they do not fit:

```kotlin
semanticCache(embedder) { guards = MatchGuards.standard("it") }     // Italian, Spanish, German, French
semanticCache(embedder) { guards = MatchGuards.publicQuestions() }  // questions typed in a hurry
semanticCache(embedder) { guards = MatchGuards.longPrompts() }      // prompts that carry a document
semanticCache(embedder) { guards = MatchGuards.none() }             // the threshold alone
```

Shadow mode measures on live traffic instead of a log: the cache runs the whole lookup, serves nothing, and
reports what it would have decided at each threshold you name.

### Reading a miss

A miss under the threshold and a miss refused by a guard call for opposite fixes, so every miss says which
it was. `cache.explain(prompt)` shows each candidate with each guard's verdict.

```kotlin
val advice = when (val result = cache.lookup(prompt)) {
    is CacheLookup.Hit -> "served from \"${result.matchedPrompt}\""
    is CacheLookup.Miss -> when (result.reason) {
        MissReason.BELOW_THRESHOLD -> "nothing close enough: ${result.bestSimilarity}"
        MissReason.REJECTED_BY_GUARD -> "close, and refused: ${result.detail}"
        else -> "nothing to compare with: ${result.reason}"
    }
}
```

### Context, scopes and tenants

The question is compared by meaning. Whatever else the answer depends on goes in `context` and has to be
identical: the model, the system prompt, the earlier turns, a retrieved document.

```kotlin
cache.getOrPut(question, context = listOf(model, systemPrompt) + earlierTurns) { llm.complete(it) }
```

Keep all of that out of the prompt. It is most of the text, so two unrelated questions with the same
document in front of them look like one question, and on
[a retrieval pipeline](docs/MEASUREMENTS.md#what-a-cache-removes-from-a-retrieval-pipeline-and-what-it-gets-wrong-there)
that served 380 wrong answers against 3. The Spring AI advisor and the LangChain4j wrapper fill in the
context for you.

A `scope` says who shares answers, a language or a product for example. Thresholds, prices and `clear` go by
scope.

A customer is not a scope. `forTenant` returns a view with its own key space, and with `requireTenant` on, a
call that did not come through a view is refused, so a forgotten argument cannot leak an answer.

```kotlin
val cache = semanticCache(embedder) { requireTenant = true }

cache.forTenant(request.customerId).getOrPut(request.prompt) { llm.complete(it) }
```

### Typed and streaming responses

A `ResponseCodec` stores a structured object. A streamed answer is replayed as a `Flow`, and only a stream
that finished is stored.

```kotlin
val weather: Weather = cache.getOrPut(prompt, weatherCodec) { llm.extractWeather(it) }

cache.getOrPutStreaming(prompt) { llm.stream(it) }.collect { print(it) }
```

### Metrics, and what it saved

Declare what a call costs and the cache reports the money, from the tokens of the entries it served. It
ships no table of prices, because they change more often than a library does.

```kotlin
val cache = semanticCache(embedder) {
    listeners = listOf(KmemoMetrics().also { it.bindTo(registry) }, Slf4jCacheListener())
    prices["gpt-4o"] = TokenPrices(currency = "USD", perOutputToken = 10.00 / 1_000_000)
}

cache.stats().savings["gpt-4o"]   // amount, currency, hits, tokens
```

`getOrCompute` is the `getOrPut` that hears about the call once it is over: what it cost, and whether the
answer is worth keeping. One cut off at the token limit is not.

```kotlin
cache.getOrCompute(prompt, scope = "gpt-4o") {
    val reply = llm.chat(it)
    ComputedAnswer(
        response = reply.text,
        metadata = mapOf("outputTokens" to reply.outputTokens.toString()),
        cacheable = reply.finishReason == "stop",
    )
}
```

### Before production

[docs/THREAT-MODEL.md](docs/THREAT-MODEL.md) lists what a cache still discloses with every mitigation on.
The embedding cannot be encrypted, and that section is the one to read first.

## Architecture

```
prompt ─► embed ─► nearest 5 in scope ─► similarity ≥ threshold?
                                              │ no ─► MISS (below_threshold)
                                              ▼ yes
                                         guards ─► reject? ─► try next candidate ─► MISS (rejected_by_guard)
                                              ▼ pass
                                         verifier (optional) ─► reject? ─► MISS (rejected_by_verifier)
                                              ▼ pass
                                             HIT
```

| Module | Contents |
| --- | --- |
| `kmemo-core` | `SemanticCache`, the guards, the calibrator, log replay, `InMemoryStore`, and the seams for an embedder, a store and a verifier. Multiplatform. |
| `kmemo-embedder-local` | An embedding model that runs in the process. |
| `kmemo-store-file` | A persistent store on an append-only journal, for every target `kmemo-core` has. The one for a phone or a desktop. |
| `kmemo-store-qdrant` / `kmemo-store-redis` / `kmemo-store-postgres` | A store shared between processes. Take the one you already run. |
| `kmemo-store-hnsw` | An approximate in-memory index, for when the exact scan has become the cost. |
| `kmemo-micrometer` / `kmemo-slf4j` / `kmemo-otel` | Metrics, logs, and a span per lookup with a child per stage. |
| `kmemo-spring-boot-starter` / `kmemo-spring-ai` / `kmemo-langchain4j` / `kmemo-ktor` | Integrations. |
| `kmemo-guard-tck` / `kmemo-store-tck` | Conformance suites for a guard or a store of your own. |
| `kmemo-bom` | One version for all of them. |
| [`kmemo-replay.jar`](#try-it-on-your-own-log) | The command that replays a log. Attached to each release. |
| [`kmemo` for Python](python) | The guards, a scorer for any cache, and an adapter for GPTCache. |

## Correctness, measured

The guards alone, with no threshold and no verifier, on five sets of labelled pairs. Each rate carries the
95% interval its sample supports.

| Split | Near misses rejected | Paraphrases kept |
| --- | --- | --- |
| tuned | in-sample, not evidence | in-sample, not evidence |
| held-out | 71% ±9 (61/86) | 88% ±10 (37/42) |
| validation | 68% ±9 (69/102) | 88% ±9 (45/51) |
| qqp | 65% ±2 (1634/2500) | 79% ±1 (2219/2796) |
| external | 14% ±1 (647/4464) | 79% ±1 (2807/3536) |

Only the last two rows are evidence. `qqp` is Quora Question Pairs and `external` is
[PAWS](https://github.com/google-research-datasets/paws): other people wrote and labelled them, and nobody
here reads which of their pairs fail. The other three were in view while the guards were built.
[docs/CORPUS.md](docs/CORPUS.md) has the rules.

So on questions from the public the guards stop two near misses in three and also refuse one good answer in
five. On PAWS, built to defeat anything that compares words, they stop one in seven. A guard that does better
there was built and measured, costs a ninth of the good answers, and is in no preset.

An optional `Verifier`, a second model that is asked about candidates that passed, stops most of what is
left at 22 tokens per avoided false hit on the measured pairs.

[**docs/MEASUREMENTS.md**](docs/MEASUREMENTS.md) has the rest: thresholds on three models, streams replayed
prompt by prompt, GPTCache and Spring AI with and without the guards, German, Spanish and French, a retrieval
pipeline, latency, and the command behind each figure. A test writes each published number, and the build
fails when a document says something else.

The corpora, the metric and the guard rules are [a specification](spec) with two implementations, one in
Kotlin and one in Python, and the build compares every verdict of the two.

## Roadmap

**Shipped (`2.4.0`).** A calibrator that chooses the threshold and the guards together, a local embedding
model, a command that replays your log, measurements per lookup on public streams, the guards in Python, and
word lists measured in German, Spanish and French. `2.4.1` signs every published file and puts the Python
package on PyPI. [CHANGELOG.md](CHANGELOG.md) has every version.

**Next.** The plan is on the [Kmemo board](https://github.com/orgs/NaCode-Studios/projects/5), one item per
milestone with its exit criterion, and each tier is a
[milestone](https://github.com/NaCode-Studios/Kmemo/milestones) in this repository.

## Building and testing

```bash
./gradlew build         # compile, test, lint, and check the public API and the published figures
./gradlew apiDump       # after an intentional change to the public API
./gradlew ktlintFormat  # before committing
./gradlew :examples:run # the demo
```

Tests need no service. The ones that start a real Redis, Postgres or Qdrant use
[Testcontainers](https://testcontainers.com) and are skipped without Docker.

## Contributing

Contributions are welcome; see [CONTRIBUTING.md](CONTRIBUTING.md). Please run `./gradlew build` before
opening a pull request, and if you change the public API, run `./gradlew apiDump` and commit the
updated `*.api` files.

## License

Licensed under the [Apache License 2.0](LICENSE). Brand assets (wordmark, symbol, and the colour and
type tokens) are in [`docs/brand`](docs/brand).

## Sponsor

If Kmemo is useful to you, consider [sponsoring NaCode Studios](https://github.com/sponsors/NaCode-Studios).
