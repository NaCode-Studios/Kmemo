# Migration guide

One section per hop, newest first. Nothing here is a break you can hit by upgrading alone: every item
says who it affects, and most readers affected by none of them change a version number and stop.

# Migrating from 2.4 to 2.5

Change the version and stop, unless you use the Spring AI advisor, the LangChain4j wrapper, a `context`,
`RedisStore`, `forTenant` or a store of your own. The first four start cold once: entries are filed differently,
and the old ones are not read again.

## `context` is compared exactly

`lookup`, `get`, `explain` and `getOrPut` used to embed the context together with the prompt. The longer it
was, the more any two questions under it looked alike, until one was served the other's answer. The prompt is
now compared by meaning and the context has to be identical.

If yours holds something that changes on every call, such as the time, nothing under it will be served any
more. Leave that part out.

`clear`, `size` and `invalidateByTag` on a scope cover every context in it. They find them by tag, so they
need a store that indexes tags, and every store in this project does.

## `KmemoAdvisor` and `CachingChatModel` compare the question alone

The model, its options, the system prompt, the earlier messages, the tools, the output format and the images
now have to be identical, and both adapters collect them for you. If you put the model or the system prompt in
`scope` to keep answers apart, you can take it out. It does no harm where it is.

Expect fewer answers to be kept. One cut off at the token limit, stopped by a filter or asking for a tool
is returned and not cached. A request that ends with a tool result goes straight to the model.

To leave something out of the comparison, pass a `RequestContext` and start from `contextOf(request)`.

Entries written by an earlier version stay in the scope until they expire. `clear` removes them sooner.

## `RedisStore` finds entries by a digest of the scope and the tags

The index you have is kept, and gains two fields on the first call. Entries already in Redis are not read again
and still count in `size()`. If your store has no TTL, call `clear()` once with no scope to remove them.

Do not run 2.4 and 2.5 on one index. They do not find each other's entries, so a tag invalidated by one is still
served by the other.

## `forTenant` uses the thresholds and prices you set

A threshold or a price set for `support` now holds for the `support` scope of every tenant. Until 2.4 it was
ignored and the global threshold was in force, so check the hit rate of those scopes after the upgrade.

`invalidateByTag(tag)` on a tenant reaches all of its scopes. Entries written before 2.5 are found only in the
default scope, or in the scope you name.

## If you wrote a `CacheStore`

Implement `sizeByTag`, which counts the entries carrying a tag. The default throws, and `size(scope)` passes that
on. The store conformance suite tests it.

The suite also checks that a scope and a tag are compared whole and exactly, with case, commas, spaces and a NUL
included. `forTenant` puts a NUL between the tenant and the scope, so a store that cannot hold one cannot be used
with it.

A store that does not implement `invalidateByTag` either keeps working as it did, but it cannot be used with a
`context`, the Spring AI advisor or the LangChain4j wrapper. They throw an `UnsupportedOperationException` before
the model is called, because `clear(scope)` could not find what they had stored.

# Migrating from 2.3 to 2.4

Change the version, recompile, and stop, unless one of the headings below is about something you use.

## Recompile

`GuardVocabulary` gained parameters with defaults and `SemanticCache.explain` gained one, so code compiled
against `2.3` has to be recompiled. No source has to change.

## The default guards refuse a little less

`SubstitutionGuard` accepts a pair whose only difference is two generic words that mean the same thing in a
question, such as `best` and `greatest`. Expect a few more hits. No corpus in this repository lost a catch
to it. If one of those words separates two answers in your domain, take it out of the vocabulary:

```kotlin
val vocabulary = GuardVocabulary.ENGLISH.copy(interchangeable = emptySet())
val cache = semanticCache(embedder) { guards = MatchGuards.standard(vocabulary) }
```

## Guards for Italian, Spanish, German and French changed

`MatchGuards.standard("it")` and the others now read every list in their own language, where some lists were
English before. German is the one that changes: on PAWS-X it keeps 756 of 895 paraphrases where it kept 330,
and it stops 89 of 1,073 near misses where it stopped 694. Spanish and French decide as they did there. If you
build a `GuardVocabulary` for another language, the new lists default to the English ones, and a language
that capitalizes its nouns should set `capitalizesNouns = true`.

## If you use `FileStore`

A journal that was cut short by a crash is repaired the first time it is opened. Entries written after such
a crash by an earlier version cannot be recovered, and are paid for again as misses.

A path that names a file `FileStore` did not write now fails with an `IllegalStateException` on first use.

## If you read `CacheLookup.Miss.detail`

Its wording changed for a miss under the threshold. It is meant for a log. `reason` and `bestSimilarity`
carry the same facts for code.

## Choosing the threshold

`ThresholdCalibrator` still works and still picks a threshold for guards you have already chosen.
`PolicyCalibrator` picks both, and measures the result on pairs it did not use to choose.

# Migrating from 2.2 to 2.3

`2.3` adds and it does not break. Every published corpus figure still describes the chain you are
running, because `MatchGuards.standard()` is byte-for-byte what it was.

## Nothing to recompile

The public API grew and no signature moved. `SubstitutionGuard` gained a head-floor factory without
changing either of its constructors, `Verifier` is untouched, and `GuardVerdict` still has exactly the
two states it had.

## The published numbers changed shape, and one of them changed meaning

The corpus table has five rows rather than four, every rate carries the 95% interval its sample
supports, and each split carries a standing. **`held-out` and `validation` are retired**: their
failures have been read, which cannot be undone, so they stay as regression gates and stop being
quoted as blind evidence. The blind evidence is the two fetched splits.

If you quoted "68% on the blind validation split", the closest replacement is **65% on the external
question split**, measured on 2,500 near misses instead of 102 and written by people who had never
heard of this library. The paraphrase figure moves the other way and is the uncomfortable one: 79%
there against the 88% the small splits reported.

## What is new and off by default

`MatchGuards.shortQuestions()`, `SubstitutionGuard.withHeadFloor`, `ConfidenceVerifier` and the
`kmemo-otel` module. A cache that configures none of them behaves exactly as it did.

`ConfidenceVerifier` is the one worth a look if you run a `Verifier`: it returns the confidence your
model already computes and lets you set where the line falls, which is the dial that was missing when
the only alternative to 45% paraphrase retention was turning the verifier off.

## The data and the rules are published separately now

`spec/` and the `kmemo-corpus-<version>.zip` attached to the release carry the corpus schema, the
false-hit metric and each guard's rule with conformance vectors. Nothing in the library depends on
them; they exist so that a figure can be reproduced without this repository.

# Migrating from 2.1 to 2.2

`2.2` is additive apart from one behaviour change, and everything new is off by default. Most readers
change a version number, recompile, and stop.

## Recompile

Four types gained a constructor parameter or a field with a default, so code compiled against `2.1`
must be recompiled even though no source changes: `SemanticCache`, `CacheStats`, `CacheEvent.Hit` and
`SubstitutionGuard`. `STABILITY.md` allows this at a minor and this is the notice it requires.

## `getOrPutStreaming` coalesces concurrent misses

The one behaviour change, and the one to read even if nothing else here applies. Concurrent
`getOrPutStreaming` calls for the same new prompt in the same scope used to open one provider stream
each. They now share one: the first collector opens it, the rest attach, are replayed whatever has
arrived, and follow it live.

Three things follow, and none of them is configurable because none of them should be. A provider that
fails partway fails **every** attached collector and writes nothing. The provider is stopped when the
last collector leaves rather than the first, so a caller closing a connection no longer takes the answer
away from everyone else, while a lone caller who cancels still stops the stream and still caches nothing.
And an attached caller sees the provider's own chunk boundaries whatever `StreamReplay` it asked for,
because there is one live stream and `StreamReplay` describes how a *stored* answer is cut up.

If you were relying on fifty independent provider calls for one prompt, `coalesceConcurrentMisses = false`
restores that, and it is worth being sure you were relying on it rather than merely receiving it.

## Everything else is opt-in and off

`forTenant` and `requireTenant`, `TokenPrices`, `AdmissionPolicy`, `EntryCipher` with `EncryptedStore`,
`MatchGuards.longPrompts()`, `MatchGuards.prose()`, `WordOrderGuard`, `kmemo-store-file` and
`kmemo-store-qdrant`. A cache that configures none of them behaves exactly as it did, and
`MatchGuards.standard()` is unchanged, so every corpus figure published against it still describes the
chain you are running.

`InMemoryStore.entries()` is new and public. It exists so a store that keeps this one as its index can
write the live set out, which is how `kmemo-store-file` compacts its journal.

# Migrating from 2.0 to 2.1

`2.1` gives the embedding model a name and makes a cache entry record which model wrote it. If you
declare nothing, nothing changes. If you declare one, read the second half of this section before you
deploy it, because it decides what happens to the entries already in your store.

## Recompile

`2.1` is source compatible with `2.0` and not binary compatible with it. `CacheEntry` and `CacheStats`
each gained a parameter with a default, which moves a constructor signature even where no source moves.
[STABILITY.md](../STABILITY.md) names that as a minor-version boundary. Rebuild; edit nothing.

## Declaring an identity is opt-in, and undeclared is an identity

`Embedder` gained an `identity`, and its default is `Embedder.UNDECLARED`. A cache whose embedder
declares nothing writes `undeclared` entries and reads `undeclared` entries, which is where every `2.0`
deployment already is, so its behaviour is unchanged to the lookup.

Declare one when the model is worth naming:

```kotlin
val embedder = object : Embedder {
    override val identity = "openai:text-embedding-3-small:1536"
    override suspend fun embed(text: String) = openAi.embed(text)
}
```

From then on a lookup refuses any entry written under a different identity, reporting
`MissReason.EMBEDDER_MISMATCH` and emitting `CacheEvent.EmbedderMismatch`, rather than scoring a vector
from one model against a vector from another. Two models do not share a space, so that score was never a
similarity. The dimension check already in the code only catches the version of this mistake where the
sizes differ, which is the version nobody makes.

## The two ways out of a store written under a different identity

This is the part to plan. The moment a cache declares an identity, everything already in its store
carries a different one, `undeclared` at the very least, and is refused. That is correct, because
nothing recorded what produced those vectors, but it means a cold cache unless you pick one of these.

**Re-embed.** Read the entries out, embed each prompt with the new model, write them back. The cache
warms fully and the old entries drop out as they expire or are evicted. It costs one embedding call per
entry, once, and it is the right answer when the answers are still good and only the vectors are stale.
`warm(...)` takes the pairs directly:

```kotlin
cache.warm(existing.map { WarmEntry(prompt = it.prompt, response = it.response, scope = it.scope) })
```

**A separate scope.** Put the embedding model in the scope string, `"support|embed=3-small"`, and a new model
is a new partition that fills on its own while the old one ages out untouched. Nothing is re-embedded
and nothing is refused, because the two never meet. This is the cheaper answer and the one to reach for
when the responses would have to be recomputed anyway.

Both work. The one thing that does not work is lowering the threshold: the score across two embedders is
not a weak signal about the prompts, it is not a signal about the prompts, so accepting more of it
accepts noise.

## `MissReason` has a fifth value, and `CacheEvent` an eighth member

`MissReason.EMBEDDER_MISMATCH` and `CacheEvent.EmbedderMismatch`. An exhaustive `when` over either, with
no `else` branch, stops compiling until it handles the new case.

**Affects you if** you match on `CacheLookup.Miss.reason` or on `CacheEvent`. The `kmemo-micrometer` and
`kmemo-slf4j` adapters already do; upgrade them together.

## Stores persist the identity, and old rows read as undeclared

`PostgresStore` adds an `embedder` column and `RedisStore` an `embedder` hash field, both on next start
and both idempotent. Rows and hashes written before `2.1` have neither, and are read as `undeclared`.
That is the honest record, since nothing captured what embedded them. A custom `CacheStore` must round-trip
`CacheEntry.embedder` to stay conformant; the shared TCK covers it.

# Migrating from 1.x to 2.0

`2.0` moves `kmemo-core` off the JVM. Everything else in this section follows from that.

Most callers change nothing but a version number and a coordinate. The five items below are the whole
list of breaks, and each one says who it affects.

## 1. Recompile

`2.0` is not binary compatible with `1.x`. Several constructors gained parameters with defaults, and
`GuardVocabulary` gained a field, so signatures moved even where the source did not. Code compiled
against `1.x` will not link against `2.0`.

Nothing to edit. Rebuild.

## 2. Maven users depend on `kmemo-core-jvm`

Gradle reads the module metadata and picks the right variant on its own, so a Gradle build changes only
the version:

```kotlin
implementation("io.github.nacode-studios:kmemo-core:2.0.0")
```

Maven does not read that metadata. A Maven build must name the JVM artifact:

```xml
<dependency>
  <groupId>io.github.nacode-studios</groupId>
  <artifactId>kmemo-core-jvm</artifactId>
  <version>2.0.0</version>
</dependency>
```

The adapters (`kmemo-store-redis`, `kmemo-spring-boot-starter`, and the rest) are JVM-only and keep
their coordinates exactly as they were.

## 3. `CacheEntry.createdAt` is a `kotlin.time.Instant`

`java.time` does not exist outside the JVM, so the core uses the standard library's own instant and
clock. `kotlin.time.Instant` and `kotlin.time.Clock` are stable as of Kotlin 2.4, which is why this
costs no new dependency.

**Affects you if** you implement `CacheStore` yourself, construct `CacheEntry` directly, or pass a
custom `clock` to `SemanticCache`, `InMemoryStore` or `CachingVerifier`.

On the JVM the two types convert in one call each, and that is all a store adapter needs at the edge
where it talks to a driver:

```kotlin
import kotlin.time.toJavaInstant
import kotlin.time.toKotlinInstant

statement.setObject(1, entry.createdAt.toJavaInstant())
val createdAt = resultSet.getTimestamp("created_at").toInstant().toKotlinInstant()
```

A custom clock changes shape slightly, because `kotlin.time.Clock` is an interface with one method:

```kotlin
// 1.x
class FixedClock(private val now: java.time.Instant) : java.time.Clock() {
    override fun instant() = now
    override fun getZone() = ZoneOffset.UTC
    override fun withZone(zone: ZoneId) = this
}

// 2.0
class FixedClock(private val now: kotlin.time.Instant) : kotlin.time.Clock {
    override fun now() = now
}
```

## 4. `MatchGuards.standard(Locale)` needs an import

`java.util.Locale` is the one part of the guard layer that cannot leave the JVM, so the two functions
that take one are now extensions living in the JVM source set. The call site is unchanged and needs an
import:

```kotlin
import dev.kmemo.guard.standard   // for MatchGuards.standard(Locale)
import dev.kmemo.guard.forLocale  // for Vocabularies.forLocale(Locale)

val cache = SemanticCache(embedder, guards = MatchGuards.standard(Locale.ITALIAN))
```

There is also a new member taking an ISO 639 code, which works on every platform and needs no import:

```kotlin
val cache = SemanticCache(embedder, guards = MatchGuards.standard("it"))
```

## 5. `EvictionCause` has a fourth value

`NEAR_DUPLICATE` is reported when `deduplicateWrites` replaces an entry a new one duplicates. An
exhaustive `when` over `EvictionCause` with no `else` branch stops compiling until it handles the new
case.

**Affects you if** you match on `CacheEvent.Eviction.cause`.

## The behaviour change worth knowing about

`MatchGuards.standard()` has an eleventh guard. `SubSpanGuard` catches the near miss where one prompt is
the other plus a clause that narrows the question, which no other guard sees because word overlap is
perfect. It is measured at zero false rejections across all three corpora, so it should not cost you a
hit that `1.x` served, but it will reject some matches `1.x` accepted.

On the blind validation split it moves the false-hit rate from 0.333 to 0.324. If you need the old
behaviour exactly, build the list yourself from the guards you want.

## What does not change

The `Embedder`, `CacheStore`, `Verifier` and `MatchGuard` seams keep their shapes. `getOrPut`, `lookup`,
`get`, `put`, `warm`, `explain` and `invalidate` keep their signatures. Every store adapter and every
framework integration keeps its coordinates and its API. Scopes, thresholds, the event stream and the
metrics names are untouched.

Everything `2.0` adds is opt-in and defaulted off: reranking, quantized retrieval, write deduplication,
adaptive thresholds, the response-aware guard, the exact-match layer and shadow mode. A `1.x`
configuration that compiles against `2.0` behaves the way it did, apart from the eleventh guard above.
