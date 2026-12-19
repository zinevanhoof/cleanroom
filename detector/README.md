# Placeholder detector

Finds values that stand in for a missing value in text columns ("onbekend", "nog te bepalen", "n/a", "à définir"),
including spellings no rule or marker list knows. The worker's disguised-nulls scan sends every distinct value of a TEXT column
to the detector service and gets a score per value (`PlaceholderDetector`; see "Finding disguised nulls" in the repository's [README](../README.md)).
This folder holds the service (`rust-detector/`) and everything to rebuild the model it ships.

## How a column is scored

Per distinct value, lower-cased:

1. **Static embedding**: a Potion model (`minishlab/potion-multilingual-128M`) further trained with Tokenlearn on table
   values, with Qwen3-Embedding-4B as teacher, then trimmed to the nl/fr/de/en vocabulary. CPU only, ~100K values/s.
2. **Three signals**, each z-scored within the column: a logistic-regression **classifier** on the vector; **isolation**
   (1 − mean cosine to the 10 nearest values in the column; above 5,000 values only for the classifier's top 2,000);
   **log frequency**. Plus a **symbol** input for values of only punctuation.
3. **Combination**: a logistic regression on those inputs, with weights that change with the column's size (knots at
   100, 1k, 3k, 10k and 30k distinct values, linear in log10(size) between them, flat outside).

The service loads the model as int8 (~250 MB in memory). `POST /score` takes a request's columns either as JSON or,
for big columns, as an NDJSON stream (`[column, value, count]` per line) that it reads as it arrives. It embeds a big
column a block at a time and writes the answer a piece at a time. The worker sends the stream; the scripts here send
JSON. The request formats and settings (`DETECTOR_JSON`, `DETECTOR_INT8`, `DETECTOR_ADDR`, `DETECTOR_MAX_BODY_MB`) are
described at the top of `rust-detector/src/bin/detector_service.rs`.

## What is here

| path | what | in git |
|---|---|---|
| `rust-detector/` | the service (`detector_service`, `POST /score`) and `score_file` for scoring a columns file; `Dockerfile` builds the image `cleanroom-detector` with the model inside | yes (`target/` no) |
| `models/potion-qwen4b-tables-nlfrdeen/` | the trimmed static model | no |
| `models/detector-qwen4b-final-nlfrdeen/` | the shipped detector: weights trained on **all** tables (train and test) | no |
| `models/detector-qwen4b-knots-nlfrdeen/` | the same setup trained on the **train** tables only: the one to measure with | no |
| `data/raw/` | the downloaded WDC tables, `wdc_inventory.tsv` | no |
| `data/build/` | the corpus: `train/` and `test/` tables, `columns.tsv`, `labels.tsv`, `placeholders_split.tsv`, `tokenlearn_texts.txt` | no |
| `data/wdc_cache/` | the WDC archives' tables of contents, so a new download is quick | no |
| `results/` | the measurements below | yes |
| `placeholders_generated_all.tsv` | ~10K generated placeholder spellings of 140 concepts (nl/fr/de/en) | yes |
| `*.py` | the pipeline and measurements (below) | yes |

`data/` holds tables downloaded from websites and can contain personal data: it is gitignored and must never be
committed. `.dockerignore` lets only the Rust sources and the shipped model files into the image's build context.

## Rebuilding

Run from this folder; every script's docstring lists its options and the packages it needs.

| step | command | writes |
|---|---|---|
| 1. download | `python3 wdc_download.py` (resumes when run again) | `data/raw/` |
| 2. corpus | `python3 build_corpus.py` | `data/build/` |
| 3. teacher vectors | `python3 featurize_qwen.py` (GPU, hours; resumes) | `data/featurized/` (~12 GB, deleted after training) |
| 4. Tokenlearn | `python3 tokenlearn_train.py` | `models/potion-qwen4b-tables/` (untrimmed, not kept) |
| 5a. measure | `python3 evaluate.py --only new --name qwen4b-knots` | `results/evaluate-qwen4b-knots.json`, `models/detector-qwen4b-knots/` |
| 5b. production | `python3 evaluate.py --final --name qwen4b-final` | `models/detector-qwen4b-final/` |
| 6. trim | `python3 trim_vocab.py` (and `--detector models/detector-qwen4b-knots/detector.json`) | `models/*-nlfrdeen/` |
| 7. image | `docker compose -f infra/compose.yaml --profile detector build detector` (from the repository root) | `cleanroom-detector:latest` |

Steps 3 and 4 make the static model; only `tokenlearn_texts.txt` is needed for them. To retrain only the detector's
weights (step 5) without them, pass the trimmed model: `--new models/potion-qwen4b-tables-nlfrdeen`. `evaluate.py`
stores the model path as given, so then set `embedding.models` in the saved detector.json to
`["../potion-qwen4b-tables-nlfrdeen"]` (paths are relative to the detector's folder) and skip step 6.

Other scripts:
- `detect.py`: the Python reference of the pipeline, read from detector.json alone. `export` writes the test columns
  (`data/build/test_columns.jsonl`), `score` scores them, `compare` checks a Rust scores file
  (`cargo run --release --bin score_file -- … --int8` in `rust-detector/`) value by value.
- `large_columns.py`: recall on large merged test columns, scored by a running service with the split detector.
- `llm_rerank.py`: reranks the split detector's top 30 per column with the local LLM, the way the worker's
  `DisguisedNullsJudge` asks. Needs `results/scores-rust-nlfrdeen-int8.jsonl` (the split detector's int8 scores from `score_file`).
- `export_markers.py`: writes the worker's known markers (`placeholder-markers.txt`) from the corpus's spellings.
- `fuzzy_markers.py`: the measurement behind the worker's fuzzy marker match (1 edit, keys of 6+ characters).
- `textcheck.py`: how much text a table file has, and the corpus's "is this a text column" rule. The worker's fallback
  without the LLM is a simpler form of it (`TextColumnReader.isText`: ≥ 20 filled cells, ≥ 70% of distinct values are
  words).

## Results

**Test tables** (784 columns of websites never used in training, placeholders of concepts never used in training;
split detector, `results/evaluate-qwen4b-knots.json`):

| ranking | AP | recall@5 | recall@20 |
|---|---|---|---|
| pipeline | 0.857 | 91.9% | 96.1% |
| classifier alone | 0.754 | 80.9% | 88.8% |

The shipped detector also learned the test concepts, so it has no held-out numbers of its own; the split run is its
estimate.

**Large columns** (`results/large-columns-knots.json`, int8 service): recall@20 is 88% at 1K distinct values and 82%
at 10K–30K in one language; for columns mixing four languages it drops to 66–67% above 10K (recall@50: 72–74%).

**LLM rerank** of the top 30 (`results/llm-rerank-k30-n200.json`, 200 test columns): AP 0.891 → 0.937, precision of
the LLM's list 92%, ~3.5 s per column. This is why the worker shows the detector's candidates to the LLM.

## What earlier research found

The experiments before this corpus (Potion on Wikidata/GeoNames test columns and harvested real tables; removed from the
repository) settled the design:
- A **static embedding model with a small trained pipeline** is as good as e5-small at ~5x the speed and needs no
  GPU. Qwen3-Embedding-0.6B tied with it in the pipeline (its classifier alone was better) at ~300 values/s.
- **Lower-casing** was the biggest single gain (`Ignore` is three pieces, `ignore` one).
- The **learned combination** of the signals was the biggest pipeline gain, and its weights must be learned on columns
  that look like the target data (real columns are flatter than generated ones).
- **Heavier heads do not beat a linear probe** (MLP, SVM, fine-tuning the vectors), and **more training placeholders on
  frozen Potion did not help**. Adapting the static model itself to table values with **Tokenlearn** did (+0.06 AP on
  real columns with bge-m3 as teacher), which led to this corpus and the Qwen3-Embedding-4B teacher.
- **Numbers and dates** are not for embeddings: a model cannot know that `999` is impossible for an age. The worker's
  shape, frequency and marker rules handle those columns.
- Potion's tokenizer puts spaces around punctuation (`n/a` → `n / a`), so punctuated placeholders split into pieces.

Still open: placeholders in the test data are generated (unseen concepts, but the same generator), so a set of real
labelled placeholders would be a better yardstick; and a detector for numeric sentinels.
