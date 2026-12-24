"""The guards inside GPTCache, in front of whichever evaluation it already uses.

    from gptcache.similarity_evaluation import OnnxModelEvaluation
    from kmemo.gptcache import GuardedEvaluation

    cache.init(similarity_evaluation=GuardedEvaluation(OnnxModelEvaluation()), ...)
"""

from __future__ import annotations

from typing import Any, Optional

from gptcache.similarity_evaluation import SimilarityEvaluation

from . import Guards

__all__ = ["GuardedEvaluation"]


class GuardedEvaluation(SimilarityEvaluation):
    """Scores a refused candidate at the bottom of the range, and leaves the rest to `evaluation`.

    The guards run first, so a refusal also saves whatever `evaluation` would have cost.
    """

    def __init__(self, evaluation: SimilarityEvaluation, guards: Optional[Guards] = None) -> None:
        self._evaluation = evaluation
        self._guards = guards or Guards()

    def evaluation(self, src_dict: dict[str, Any], cache_dict: dict[str, Any], **kwargs: Any) -> float:
        prompt, cached = src_dict.get("question"), cache_dict.get("question")
        if isinstance(prompt, str) and isinstance(cached, str) and not self._guards.allows(prompt, cached):
            return self.range()[0]
        return self._evaluation.evaluation(src_dict, cache_dict, **kwargs)

    def range(self) -> tuple[float, float]:
        return self._evaluation.range()
