"""Writes which prompts of the two streams are close to an earlier one, and how close.

    python3 fetch.py && python3 neighbours.py

`TrafficMeasurementTest` replays the streams through the cache's own decisions. It needs the similarity of
every prompt to the ones before it, and those come from an embedding model, which a build should not
download. So they are computed here, once, and committed as
`kmemo-core/src/jvmTest/resources/stream-neighbours.txt`: positions and cosines, with no prompt in it.

A stream is a header line and then one line per prompt that had an earlier one at FLOOR or above: its
position, then `position:cosine` for the nearest of them, nearest first.
"""

from __future__ import annotations

import json
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent.parent
OUT = ROOT / "kmemo-core/src/jvmTest/resources/stream-neighbours.txt"
STREAMS = ("search", "arena")

# The model LocalEmbedder runs, at full precision.
MODEL = "BAAI/bge-small-en-v1.5"
REVISION = "5c38ec7c405ec4b44b94cc5a9bb96e735b38267a"
FLOOR = 0.85
# A lookup considers five stored candidates. The rest are there because some neighbours were answered from
# the cache themselves, and so were never stored.
NEAREST = 12


def main() -> int:
    import numpy as np
    from sentence_transformers import SentenceTransformer

    encoder = SentenceTransformer(MODEL, revision=REVISION)
    lines = []
    for name in STREAMS:
        prompts = json.loads((ROOT / f"build/stream-corpus/{name}.json").read_text(encoding="utf-8"))["prompts"]
        vectors = encoder.encode(prompts, normalize_embeddings=True, batch_size=128).astype("float32")
        found = []
        for start in range(0, len(prompts), 1000):
            block = vectors[start : start + 1000] @ vectors.T
            for offset, row in enumerate(block):
                index = start + offset
                near = np.flatnonzero(row[:index] >= FLOOR)
                near = near[np.argsort(-row[near], kind="stable")][:NEAREST]
                if len(near):
                    found.append(f"{index} " + " ".join(f"{i}:{min(row[i], 1.0):.4f}" for i in near))
        lines += [f"# {name} {MODEL}@{REVISION} floor={FLOOR} prompts={len(prompts)}", *found]
        print(f"{name}: {len(found):,} of {len(prompts):,} prompts have an earlier one at {FLOOR} or above")
    OUT.write_text("\n".join(lines) + "\n", encoding="utf-8")
    print(f"wrote {OUT.relative_to(ROOT)}, {OUT.stat().st_size:,} bytes")
    return 0


if __name__ == "__main__":
    sys.exit(main())
