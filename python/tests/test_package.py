"""What a caller of the package sees."""

import contextlib
import io
import json
import re
import sys
import tempfile
import types
import unittest
from pathlib import Path

import kmemo
from kmemo import GUARDS, LANGUAGES, Guards
from kmemo.__main__ import main
from kmemo.scoring import failed_vectors, score

ROOT = Path(__file__).resolve().parent.parent.parent


def run(*args):
    out = io.StringIO()
    with contextlib.redirect_stdout(out):
        code = main(args)
    return code, out.getvalue()


class TheGuards(unittest.TestCase):
    def test_a_different_amount_is_refused_and_a_rewording_is_not(self):
        verdict = Guards().check("Convert 250 USD to EUR", "Convert 100 USD to EUR")
        self.assertFalse(verdict)
        self.assertEqual("refused by numeric", str(verdict))
        self.assertTrue(Guards().allows("How can I reverse a Python list?", "How do I reverse a list in Python?"))

    def test_a_guard_can_be_left_out(self):
        prompts = "Convert 250 USD to EUR", "Convert 100 USD to EUR"
        self.assertTrue(Guards(without=["numeric", "unit", "substitution"]).allows(*prompts))
        with self.assertRaisesRegex(ValueError, "no guard called numbers"):
            Guards(without=["numbers"])

    def test_presets(self):
        self.assertTrue(Guards().allows("define recursion now", "explain recursion now"))
        self.assertFalse(Guards("short-questions").allows("sales tax oregon", "sales tax washington"))
        with self.assertRaisesRegex(ValueError, "no preset"):
            Guards("strictest")

    def test_every_language_has_a_pack_of_its_own(self):
        self.assertFalse(Guards(language="it").allows("quali cibi non mangiare", "quali cibi mangiare"))
        self.assertTrue(Guards(language="en").allows("quali cibi sono buoni", "quali cibi sono buoni"))
        for language in LANGUAGES:
            Guards(language=language).check("a", "b")
        with self.assertRaisesRegex(ValueError, "no vocabulary for 'tlh'"):
            Guards(language="tlh")


class TheCommand(unittest.TestCase):
    def test_check_says_which_guard_refused(self):
        self.assertEqual((1, "refused by numeric\n"), run("check", "Convert 250 USD", "Convert 100 USD"))
        self.assertEqual((0, "allowed\n"), run("check", "define recursion", "define recursion"))

    def test_score_takes_any_decider(self):
        with tempfile.TemporaryDirectory() as folder:
            corpus = Path(folder) / "mine.json"
            corpus.write_text(json.dumps({"standing": "blind", "pairs": [
                {"a": "x 1", "b": "x 2", "shouldMatch": False},
                {"a": "x", "b": "x", "shouldMatch": True},
            ]}))
            always = types.ModuleType("always")
            always.serve = lambda prompt, cached: True
            sys.modules["always"] = always
            _, output = run("score", str(corpus), "--decider", "always:serve")
            self.assertIn("(blind) near misses refused 0/1", output)
            self.assertIn("paraphrases kept 1/1", output)
            self.assertEqual(1, score(corpus, Guards().allows).refused)


@unittest.skipUnless((ROOT / "spec").is_dir(), "not in the repository")
class TheRepository(unittest.TestCase):
    def test_the_conformance_vectors(self):
        total, wrong = failed_vectors(ROOT / "spec" / "guards" / "vectors.json")
        self.assertGreater(total, 1000)
        self.assertEqual([], wrong)

    def test_the_packs_are_the_published_ones(self):
        packaged = Path(kmemo.__file__).parent / "vocabulary"
        self.assertEqual(sorted(LANGUAGES), sorted(p.stem for p in packaged.glob("*.json")))
        for pack in packaged.glob("*.json"):
            self.assertEqual((ROOT / "spec" / "vocabulary" / pack.name).read_text("utf-8"), pack.read_text("utf-8"))

    def test_the_version_is_the_library_s(self):
        library = re.search(r'version = "([^"]+)"', (ROOT / "build.gradle.kts").read_text("utf-8")).group(1)
        self.assertIn(f'version = "{library}"', (ROOT / "python" / "pyproject.toml").read_text("utf-8"))
        # The install line names no version, so there is none to go stale.
        self.assertIn("```bash\npip install kmemo\n```", (ROOT / "python" / "README.md").read_text("utf-8"))

    def test_the_readme_says_what_the_package_does(self):
        readme = (ROOT / "python" / "README.md").read_text("utf-8")
        sample = readme.split("```python\n", 1)[1].split("```", 1)[0]
        names = {}
        checked = 0
        for line in sample.splitlines():
            code, _, expected = line.partition("  #")
            if expected:
                self.assertEqual(eval(expected.strip()), eval(code, names), code)
                checked += 1
            else:
                exec(code, names)
        self.assertEqual(3, checked)

    def test_the_readme_carries_the_published_gptcache_figures(self):
        readme = (ROOT / "python" / "README.md").read_text("utf-8")
        published = (ROOT / "docs" / "MEASUREMENTS.md").read_text("utf-8")
        rows = re.findall(r"\| (held-out|validation) \| GPTCache(, with the guards)? \| (\d+ of \d+) \| (\d+ of \d+)", published)
        self.assertEqual(4, len(rows))
        for split, guarded, wrong, right in rows:
            self.assertIn(f"| {split}, {'with the guards' if guarded else 'GPTCache'} | {wrong} | {right} |", readme)

    def test_every_guard_is_named_in_the_specification(self):
        specification = (ROOT / "spec" / "guards" / "SPEC.md").read_text("utf-8")
        self.assertEqual([], [name for name in GUARDS if f"`{name}`" not in specification])


if __name__ == "__main__":
    unittest.main()
