"""The GPTCache adapter, against GPTCache itself where it is installed and against its interface where not."""

import importlib
import sys
import types
import unittest

try:
    from gptcache.similarity_evaluation import SimilarityEvaluation
except ImportError:

    class SimilarityEvaluation:  # the two methods GPTCache calls
        pass

    package = types.ModuleType("gptcache")
    evaluations = types.ModuleType("gptcache.similarity_evaluation")
    evaluations.SimilarityEvaluation = SimilarityEvaluation
    sys.modules.update({"gptcache": package, "gptcache.similarity_evaluation": evaluations})


class Counting(SimilarityEvaluation):
    def __init__(self):
        self.calls = 0

    def evaluation(self, src_dict, cache_dict, **kwargs):
        self.calls += 1
        return 0.93

    def range(self):
        return 0.0, 1.0


class InsideGptCache(unittest.TestCase):
    def test_a_refusal_never_reaches_the_evaluation(self):
        inner = Counting()
        guarded = importlib.import_module("kmemo.gptcache").GuardedEvaluation(inner)
        self.assertEqual((0.0, 1.0), guarded.range())
        amounts = {"question": "Convert 250 USD to EUR"}, {"question": "Convert 100 USD to EUR"}
        self.assertEqual(0.0, guarded.evaluation(*amounts))
        self.assertEqual(0, inner.calls)
        same = {"question": "What causes jet lag?"}, {"question": "What causes jet lag?"}
        self.assertEqual(0.93, guarded.evaluation(*same))
        self.assertEqual(1, inner.calls)


if __name__ == "__main__":
    unittest.main()
