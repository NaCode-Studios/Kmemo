"""Fetches paraphrase pairs in German, Spanish and French that this repository did not write.

    .venv/bin/python fetch.py

It writes ../../build/language-corpus/{de,es,fr}.json in the shape of spec/corpus/SCHEMA.json. README.md says
what the pairs are and what a figure measured on them is worth.
"""

from __future__ import annotations

import hashlib
import io
import json
import sys
import urllib.request
from pathlib import Path

import pyarrow.parquet as pq

OUT = Path(__file__).resolve().parent.parent.parent / "build" / "language-corpus"
DATASET = "google-research-datasets/paws-x"
REVISION = "4cd8187c404bda33cb1f62b49b001115862acf37"

# The bytes the published figures were measured on.
FILES = {
    "de": "9f50249f813edbde93aa86668775779671457aee6b0fa334d1acd5d8d9f83fe6",
    "es": "5ba872e113a79c783616e59d3d28ec0e922b6db745d797e5eb95010a32928bee",
    "fr": "98844ef252bf38c42cbbf144ec30984c9e54c4c204d0e777c083831130593f4b",
}


def main() -> int:
    OUT.mkdir(parents=True, exist_ok=True)
    for language, expected in FILES.items():
        file = f"{language}/test-00000-of-00001.parquet"
        url = f"https://huggingface.co/datasets/{DATASET}/resolve/{REVISION}/{file}"
        raw = urllib.request.urlopen(url, timeout=300).read()
        digest = hashlib.sha256(raw).hexdigest()
        if digest != expected:
            print(f"{file}: sha256 is {digest}, expected {expected}", file=sys.stderr)
            return 1
        table = pq.read_table(io.BytesIO(raw)).to_pydict()
        pairs = [
            {"a": a, "b": b, "shouldMatch": label == 1, "category": "paws-x"}
            for a, b, label in zip(table["sentence1"], table["sentence2"], table["label"])
            # The translators marked a few sentences as not translatable.
            if a.strip() and b.strip() and "NS" not in (a.strip(), b.strip())
        ]
        document = {
            "about": f"PAWS-X, {language} test split: PAWS sentences translated by people. Fetched by "
                     "tools/language-corpus/fetch.py, never committed. No guard may be tuned against it.",
            "standing": "blind",
            "schema": "spec/corpus/SCHEMA.json",
            "dataset": DATASET,
            "revision": REVISION,
            "file": file,
            "sourceSha256": digest,
            "pairs": pairs,
        }
        (OUT / f"{language}.json").write_text(
            json.dumps(document, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
        near = sum(not p["shouldMatch"] for p in pairs)
        print(f"{language}: {len(pairs):,} pairs, {near:,} near misses, {len(pairs) - near:,} paraphrases")
    return 0


if __name__ == "__main__":
    sys.exit(main())
