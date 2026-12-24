# Paraphrase pairs in German, Spanish and French

`fetch.py` downloads the test split of [PAWS-X](https://huggingface.co/datasets/google-research-datasets/paws-x)
in three languages, checks each file against its SHA-256, and writes
`../../build/language-corpus/{de,es,fr}.json`.

```bash
python3 -m venv .venv
.venv/bin/pip install -r requirements.txt
.venv/bin/python fetch.py
```

`LanguagePackTest` reads them to measure the vocabulary packs. Without them it says it was skipped; CI
passes `-PlanguageCorpusRequired=true` and fails instead.

The pairs are PAWS sentences translated by people, about two thousand per language. A few that the
translators marked as untranslatable are left out. PAWS-X also covers Chinese, Japanese and Korean, for
which there is no pack. It has no Italian, and no labelled Italian pairs were found elsewhere, so the
Italian pack is only tested on pairs written in this repository.

The pairs are never committed: they are Google's, under the dataset's own terms. The rule for every blind
split applies: count the failures, and do not read them while changing a guard or a pack.
