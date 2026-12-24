"""Writes the cosine similarity three public embedding models give every pair of the labelled splits.

    python3 embed.py

What a similarity threshold can do on its own is a question about an embedding model, and a build that
downloads one to ask it is a build nobody runs. So the answer is computed here, once, and committed as
`kmemo-core/src/jvmTest/resources/embedder-similarities.json`: one number per pair, in the order the
corpus file lists them, with no prompt in it. `ThresholdBaselineTest` and `PolicyMeasurementTest` read
it, and compute everything they publish from it.

The models are pinned to a revision, run on the CPU or on whatever torch finds, and the similarities
are rounded to four decimals, which is coarser than the difference between two machines.

Two things to know before reading a result.

`redis/langcache-embed-v1` was trained on Quora Question Pairs, so what it scores on `qqp` is not
evidence about questions it has not seen. Its own model card says so. It is here because it is the
default of the semantic cache that ships with Spring AI.

The written splits were never shown to any of these models.
"""

from __future__ import annotations

import json
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent.parent
RESOURCES = ROOT / "kmemo-core/src/jvmTest/resources"
OUT = RESOURCES / "embedder-similarities.json"

SPLITS = {
    "tuned": RESOURCES / "near-miss-corpus.json",
    "held-out": RESOURCES / "held-out-corpus.json",
    "validation": RESOURCES / "validation-corpus.json",
    "qqp": ROOT / "build/qqp-corpus/qqp-questions.json",
    "external": ROOT / "build/external-corpus/paws-wiki-test.json",
}

MODELS = {
    "BAAI/bge-small-en-v1.5": "5c38ec7c405ec4b44b94cc5a9bb96e735b38267a",
    "sentence-transformers/all-MiniLM-L6-v2": "1110a243fdf4706b3f48f1d95db1a4f5529b4d41",
    "redis/langcache-embed-v1": "2f6ffda359ab94a9c222947bfd87ea8f85ea7e0a",
}


def main() -> None:
    missing = [str(p.relative_to(ROOT)) for p in SPLITS.values() if not p.is_file()]
    if missing:
        raise SystemExit(f"missing {missing}: run tools/qqp-corpus/fetch.py and tools/external-corpus/fetch.py")

    from sentence_transformers import SentenceTransformer

    pairs = {name: json.loads(path.read_text(encoding="utf-8"))["pairs"] for name, path in SPLITS.items()}
    result = {}
    for model, revision in MODELS.items():
        encoder = SentenceTransformer(model, revision=revision)
        scores = {}
        for name, split in pairs.items():
            a = encoder.encode([p["a"] for p in split], normalize_embeddings=True, batch_size=128)
            b = encoder.encode([p["b"] for p in split], normalize_embeddings=True, batch_size=128)
            scores[name] = [round(float(x), 4) for x in (a * b).sum(axis=1)]
            print(f"{model:42s} {name:11s} {len(split)} pairs")
        result[model] = {"revision": revision, "similarities": scores}

    lines = json.dumps({"about": ABOUT, "models": result}, separators=(",", ":"))
    # One split per line, so a changed model is a diff somebody can read.
    OUT.write_text(lines.replace('"similarities":{', '"similarities":{\n').replace('],"', '],\n"') + "\n",
                   encoding="utf-8")
    print(f"wrote {OUT.relative_to(ROOT)}")


ABOUT = (
    "Cosine similarity per labelled pair, in corpus order, from the pinned models. "
    "Written by tools/embedder-similarities/embed.py."
)

if __name__ == "__main__":
    main()
