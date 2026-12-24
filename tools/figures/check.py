"""Checks that the published documents still say what the measurements said.

    python3 check.py

No Gradle, no Kotlin, no JVM. It reads `docs/figures.json`, whose entries are written by the tests that
compute each number, and looks for every line in the document that is supposed to carry it.

It also reports what the last build measured. A figure that needs a fetched dataset or a native target
cannot be measured everywhere, and it is listed as skipped with the reason: a report that drops the rows
it could not compute reads as full coverage. `--require-measured` turns any of them into a failure.

The expensive half lives in `tools/corpus-runner`, which recomputes the corpus figures from the published
specification, with no part of this repository's source involved.
"""

from __future__ import annotations

import json
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent.parent
FIGURES = ROOT / "docs" / "figures.json"


def main() -> int:
    figures = json.loads(FIGURES.read_text(encoding="utf-8"))["figures"]
    texts = {name: (ROOT / name).read_text(encoding="utf-8") for f in figures for name in f["documents"]}

    stale = [
        (figure["id"], name, claim)
        for figure in figures
        for name in figure["documents"]
        for claim in figure["claims"]
        if claim not in texts[name]
    ]
    for figure_id, name, claim in stale:
        print(f"  {name} no longer carries {figure_id}:\n    {claim}")
    lines = sum(len(f["claims"]) * len(f["documents"]) for f in figures)
    print(f"{lines - len(stale)} of {lines} published lines match, across {len(figures)} figures")
    if stale:
        print(
            "\nThe measurement is right and the prose is stale. Edit the document, or regenerate "
            "docs/figures.json if the measurement was meant to move."
        )

    status = {
        path.stem: path.read_text(encoding="utf-8").strip()
        for path in ROOT.glob("*/build/figures/*.txt")
    }
    unmeasured = {f["id"]: status.get(f["id"], "not run") for f in figures if status.get(f["id"]) != "measured"}
    if status:
        print(f"{len(figures) - len(unmeasured)} of {len(figures)} figures were measured by the last build")
        for figure_id, why in sorted(unmeasured.items()):
            print(f"  {figure_id}: {why}")
    else:
        print("no build has run here, so none of them was measured again")

    if "--require-measured" in sys.argv[1:] and unmeasured:
        return 1
    return 1 if stale else 0


if __name__ == "__main__":
    sys.exit(main())
