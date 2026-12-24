"""The command line: `kmemo check` asks about two prompts, `kmemo score` measures a decider."""

from __future__ import annotations

import argparse
import importlib
import os
import sys
from typing import Optional, Sequence

from . import GUARDS, LANGUAGES, Guards
from .scoring import Decider, failed_vectors, score


def _decider(name: str) -> Decider:
    """`package.module:function`, looked up from the current directory as well as from what is installed."""
    module, _, attribute = name.partition(":")
    if not attribute:
        raise SystemExit(f"--decider takes module:function, not {name}")
    sys.path.insert(0, os.getcwd())
    found = getattr(importlib.import_module(module), attribute, None)
    if not callable(found):
        raise SystemExit(f"{module} has no function called {attribute}")
    return found


def main(argv: Optional[Sequence[str]] = None) -> int:
    parser = argparse.ArgumentParser(prog="kmemo", description="Guards for a semantic cache.")
    commands = parser.add_subparsers(dest="command", required=True)

    guards = argparse.ArgumentParser(add_help=False)
    guards.add_argument("--preset", default="standard", choices=["standard", "short-questions", "public-questions"])
    guards.add_argument("--language", default="en", choices=LANGUAGES)
    guards.add_argument("--without", action="append", default=[], choices=GUARDS, metavar="GUARD",
                        help="leave a guard out; repeatable")

    check = commands.add_parser("check", parents=[guards], help="ask whether one answer serves two prompts")
    check.add_argument("prompt")
    check.add_argument("cached")

    scoring = commands.add_parser("score", parents=[guards], help="score a decider on labelled corpora")
    scoring.add_argument("corpus", nargs="*", help="files shaped like spec/corpus/SCHEMA.json")
    scoring.add_argument("--decider", metavar="MODULE:FUNCTION",
                         help="score this instead of the guards: it takes the prompt and the cached prompt "
                              "and returns whether to serve")
    scoring.add_argument("--vectors", metavar="FILE", help="also check the conformance vectors")

    args = parser.parse_args(argv)
    chain = Guards(args.preset, args.language, args.without)
    if args.command == "check":
        verdict = chain.check(args.prompt, args.cached)
        print(verdict)
        return 0 if verdict else 1

    wrong: list[str] = []
    if args.vectors:
        total, wrong = failed_vectors(args.vectors)
        print(f"conformance vectors: {total - len(wrong)}/{total} reproduced")
        for line in wrong:
            print(f"  {line}")
    decider = _decider(args.decider) if args.decider else chain.allows
    for corpus in args.corpus:
        print(score(corpus, decider))
    return 1 if wrong else 0


if __name__ == "__main__":
    sys.exit(main())
