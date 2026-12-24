"""Fetches two streams of prompts whose repetition was labelled by somebody else.

    python3 fetch.py

It writes ../../build/stream-corpus/{search,arena}.json: the prompts in dataset order, and beside each the
class of prompts that one answer serves.

A labelled pair says whether a guard is right about two prompts. It does not say how often a caller gets a
wrong answer, because that also depends on how often two such prompts meet, and only traffic knows that.
These two streams, `search` and `arena`, are the closest public thing to traffic with an answer key. What is
in them, who labelled them and how far the labels can be trusted is in README.md.

The files are gigabytes, nearly all of it embeddings and responses. Only the columns with the prompt and
its class are read, over range requests, which is about 14 MB. A range request cannot be checked against the
hash of the whole file, so what is pinned is the revision and the hash of the rows that came out.
"""

from __future__ import annotations

import hashlib
import io
import json
import sys
import urllib.request
from pathlib import Path

import pyarrow.parquet as pq

OUT = Path(__file__).resolve().parent.parent.parent / "build" / "stream-corpus"

# The first rows, in order. A stream cannot be sampled at random without breaking up the repetition.
ROWS = 10_000

STREAMS = {
    "search": {
        "dataset": "vCache/SemBenchmarkSearchQueries",
        "revision": "5159bff8ccf5d7c57dd82cbb24a76e2e5d24f1c0",
        "class": "id_set",
        "sha256": "6e4c195f6d74e2cad506a98b6ac84079eb9aad2730249c23fe28dc3a971410b9",
    },
    "arena": {
        "dataset": "vCache/SemBenchmarkLmArena",
        "revision": "c6f36229bef6a5f7936e5b9d982bd5766ef2f862",
        "class": "ID_Set",
        "sha256": "0ecdadeadaeb11a4a9eb1ce113074205f8a12dc9e106b22d8cb6fd31c213022e",
    },
}


class RangeFile(io.RawIOBase):
    """A remote file that downloads only what is read from it."""

    def __init__(self, url: str) -> None:
        self.url = url
        self.position = 0
        self.downloaded = 0
        with self._get(0, 0) as response:
            self.size = int(response.headers["Content-Range"].rsplit("/", 1)[1])

    def _get(self, first: int, last: int):
        request = urllib.request.Request(self.url, headers={"Range": f"bytes={first}-{last}"})
        response = urllib.request.urlopen(request, timeout=300)
        if response.status != 206:
            raise OSError(f"the server ignored a range request and offered the whole file: {self.url}")
        return response

    def readable(self) -> bool:
        return True

    def seekable(self) -> bool:
        return True

    def tell(self) -> int:
        return self.position

    def seek(self, offset: int, whence: int = io.SEEK_SET) -> int:
        self.position = {io.SEEK_SET: 0, io.SEEK_CUR: self.position, io.SEEK_END: self.size}[whence] + offset
        return self.position

    def readinto(self, buffer) -> int:
        length = min(len(buffer), self.size - self.position)
        if length <= 0:
            return 0
        with self._get(self.position, self.position + length - 1) as response:
            data = response.read()
        buffer[: len(data)] = data
        self.position += len(data)
        self.downloaded += len(data)
        return len(data)


def rows(dataset: str, revision: str, label: str) -> list[tuple[str, int]]:
    remote = RangeFile(f"https://huggingface.co/datasets/{dataset}/resolve/{revision}/train.parquet")
    file = pq.ParquetFile(remote)
    found: list[tuple[str, int]] = []
    for group in range(file.num_row_groups):
        table = file.read_row_group(group, columns=["prompt", label]).to_pydict()
        found += zip(table["prompt"], (int(c) for c in table[label]))
        if len(found) >= ROWS:
            break
    print(f"  {remote.downloaded:,} bytes of {remote.size:,}")
    return found[:ROWS]


def main() -> int:
    OUT.mkdir(parents=True, exist_ok=True)
    failed = False
    for name, stream in STREAMS.items():
        print(f"fetching {stream['dataset']}@{stream['revision'][:8]}")
        found = rows(stream["dataset"], stream["revision"], stream["class"])
        document = {
            "about": f"The first {len(found)} prompts of {stream['dataset']} and the class of each. "
                     "Written by tools/stream-corpus/fetch.py, never committed.",
            "dataset": stream["dataset"],
            "revision": stream["revision"],
            "prompts": [prompt for prompt, _ in found],
            "classes": [label for _, label in found],
        }
        canonical = json.dumps([document["prompts"], document["classes"]], ensure_ascii=False)
        digest = hashlib.sha256(canonical.encode("utf-8")).hexdigest()
        print(f"  {len(found):,} prompts, sha256 {digest}")
        if digest != stream["sha256"]:
            print(f"  ERROR: expected {stream['sha256']}", file=sys.stderr)
            failed = True
        (OUT / f"{name}.json").write_text(json.dumps(document, ensure_ascii=False) + "\n", encoding="utf-8")
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
