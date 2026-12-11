"""Run a saved detector (evaluate.py's detector.json) on table columns, without training. This is the reference for
the Rust version in rust-detector/: both read the same columns file and the same detector.json, and write the same
scores file, so the two can be compared value by value.

The pipeline is rebuilt here from detector.json alone (it does not import evaluate.py's pipeline code), which also
checks that the JSON holds everything needed: static models, classifier weights, signal settings, combination weights.

  python3 detect.py export     # test columns -> data/build/test_columns.jsonl (distinct values, counts, labels)
  python3 detect.py score      # -> results/scores-python.jsonl, with timings and recall/AP
  python3 detect.py score --detector models/detector-qwen4b-final-nlfrdeen/detector.json --out results/scores-final.jsonl
  python3 detect.py compare results/scores-python.jsonl results/scores-rust.jsonl
"""
import argparse
import json
import math
import sys
import time
from pathlib import Path

import numpy as np
import regex

HERE = Path(__file__).resolve().parent
COLUMNS = HERE / "data" / "build" / "test_columns.jsonl"
DETECTOR = HERE / "models" / "detector-qwen4b-knots-nlfrdeen" / "detector.json"


# ---- the pipeline, from detector.json -----------------------------------------------------------------------------

def zscore(x):
    return (x - x.mean()) / (x.std() or 1.0)


# whitespace, Unicode punctuation and ASCII that is not a letter or digit; emoji and other symbols do not count
# (the same expression as in rust-detector/src/main.rs)
PUNCTUATION = regex.compile(r"(?V1)[\s\p{P}[\x00-\x7F--[0-9A-Za-z]]]+")


def punctuation_only(value):
    """only punctuation and typing characters (. - ? * / _ # ~ + = | ...): no letters, digits or emoji"""
    return bool(value.strip()) and PUNCTUATION.fullmatch(value) is not None


def symbol_mode(detector):
    if "symbol_mode" in detector["combination"]:
        return detector["combination"]["symbol_mode"]
    text = detector["combination"].get("symbol", "")
    return "relative" if "share" in text else "plain" if "no letter or digit" in text else "off"


def knot_weights(n, knots):
    """the weight of each size knot for a column of n distinct values (as evaluate.py's knot_weights)"""
    x, logs = math.log10(max(n, 1)), [math.log10(k) for k in knots]
    w = np.zeros(len(logs))
    if x <= logs[0]:
        w[0] = 1.0
    elif x >= logs[-1]:
        w[-1] = 1.0
    else:
        j = int(np.searchsorted(logs, x))
        t = (x - logs[j - 1]) / (logs[j] - logs[j - 1])
        w[j - 1], w[j] = 1.0 - t, t
    return w


def isolation(v, first, settings):
    k = min(settings["neighbours"], len(v) - 1)
    if k < 1:
        return np.zeros(len(v), dtype=np.float32)
    rows = np.arange(len(v)) if len(v) <= settings["two_stage_above"] else np.argsort(-first)[:settings["candidates"]]
    out = np.full(len(v), np.nan, dtype=np.float32)
    for start in range(0, len(rows), 2048):
        idx = rows[start:start + 2048]
        sims = v[idx] @ v.T
        sims[np.arange(len(idx)), idx] = -np.inf
        out[idx] = 1 - np.partition(sims, -k, axis=1)[:, -k:].mean(1)
    out[np.isnan(out)] = np.nanmedian(out)
    return out


class Detector:
    def __init__(self, path):
        from model2vec import StaticModel
        self.spec = json.loads(Path(path).read_text())
        # a relative model path is relative to the folder of detector.json
        self.models = [StaticModel.from_pretrained(str(Path(path).parent / m)) for m in self.spec["embedding"]["models"]]
        self.coef = np.array(self.spec["classifier"]["coef"], dtype=np.float64)
        self.intercept = self.spec["classifier"]["intercept"]
        self.inputs = self.spec["combination"]["inputs"]
        self.comb_coef = np.array(self.spec["combination"]["coef"], dtype=np.float64)
        self.comb_intercept = self.spec["combination"]["intercept"]
        self.symbol_mode = symbol_mode(self.spec)

    def embed(self, values):
        lowered = [v.lower() for v in values]
        vectors = [m.encode(lowered, normalize=True, batch_size=4096) for m in self.models]
        return vectors[0] if len(vectors) == 1 else np.concatenate(vectors, axis=1) / math.sqrt(len(vectors))

    def score(self, values, counts, v):
        """one score per distinct value (higher = more likely a placeholder)"""
        counts = np.asarray(counts, dtype=np.float64)
        clf = v @ self.coef + self.intercept
        z = {"z_classifier": zscore(clf), "z_isolation": zscore(isolation(v, clf, self.spec["signals"]["isolation"])),
             "z_log_count": zscore(np.log(counts))}
        knots = self.spec["signals"].get("size_knots")
        if knots:  # piecewise linear in log10(distinct values) between the knots, flat outside them
            weights = knot_weights(len(values), knots)
            z = {**{f"{name}@{k}": z[name] * w for k, w in zip(knots, weights) for name in z},
                 **{name: z[name] for name in z}}
        else:
            size = math.log10(len(values)) - 2
            for name in list(z):
                z[f"{name}*size"] = z[name] * size
        if self.symbol_mode == "relative":
            flags = np.array([punctuation_only(x) for x in values], dtype=np.float64)
            z["symbol"] = flags * (1 - (flags * counts).sum() / counts.sum())
        elif self.symbol_mode == "plain":
            z["symbol"] = np.array([not any(ch.isalnum() for ch in x) for x in values], dtype=np.float64)
        x = np.stack([z[name] for name in self.inputs], axis=1)
        return x @ self.comb_coef + self.comb_intercept


# ---- columns, scores, metrics -------------------------------------------------------------------------------------

def read_jsonl(path):
    with open(path, encoding="utf-8") as f:
        return [json.loads(line) for line in f]


def metrics(columns, scores):
    """mean recall@5, recall@20 and AP over the columns with placeholders"""
    out = []
    for c in columns:
        nulls = [v for v in c["values"] if c["labels"].get(v) in ("injected", "native")]
        if not nulls:
            continue
        order = np.argsort(-np.asarray(scores[c["id"]]), kind="stable")
        rank = {c["values"][i]: r + 1 for r, i in enumerate(order)}
        ranks = sorted(rank[v] for v in nulls)
        out.append((np.mean([r <= 5 for r in ranks]), np.mean([r <= 20 for r in ranks]),
                    np.mean([(i + 1) / r for i, r in enumerate(ranks)])))
    return np.mean(out, axis=0), len(out)


def export(args):
    sys.path.insert(0, str(HERE))
    from evaluate import load_columns
    test = [c for c in load_columns() if c["split"] == "test"]
    with open(args.columns, "w", encoding="utf-8") as f:
        for c in test:
            f.write(json.dumps({"id": c["id"], "values": c["values"], "counts": c["counts"].astype(int).tolist(),
                                "labels": c["labels"]}, ensure_ascii=False) + "\n")
    print(f"{len(test):,} test columns, {sum(len(c['values']) for c in test):,} distinct values -> {args.columns}")


def score(args):
    started = time.perf_counter()
    detector = Detector(args.detector)
    loaded = time.perf_counter()
    columns = read_jsonl(args.columns)
    read = time.perf_counter()
    vectors = [detector.embed(c["values"]) for c in columns]
    embedded = time.perf_counter()
    scores = {c["id"]: detector.score(c["values"], c["counts"], v) for c, v in zip(columns, vectors)}
    scored = time.perf_counter()
    with open(args.out, "w", encoding="utf-8") as f:
        for c in columns:
            f.write(json.dumps({"id": c["id"], "scores": scores[c["id"]].tolist()}) + "\n")
    n = sum(len(c["values"]) for c in columns)
    (r5, r20, ap), with_nulls = metrics(columns, scores)
    print(f"python: {len(columns):,} columns, {n:,} values")
    print(f"  load model {loaded - started:6.2f}s | embed {embedded - read:6.2f}s ({n / (embedded - read):,.0f} values/s) "
          f"| pipeline {scored - embedded:6.2f}s | embed + pipeline {scored - read:6.2f}s")
    print(f"  {with_nulls} columns with placeholders: recall@5 {r5:.1%}, recall@20 {r20:.1%}, AP {ap:.3f} -> {args.out}")


def compare(args):
    columns = {c["id"]: c for c in read_jsonl(args.columns)}
    a = {r["id"]: np.asarray(r["scores"]) for r in read_jsonl(args.first)}
    b = {r["id"]: np.asarray(r["scores"]) for r in read_jsonl(args.second)}
    diffs = np.concatenate([np.abs(a[k] - b[k]) for k in a])
    same_top20 = np.mean([set(np.argsort(-a[k], kind="stable")[:20]) == set(np.argsort(-b[k], kind="stable")[:20])
                          for k in a])
    print(f"{len(a):,} columns, {len(diffs):,} values: score difference max {diffs.max():.2e}, mean {diffs.mean():.2e}; "
          f"values differing by > 1e-3: {(diffs > 1e-3).sum():,}; columns with the same top 20: {same_top20:.1%}")
    for name, s in ((args.first, a), (args.second, b)):
        (r5, r20, ap), n = metrics(list(columns.values()), s)
        print(f"  {Path(name).name:22} recall@5 {r5:.1%}  recall@20 {r20:.1%}  AP {ap:.3f}  ({n} columns)")
    worst = sorted(a, key=lambda k: -np.abs(a[k] - b[k]).max())[:3]
    for k in worst:
        i = int(np.argmax(np.abs(a[k] - b[k])))
        print(f"  largest difference in {k}: value {columns[k]['values'][i][:40]!r} {a[k][i]:+.4f} vs {b[k][i]:+.4f}")


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    sub = parser.add_subparsers(dest="command", required=True)
    p = sub.add_parser("export")
    p.add_argument("--columns", default=str(COLUMNS))
    p = sub.add_parser("score")
    p.add_argument("--detector", default=str(DETECTOR))
    p.add_argument("--columns", default=str(COLUMNS))
    p.add_argument("--out", default=str(HERE / "results" / "scores-python.jsonl"))
    p = sub.add_parser("compare")
    p.add_argument("first")
    p.add_argument("second")
    p.add_argument("--columns", default=str(COLUMNS))
    args = parser.parse_args()
    {"export": export, "score": score, "compare": compare}[args.command](args)


if __name__ == "__main__":
    main()
