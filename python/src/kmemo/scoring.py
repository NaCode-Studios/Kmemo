"""Scores anything that decides whether to serve a cached answer, on a labelled corpus.

The metric is spec/corpus/METRIC.md: the share of near misses refused and the share of paraphrases kept,
each with its 95% Wilson interval, with every pair asked in both directions because either prompt could be
the one already cached.
"""

from __future__ import annotations

import json
import math
from dataclasses import dataclass
from pathlib import Path
from typing import Callable, Union

from . import Guards, rules

Decider = Callable[[str, str], bool]
"""Takes the prompt and the cached prompt, and says whether to serve."""

_Z_95 = 1.959964


@dataclass(frozen=True)
class Score:
    corpus: str
    standing: str
    near_misses: int
    refused: int
    paraphrases: int
    kept: int

    def __str__(self) -> str:
        return (
            f"{self.corpus:<20} ({self.standing}) "
            f"near misses refused {_rate(self.refused, self.near_misses)}, "
            f"paraphrases kept {_rate(self.kept, self.paraphrases)}"
        )


def score(corpus: Union[str, Path], decider: Decider) -> Score:
    """Asks `decider` about every pair of a file shaped like spec/corpus/SCHEMA.json, both ways round."""
    path = Path(corpus)
    document = json.loads(path.read_text(encoding="utf-8"))
    refused = near_misses = kept = paraphrases = 0
    for pair in document["pairs"]:
        a, b = pair["a"], pair["b"]
        served = decider(a, b) and decider(b, a)
        if pair["shouldMatch"]:
            paraphrases += 1
            kept += served
        else:
            near_misses += 1
            refused += not served
    # An unlabelled standing is the least a file can claim for itself.
    return Score(path.stem, document.get("standing", "in-sample"), near_misses, refused, paraphrases, kept)


def failed_vectors(vectors: Union[str, Path]) -> tuple[int, list[str]]:
    """How many conformance vectors there are, and a line for each this implementation gets wrong."""
    documents = json.loads(Path(vectors).read_text(encoding="utf-8"))["vectors"]
    each = {name: Guards(without=[n for n, _ in rules.STANDARD if n != name]) for name, _ in rules.STANDARD}
    wrong = []
    for vector in documents:
        refused = not each[vector["guard"]].allows(vector["query"], vector["candidate"])
        if refused != vector["reject"]:
            wrong.append(
                f"{vector['guard']} should {'refuse' if vector['reject'] else 'allow'} "
                f"{vector['query']!r} against {vector['candidate']!r}"
            )
    return len(documents), wrong


def _rate(count: int, of: int) -> str:
    if of == 0:
        return "none in this corpus"
    low, high = _wilson(count, of)
    return f"{count}/{of} ({100 * count / of:.1f}% [{100 * low:.1f}, {100 * high:.1f}])"


def _wilson(count: int, of: int) -> tuple[float, float]:
    p = count / of
    z2 = _Z_95 * _Z_95
    denominator = 1.0 + z2 / of
    centre = (p + z2 / (2 * of)) / denominator
    spread = _Z_95 / denominator * math.sqrt(p * (1 - p) / of + z2 / (4 * of * of))
    return max(0.0, centre - spread), min(1.0, centre + spread)
