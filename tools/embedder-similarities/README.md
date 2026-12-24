# Similarities from three embedding models

`embed.py` writes the cosine similarity that three public models give every pair of the labelled splits. The
result is committed as `embedder-similarities.json` in the test resources of `kmemo-core`, so the build can
compare the guards with a threshold without downloading a model.

```bash
python3.11 -m venv .venv
.venv/bin/pip install -r requirements.txt
.venv/bin/python embed.py
```

It needs the two fetched splits, so run `fetch.py` in `external-corpus` and `qqp-corpus` first. The models
are pinned to a revision and downloaded from Hugging Face the first time.

Run it again when a pair is added to a written split. The file holds one number per pair in the order the
corpus lists them, and the tests that read it fail when the counts differ.
