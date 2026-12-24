"""Guards for a semantic cache: whether the answer to one prompt also answers another.

    from kmemo import Guards

    guards = Guards()
    guards.allows("Convert 250 USD to EUR", "Convert 100 USD to EUR")      # False
    guards.check("Convert 250 USD to EUR", "Convert 100 USD to EUR")       # refused by numeric

An embedding model puts those two prompts close together, and a cache that only compares embeddings
answers the first with the answer to the second. The guards read the words instead. They need no model and
no network, and this package has no dependencies.

The rules are the ones the Kotlin library ships, and its build compares the verdicts of the two on every
pair of every labelled corpus it has.
"""

from __future__ import annotations

from dataclasses import dataclass
from functools import lru_cache
from pathlib import Path
from typing import Iterable, Optional

from . import rules
from .rules import Vocabulary

__all__ = ["GUARDS", "Guards", "LANGUAGES", "Verdict", "Vocabulary"]

LANGUAGES: tuple[str, ...] = ("en", "it", "es", "de", "fr")
"""The languages with a vocabulary pack. Your own goes through `Vocabulary.load`."""

GUARDS: tuple[str, ...] = tuple(name for name, _ in rules.STANDARD)
"""The name of every guard, in the order they run."""

_PRESETS = {
    "standard": rules.STANDARD,
    "short-questions": rules.SHORT_QUESTIONS,
    "public-questions": rules.PUBLIC_QUESTIONS,
}


@lru_cache(maxsize=None)
def _pack(language: str) -> Vocabulary:
    if language not in LANGUAGES:
        raise ValueError(f"no vocabulary for {language!r}; there is one for {', '.join(LANGUAGES)}")
    return Vocabulary.load(Path(__file__).parent / "vocabulary" / f"{language}.json")


@dataclass(frozen=True)
class Verdict:
    """What the guards said about one candidate. True when it may be served."""

    refused_by: Optional[str]
    """The first guard that refused, or None."""

    def __bool__(self) -> bool:
        return self.refused_by is None

    def __str__(self) -> str:
        return "allowed" if self else f"refused by {self.refused_by}"


class Guards:
    """A chain of guards. Safe to share between threads.

    preset: "standard"; "short-questions", which also reads differences in prompts of three words; or
        "public-questions", which compares names whatever their case or ending.
    language: the language the prompts are in, or a `Vocabulary` of your own.
    without: names from `GUARDS` to leave out, such as the ones `PolicyCalibrator` dropped.
    """

    def __init__(
        self,
        preset: str = "standard",
        language: "str | Vocabulary" = "en",
        without: Iterable[str] = (),
    ) -> None:
        if preset not in _PRESETS:
            raise ValueError(f"no preset {preset!r}; there is {', '.join(_PRESETS)}")
        dropped = frozenset(without)
        unknown = dropped - set(GUARDS)
        if unknown:
            raise ValueError(f"no guard called {', '.join(sorted(unknown))}; there is {', '.join(GUARDS)}")
        self._chain = [(name, rule) for name, rule in _PRESETS[preset] if name not in dropped]
        self._vocabulary = language if isinstance(language, Vocabulary) else _pack(language)

    def check(self, prompt: str, cached: str) -> Verdict:
        """Whether the answer stored for `cached` may be given to `prompt`, and which guard says no."""
        for name, rule in self._chain:
            if rule(prompt, cached, self._vocabulary):
                return Verdict(name)
        return Verdict(None)

    def allows(self, prompt: str, cached: str) -> bool:
        """`check` as a yes or no, which is also what the scorer calls."""
        return bool(self.check(prompt, cached))
