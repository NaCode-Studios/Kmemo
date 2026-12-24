"""Every verdict of this package against the Kotlin library's, pair by pair.

`./gradlew :kmemo-core:jvmTest --tests '*VerdictExportTest*'` writes the Kotlin side. Without it there is
nothing to compare with and the test is skipped, unless KMEMO_VERDICTS_REQUIRED is set, as it is in CI.
"""

import json
import os
import unittest
from pathlib import Path

from kmemo import Vocabulary, rules

ROOT = Path(__file__).resolve().parent.parent.parent
VERDICTS = ROOT / "kmemo-core" / "build" / "verdicts"


class AgainstKotlin(unittest.TestCase):
    def test_every_verdict_is_the_same(self):
        files = sorted(VERDICTS.glob("*.txt"))
        if not files:
            if os.environ.get("KMEMO_VERDICTS_REQUIRED"):
                self.fail(f"{VERDICTS} is empty; run VerdictExportTest first")
            self.skipTest("no verdicts to compare with")

        chain = dict(rules.STANDARD)
        variants = [
            ("entity in public-questions", dict(rules.PUBLIC_QUESTIONS)["entity"]),
            ("substitution in short-questions", dict(rules.SHORT_QUESTIONS)["substitution"]),
        ]
        for file in files:
            header, *lines = file.read_text(encoding="utf-8").splitlines()
            path, language, names = header.split(" ")
            self.assertEqual(names.split(","), list(chain), "the two chains differ")
            vocabulary = Vocabulary.load(ROOT / "spec" / "vocabulary" / f"{language}.json")
            pairs = json.loads((ROOT / path).read_text(encoding="utf-8"))["pairs"]
            self.assertEqual(len(pairs), len(lines), file.name)

            guards = [*chain.items(), *variants]
            different = []
            for pair, line in zip(pairs, lines):
                for (prompt, cached), said in zip(((pair["a"], pair["b"]), (pair["b"], pair["a"])), line.split()):
                    expected = int(said, 16)
                    for index, (name, rule) in enumerate(guards):
                        if rule(prompt, cached, vocabulary) != bool(expected >> index & 1):
                            different.append(f"{name}: {prompt!r} against {cached!r}")
            # A pair of a blind split is counted and never printed: reading its failures would spend it.
            shown = different[:5] if "jvmTest/resources" in path else []
            self.assertFalse(different, f"{file.name}: {len(different)} verdicts differ\n" + "\n".join(shown))
            print(f"{file.stem}: {2 * len(guards) * len(pairs):,} verdicts agree")


if __name__ == "__main__":
    unittest.main()
