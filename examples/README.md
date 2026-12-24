# Kmemo examples

A cache in front of a three-question FAQ. It serves a rewording and refuses a question that differs by one
number.

```bash
./gradlew :examples:run
```

The embedding model runs in the process, so this needs no API key and no Docker. It prints:

```
HIT   Why do people get jet lag?
      Your body clock is still on the time you left. (similarity 0.926)
MISS  Monthly payment on a 300000 mortgage at 6 percent over 15 years?
      REJECTED_BY_GUARD: numeric: numbers differ: [15, 300000, 6] vs [30, 300000, 6] (similarity 0.966)
MISS  What is the best sourdough recipe?
      BELOW_THRESHOLD: best similarity 0.429 is under 0.9, the threshold here (similarity 0.429)
```

The refused question scored higher than the one that was served. A cache with only a threshold would have
answered it with the payment for the 30-year loan.

## With Redis

```bash
docker compose -f examples/docker-compose.yml up -d
KMEMO_REDIS_URL=redis://localhost:6379 ./gradlew :examples:run
```

The entries then live in Redis, survive a restart and are shared between processes. The rest of the code is
the same.

## What else is here

- [`readme/`](src/main/kotlin/dev/kmemo/examples/readme): the samples of the project README, compiled. A test
  fails when the two differ.
- [`guard/`](src/main/kotlin/dev/kmemo/examples/guard): a guard for one domain, held to `kmemo-guard-tck` from
  outside the library, the way yours would be.
- [`RagPipelineTest`](src/test/kotlin/dev/kmemo/examples/RagPipelineTest.kt) and
  [`DokimosEvaluationCacheTest`](src/test/kotlin/dev/kmemo/examples/DokimosEvaluationCacheTest.kt): a retrieval
  pipeline and an evaluation suite behind the cache, with the numbers they publish.
