# Stability and versioning

This document is kmemo's written promise about what may change and when. It complements the
[board](https://github.com/orgs/NaCode-Studios/projects/5) (where the project is going) and the
[CHANGELOG](CHANGELOG.md) (what has shipped).

## Versioning policy

kmemo follows [Semantic Versioning](https://semver.org/). As of **`1.0`**, the stability guarantee below
is in effect, and `2.0` renews it for the `2.x` line. What `2.0` broke and how to move across it is in
[MIGRATION.md](docs/MIGRATION.md).

- **Source compatibility within a major line.** No change that stops existing calling code from
  compiling, without a major version bump. Deprecations come first, with a migration path, and last at
  least one minor version before removal.
- **Binary compatibility is a minor-version boundary, not a patch one.** A minor release may add a
  parameter with a default value, or a property to a result type. That changes a constructor, `copy` or
  `componentN` signature, so code compiled against the previous version must be **recompiled**, though no
  source has to change. Patch releases never do this. Wherever it happens it is named under `### Changed`
  in the [CHANGELOG](CHANGELOG.md), listing the affected types, so a recompile is never a surprise.
  Refusing this outright would mean a major bump for every new counter on `CacheStats`, which prices
  ordinary additive work at the cost of an ecosystem migration.
- **Every public-API change is tracked, never silent.** The binary-compatibility-validator holds each
  module to its `*.api` file; a breaking change fails CI unless the `.api` file is updated in the same
  change, and it is then called out in the CHANGELOG. Since `2.0`, `kmemo-core` is also held to a
  `*.klib.api` dump covering its nine non-JVM targets, so a change that is invisible on the JVM cannot
  break an iOS or a browser consumer unnoticed.
- **What a guard decides is behaviour, not API.** A minor release may change which pairs a default guard
  refuses. The change is named in the [CHANGELOG](CHANGELOG.md) with its effect on every split, and no
  published floor is lowered to make room for it. Pin `guards` to a list you built if you need it fixed.
- **`kmemo-replay.jar` and the Python package** carry the version of the library. The command's options and
  the package's public names follow the same policy. The text the command prints does not.
- **Minor releases** add capability compatibly; **patch releases** are bug fixes.
- Adapters and integrations (the stores other than `kmemo-store-tck`, `kmemo-embedder-local`,
  `kmemo-spring-*`, `kmemo-langchain4j`, `kmemo-ktor`, `kmemo-micrometer`, `kmemo-slf4j`, `kmemo-otel`) may
  move faster than the core to keep pace with the frameworks they wrap, but stay within semver.

## Releases

Releases are **tag-driven**: pushing a `vX.Y.Z` tag publishes that immutable version to Maven Central,
the only registry for the Kotlin library, and from `2.4.1` the Python package to PyPI. There is **no SNAPSHOT stream**: the tagged artifacts are
the supported ones, the same convention used across NaCode Studios' libraries.

Since `2.0` the release workflow runs on macOS, because the iOS and macOS artifacts cannot be compiled
anywhere else and a Linux runner would publish a release quietly missing them.

Every file of a release carries a signed SLSA build provenance attestation from `2.4.1`, and the release run
checks it by downloading each one from where it is served. From `2.0.0` to `2.4.0` only the library jars, the
sources of the JVM modules and the JS and Wasm klibs have one. The native klibs, the Javadoc jars and the
sources of the multiplatform modules do not, and an attestation cannot be added to a release afterwards.

## What `1.0` commits to

`1.0` is a **stability** milestone, not a feature one:

1. **The core API is settled.** `SemanticCache`, the `Embedder` / `CacheStore` / `Verifier` seams, the
   guard interfaces, and the event/observability types are stable and held to the `*.api` contract.
2. **The correctness story is measured, not asserted.** Near-miss rejection and paraphrase retention are
   reported on *blind* corpora that no guard was tuned against, gated in CI against regression
   ([CORPUS.md](docs/CORPUS.md)), and reported as **guard-only**: the `Verifier` is not in the measured loop,
   and the residual it exists to cover is named rather than claimed as covered.
3. **The defaults are the considered ones** (below), each justified by the corpus.

Those three commitments carry into `2.x` unchanged. `2.0` is not a reset of them: it broke compatibility
to move the core off the JVM and to let the guard chain read a cached answer, and everything above is
still what the project is held to. Persistent stores stay green against the shared conformance suite and
Testcontainers, and production feedback refines them without breaking the API.

## Java interoperability

kmemo is **coroutine-first**: every operation is a `suspend` function, because a cache that fronts
network calls belongs in the same structured-concurrency and cancellation model as the calls it
replaces. That is a deliberate design choice, not an oversight.

**From Java**, the same API is reachable through the standard Kotlin↔Java coroutine bridges:

- `kotlinx.coroutines.future.FutureKt`, to call a `suspend` function as a `CompletableFuture`.
- `runBlocking` for a synchronous call at a boundary that has no async context.

A dedicated `kmemo-jdk` facade (a `CompletableFuture`-returning mirror of the API) is **deferred, not
rejected**: it will ship if there is real demand from Java-only callers. Until then, the bridges above
are the supported path, and the position is documented rather than left implicit.

## The defaults, and why

kmemo's defaults err toward **missing rather than serving a wrong answer**, the asymmetry the whole
library turns on: a wrong rejection costs one API call, a wrong acceptance costs a wrong answer. Each
is a starting point to calibrate against your own model and traffic, not a universal constant.

| Default | Value | Why |
| --- | --- | --- |
| `threshold` | `0.95` | Deliberately tight. The same prompt pair scores 0.86 with one embedding model and 0.94 with another, so no library default is right for everyone; this one errs toward a miss. `PolicyCalibrator` picks one for your model and traffic. |
| `candidates` | `5` | Enough to recover when a guard vetoes the closest entry and the second-nearest is a correct answer, without scanning the whole scope. |
| `guards` | `MatchGuards.standard()` | Every guard, cheapest first. They suit prompts that differ by an amount, a name or a date. They refuse about one genuine paraphrase in five on questions from the public, so calibrate before you rely on them there. |
| `coalesceConcurrentMisses` | `true` | A cold cache under load is where duplicate model calls are most expensive and most likely; the first caller computes, the rest wait. |
| `embedFailurePolicy` | `PROPAGATE` | A failing embedder should be visible in your metrics and retries, not silently turn the cache into a pass-through. |
