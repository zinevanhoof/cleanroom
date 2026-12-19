"""Would fuzzy matching of marker keys help the worker's known-marker rule (DisguisedNullsCandidateFinder)? An experiment only.

Keys as the worker's marker_key (export_markers.key). Three questions:
  1. What does normalising alone catch? List = only the "base" spellings of placeholders_generated_all.tsv; how many of
     the separator / wrapper / accents / punct / abbrev variants have exactly the key of a base spelling.
  2. What does fuzzy matching add? List = every spelling except the 1,676 "typo" variants; how many typos match
     exactly, and how many within an edit distance (Levenshtein; also Damerau, which counts a swap of two neighbouring
     letters as one edit), for several minimum key lengths.
  3. What does it cost? List = every spelling (as the worker has it); how many real values of the research corpus's
     test columns (values not labelled as placeholders) match exactly or only fuzzily, how many columns get at least
     one fuzzy-only candidate, examples, and the time per column.

  python3 fuzzy_markers.py
"""
import collections
import csv
import json
import random
import time
from pathlib import Path

import numpy as np
from rapidfuzz.distance import DamerauLevenshtein, Levenshtein
from rapidfuzz.process import cdist

from export_markers import SHORT_KEYS, key

HERE = Path(__file__).resolve().parent
PLACEHOLDER = ("injected", "native")
SETTINGS = [  # (scorer name, scorer, max distance, min key length)
    ("levenshtein", Levenshtein.distance, 1, 5), ("levenshtein", Levenshtein.distance, 1, 6),
    ("levenshtein", Levenshtein.distance, 1, 8), ("damerau", DamerauLevenshtein.distance, 1, 6),
    ("levenshtein", Levenshtein.distance, 2, 8), ("levenshtein", Levenshtein.distance, 2, 10),
]


def usable(k):
    return bool(k) and (len(k) >= 3 or k in SHORT_KEYS)


def fuzzy_hits(values, markers, scorer, max_distance, min_length):
    """indexes of values within max_distance of some marker key, both at least min_length long"""
    markers = [m for m in markers if len(m) >= min_length]
    candidates = [i for i, v in enumerate(values) if len(v) >= min_length]
    hits = set()
    for start in range(0, len(candidates), 20000):
        chunk = candidates[start:start + 20000]
        d = cdist([values[i] for i in chunk], markers, scorer=scorer, score_cutoff=max_distance,
                  dtype=np.uint8, workers=-1)
        for row in np.where((d <= max_distance).any(axis=1))[0]:
            hits.add(chunk[row])
    return hits


def main():
    rows = []
    with open(HERE / "placeholders_generated_all.tsv", encoding="utf-8", newline="") as f:
        rows = [r for r in csv.DictReader(f, delimiter="\t") if r["value"].strip()]

    print("1. normalising alone (list = base spellings only)")
    base = {key(r["value"]) for r in rows if r["variant_kind"] == "base" and usable(key(r["value"]))}
    for kind in ("separator", "wrapper", "accents", "punct", "abbrev", "translit", "typo"):
        ks = [key(r["value"]) for r in rows if r["variant_kind"] == kind]
        print(f"   {kind:10} {len(ks):>5} variants: {np.mean([k in base for k in ks]):6.1%} have a base spelling's key")

    print("\n2. what fuzzy matching adds (list = every spelling except the typos)")
    no_typos = sorted({key(r["value"]) for r in rows if r["variant_kind"] != "typo" and usable(key(r["value"]))})
    typos = [key(r["value"]) for r in rows if r["variant_kind"] == "typo"]
    exact = {i for i, k in enumerate(typos) if k in set(no_typos)}
    print(f"   {len(typos):,} typos; exact key match: {len(exact) / len(typos):.1%}")
    for name, scorer, dist, min_len in SETTINGS:
        hits = fuzzy_hits(typos, no_typos, scorer, dist, min_len) | exact
        print(f"   {name:11} <= {dist}, keys >= {min_len:>2} chars: {len(hits) / len(typos):6.1%} caught")

    print("\n3. what it costs: real values of the test columns (list = every spelling)")
    markers = sorted({key(r["value"]) for r in rows if usable(key(r["value"]))})
    with open(HERE / "data" / "build" / "placeholders_split.tsv", encoding="utf-8", newline="") as f:
        markers = sorted(set(markers) | {key(r["value"]) for r in csv.DictReader(f, delimiter="\t")
                                         if r["value"].strip() and usable(key(r["value"]))})
    marker_set = set(markers)
    values, column_of = [], []
    columns = 0
    with open(HERE / "data" / "build" / "test_columns.jsonl") as f:
        for line in f:
            c = json.loads(line)
            columns += 1
            for v in c["values"]:
                if c["labels"].get(v) not in PLACEHOLDER and len(v) <= 60:
                    values.append(key(v))
                    column_of.append(c["id"])
    exact = {i for i, k in enumerate(values) if k in marker_set}
    print(f"   {len(values):,} real distinct values in {columns:,} columns (values over 60 characters skipped)")
    print(f"   exact key match (today): {len(exact):,} values ({len(exact) / len(values):.3%}), "
          f"in {len({column_of[i] for i in exact}):,} columns")
    rng = random.Random(0)
    for name, scorer, dist, min_len in SETTINGS:
        started = time.perf_counter()
        hits = fuzzy_hits(values, markers, scorer, dist, min_len) - exact
        took = time.perf_counter() - started
        cols = collections.Counter(column_of[i] for i in hits)
        examples = rng.sample(sorted(hits), min(8, len(hits)))
        print(f"   {name:11} <= {dist}, keys >= {min_len:>2}: +{len(hits):,} fuzzy-only values ({len(hits) / len(values):.3%}), "
              f"in {len(cols):,} of {columns:,} columns (max {max(cols.values(), default=0)} in one); {took:.0f}s for all")
        print(f"      e.g. {[values[i] for i in examples]}")

    big = max(collections.Counter(column_of).items(), key=lambda kv: kv[1])
    vals = [values[i] for i, c in enumerate(column_of) if c == big[0]]
    started = time.perf_counter()
    fuzzy_hits(vals, markers, Levenshtein.distance, 1, 6)
    print(f"\n   speed: the largest test column ({len(vals):,} values) against {len(markers):,} keys, Levenshtein <= 1: "
          f"{(time.perf_counter() - started) * 1000:.0f} ms")


if __name__ == "__main__":
    main()
