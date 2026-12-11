"""Recall of the split detector (trained on the train tables only) on large columns, which the test tables barely have
(8 test columns above 3,000 distinct values, none above 10,000).

Large columns are made from the test tables only: the test columns of one (language, class, column name) are merged
across websites ("single language", up to ~17,000 distinct values), and of one (class, column name) across languages
("multilingual", like a catalogue in four languages). Values labelled as placeholders are dropped first. Each merged
column is cut to nested sizes (1,000, 3,000, 10,000, ... distinct values: the same shuffled order, so a smaller size
is a prefix of a larger one and only the size changes), and every size gets the same trials. A trial injects 5
placeholders of the test side of placeholders_split.tsv (concepts never used in training; 80% in the column's language,
20% English; any language for multilingual columns) at three frequencies: 2 rare (1-2 rows), 2 medium (0.1% of the
rows, at least 3) and 1 frequent (1% of the rows, at least 5). Columns are scored by a detector service (the Rust
service, int8) that must run the split detector, NOT the final one, which was trained on these tables.

  docker create --name detector-split -p 127.0.0.1:8096:8095 \
      -e DETECTOR_JSON=/detector/detector-qwen4b-knots-nlfrdeen/detector.json cleanroom-detector:latest
  docker cp models/detector-qwen4b-knots-nlfrdeen detector-split:/detector/ && docker start detector-split
  python3 large_columns.py                      # -> results/large-columns.json
  python3 large_columns.py --url http://localhost:8096 --trials 8 --seed 0
"""
import argparse
import collections
import csv
import json
import time
import urllib.request
from pathlib import Path

import numpy as np

HERE = Path(__file__).resolve().parent
BUILD = HERE / "data" / "build"
PLACEHOLDER = ("injected", "native")
KS = (5, 20, 50, 100, 200, 500)


def score(url, columns):
    body = json.dumps({"columns": [{"values": v, "counts": c} for v, c in columns]}).encode()
    req = urllib.request.Request(f"{url}/score", body, {"Content-Type": "application/json"})
    with urllib.request.urlopen(req, timeout=600) as response:
        return [np.asarray(c["scores"]) for c in json.load(response)["columns"]]


def check_split_detector(url):
    """the service must reproduce the split detector's saved scores on a held-out column"""
    saved = {}
    with open(HERE / "results" / "scores-rust-nlfrdeen-int8.jsonl") as f:
        for line in f:
            r = json.loads(line)
            saved[r["id"]] = np.asarray(r["scores"])
            if len(saved) == 20:
                break
    with open(BUILD / "test_columns.jsonl") as f:
        for line in f:
            c = json.loads(line)
            if c["id"] in saved:
                got = score(url, [(c["values"], c["counts"])])[0]
                if not np.allclose(got, saved[c["id"]], atol=1e-3):
                    raise SystemExit(f"{url} does not reproduce the split detector's scores on {c['id']}: "
                                     "is it running the final detector?")
                return


def merged_columns(min_distinct):
    """{(kind, name): Counter(value -> rows)} of the test tables, placeholders dropped, with their language(s)"""
    single, multi = collections.defaultdict(collections.Counter), collections.defaultdict(collections.Counter)
    with open(BUILD / "test_columns.jsonl") as f:
        for line in f:
            c = json.loads(line)
            _, lang, _, cls, _, col = c["id"].split("/", 5)
            for v, n in zip(c["values"], c["counts"]):
                if c["labels"].get(v) not in PLACEHOLDER:
                    single[lang, cls, col][v] += n
                    multi["all", cls, col][v] += n
    out = {}
    for groups, kind in ((single, "single language"), (multi, "multilingual")):
        for key, counter in groups.items():
            if len(counter) >= min_distinct:
                out[kind, "/".join(key)] = (key[0], counter)
    return out


def test_placeholders():
    """{language: [spellings]} of the test side (never used in training)"""
    by_lang = collections.defaultdict(list)
    with open(BUILD / "placeholders_split.tsv", encoding="utf-8", newline="") as f:
        for row in csv.DictReader(f, delimiter="\t"):
            if row["side"] == "test" and row["value"].strip():
                for lang in row["langs"].split("|"):
                    by_lang[lang.strip()].append(row["value"])
    return by_lang


def pick_placeholders(rng, by_lang, lang, taken):
    pool_all = sorted({v for vs in by_lang.values() for v in vs})
    chosen = []
    while len(chosen) < 5:
        if lang == "all":
            pool = pool_all
        else:
            pool = by_lang[lang] if rng.random() < 0.8 else by_lang["en"]
        v = pool[rng.integers(len(pool))]
        if v.lower() not in taken and v.lower() not in {c.lower() for c in chosen}:
            chosen.append(v)
    return chosen


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("--url", default="http://localhost:8096", help="detector service running the SPLIT detector")
    parser.add_argument("--trials", type=int, default=8, help="trials (5 placeholders each) per column and size")
    parser.add_argument("--min-distinct", type=int, default=10_000, help="merged columns at least this large")
    parser.add_argument("--max-columns", type=int, default=6, help="largest merged columns per kind")
    parser.add_argument("--seed", type=int, default=0)
    parser.add_argument("--name", default="", help="results/large-columns[-<name>].json")
    parser.add_argument("--skip-check", action="store_true",
                        help="do not check that the service reproduces the linear split detector's saved scores "
                             "(for another split detector, e.g. one with size knots)")
    args = parser.parse_args()

    if not args.skip_check:
        check_split_detector(args.url)
    by_lang = test_placeholders()
    merged = merged_columns(args.min_distinct)
    chosen = {}
    for kind in ("single language", "multilingual"):
        largest = sorted((k for k in merged if k[0] == kind), key=lambda k: -len(merged[k][1]))[:args.max_columns]
        chosen.update({k: merged[k] for k in largest})
    print(f"{len(chosen)} merged columns; test placeholders: "
          + ", ".join(f"{lang} {len(v)}" for lang, v in sorted(by_lang.items())))

    rng = np.random.default_rng(args.seed)
    records = []  # (kind, column, size, tier, rank, rank / size)
    started = time.perf_counter()
    for (kind, name), (lang, counter) in chosen.items():
        values = list(counter)
        order = rng.permutation(len(values))
        sizes = [s for s in (1_000, 3_000, 10_000, 30_000, 100_000) if s < len(values)] + [len(values)]
        trials = []
        taken = {v.lower() for v in values}
        for _ in range(args.trials):
            phs = pick_placeholders(rng, by_lang, lang, taken)
            trials.append((phs, [int(rng.integers(1, 3)), int(rng.integers(1, 3)), None, None, None]))
        for size in sizes:
            base = [values[i] for i in order[:size]]
            base_counts = [counter[v] for v in base]
            rows = sum(base_counts)
            batch, meta = [], []
            for phs, rare in trials:
                counts = rare[:2] + [max(3, round(rows * 0.001))] * 2 + [max(5, round(rows * 0.01))]
                batch.append((base + phs, base_counts + counts))
                meta.append(phs)
            for phs, scores in zip(meta, score(args.url, batch)):
                order_desc = np.argsort(-scores, kind="stable")
                rank = np.empty(len(scores), int)
                rank[order_desc] = np.arange(1, len(scores) + 1)
                for j, tier in enumerate(("rare", "rare", "medium", "medium", "frequent")):
                    r = int(rank[size + j])
                    records.append((kind, name, size, tier, r, r / (size + 5), phs[j]))
            print(f"  {kind:15} {name:32} {size:>7,} distinct: scored {len(batch)} trials "
                  f"({time.perf_counter() - started:.0f}s)", flush=True)

    def bucket(size):
        return "1k" if size <= 1_000 else "3k" if size <= 3_000 else "10k" if size <= 10_000 else \
            "10k-30k" if size <= 30_000 else "30k+"

    print(f"\nrecall@k of injected test-side placeholders ({len(records):,} placeholders), split detector")
    head = f"{'':28} {'n':>5} " + " ".join(f"{'R@' + str(k):>6}" for k in KS) + f" {'R@1%':>6} {'R@max(50,1%)':>13}"
    summary = {}
    for kind in ("single language", "multilingual"):
        print(f"\n{kind}\n{head}")
        for b in ("1k", "3k", "10k", "10k-30k", "30k+"):
            sel = [r for r in records if r[0] == kind and bucket(r[2]) == b]
            if not sel:
                continue
            ranks = np.array([r[4] for r in sel])
            sizes = np.array([r[2] + 5 for r in sel])
            r1 = np.mean(ranks <= np.maximum(1, np.ceil(sizes * 0.01)))
            rdyn = np.mean(ranks <= np.maximum(50, np.ceil(sizes * 0.01)))
            print(f"  size {b:22} {len(sel):>5} " + " ".join(f"{np.mean(ranks <= k):6.1%}" for k in KS)
                  + f" {r1:6.1%} {rdyn:13.1%}")
            summary[f"{kind} | {b}"] = {"placeholders": len(sel), **{f"recall@{k}": float(np.mean(ranks <= k)) for k in KS},
                                       "recall@1%": float(r1), "recall@max(50,1%)": float(rdyn)}
        for tier in ("rare", "medium", "frequent"):
            sel = [r for r in records if r[0] == kind and r[3] == tier and r[2] >= 10_000]
            if sel:
                ranks = np.array([r[4] for r in sel])
                print(f"  >=10k, {tier:20} {len(sel):>5} " + " ".join(f"{np.mean(ranks <= k):6.1%}" for k in KS))

    worst = sorted((r for r in records if r[2] >= 10_000), key=lambda r: -r[5])[:15]
    print("\nworst ranks at >= 10k distinct (rank / column size):")
    for kind, name, size, tier, r, frac, v in worst:
        print(f"  {r:>6,} / {size + 5:>7,} ({frac:5.1%})  {tier:8} {v!r:32} {name}")

    out = HERE / "results" / f"large-columns{'-' + args.name if args.name else ''}.json"
    out.write_text(json.dumps({"detector": "split (train tables only)", "trials": args.trials, "seed": args.seed,
                               "columns": {f"{k[0]} | {k[1]}": len(v[1]) for k, v in chosen.items()},
                               "summary": summary}, indent=1))
    print(f"\nwritten to {out} ({time.perf_counter() - started:.0f}s)")


if __name__ == "__main__":
    main()
