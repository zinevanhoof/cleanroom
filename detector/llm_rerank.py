"""Rerank the static detector's top candidates per column with the local LLM (an OpenAI-compatible server such as
llama-server, see "LLM use" in the repository's README.md) and compare with the static ranking.

Candidates and their static order come from the SPLIT detector's saved scores on the test tables
(results/scores-rust-nlfrdeen-int8.jsonl: trained on the train tables only). The LLM gets what the worker's DisguisedNullsJudge
gives it, with its system prompt word for word: the column name, type, row count, its 10 most common value shapes with
examples, and the candidates with their count and shape. Only the last paragraph differs: instead of a verdict and
reason per candidate it lists the candidates that are placeholders (far fewer output tokens), and the JSON schema only
allows candidate values (an enum), so nothing is misspelled or invented.

Ranking: the listed candidates first, then the other candidates, then the rest of the column, each in static order.
Also reported: precision and recall of the LLM's list against the labels (unlabelled placeholders in the data count
as wrong, so precision is a lower bound).

  python3 llm_rerank.py --sample 200 --k 30
  python3 llm_rerank.py --column test/nl/wdc/JobPosting/bouwbuddy.nl.csv/title
"""
import argparse
import collections
import json
import random
import re
import time
import urllib.request
from pathlib import Path

import numpy as np

HERE = Path(__file__).resolve().parent
COLUMNS = HERE / "data" / "build" / "test_columns.jsonl"
SCORES = HERE / "results" / "scores-rust-nlfrdeen-int8.jsonl"
PLACEHOLDER = ("injected", "native")
MAX_CHARS = 200

# backend/cleanroom-app/.../scan/disguisednulls/DisguisedNullsJudge.java, word for word except the last paragraph
SYSTEM = """You review one column of a tabular dataset. Some cells hold a placeholder that means "no value" instead of \
a real value: for example n/a, -, ?, none, unknown, onbekend, 0000-00-00, or a sentinel number such as 999 \
or -1 in a column where it cannot be a real measurement.

You get the column's name, type and row count, its most common value shapes, and candidate values. A shape \
is the value with every upper-case letter written as A, every other letter as a and every digit as 9; \
other characters are kept. A value whose shape differs from the column's usual shapes and that carries no \
information is likely a placeholder. Real categories, codes, names and numbers are not placeholders, even \
when they are rare or short.

List every candidate that is a placeholder, copied exactly as given, most certain first. List no real values; \
an empty list is fine."""


def shape(value):
    return re.sub(r"[^\W\d_]", lambda m: "A" if m.group().isupper() else "a", re.sub(r"\d", "9", value))


def question(column, top):
    values, counts = column["values"], column["counts"]
    by_shape = collections.defaultdict(lambda: [0, []])
    for v, n in sorted(zip(values, counts), key=lambda x: -x[1]):
        entry = by_shape[shape(v)[:MAX_CHARS]]
        entry[0] += n
        if len(entry[1]) < 3:
            entry[1].append(v[:MAX_CHARS])
    shapes = sorted(by_shape.items(), key=lambda kv: -kv[1][0])[:10]
    return {"column": column["id"].rsplit("/", 1)[1], "type": "VARCHAR", "rows": int(sum(counts)),
            "commonShapes": [{"shape": s, "count": int(n), "examples": ex} for s, (n, ex) in shapes],
            "candidates": [{"value": values[i][:MAX_CHARS], "count": int(counts[i]), "shape": shape(values[i])[:MAX_CHARS]}
                           for i in top]}


def ask(url, q):
    allowed = sorted({c["value"] for c in q["candidates"]})
    body = {
        "temperature": 0, "max_tokens": 1024,
        "chat_template_kwargs": {"enable_thinking": False},
        "response_format": {"type": "json_schema", "json_schema": {"name": "placeholders", "strict": True, "schema": {
            "type": "object", "required": ["placeholders"], "additionalProperties": False,
            "properties": {"placeholders": {"type": "array", "items": {"enum": allowed}}}}}},
        "messages": [{"role": "system", "content": SYSTEM},
                     {"role": "user", "content": json.dumps(q, ensure_ascii=False)}],
    }
    req = urllib.request.Request(f"{url}/chat/completions", json.dumps(body).encode(),
                                 {"Content-Type": "application/json"})
    with urllib.request.urlopen(req, timeout=600) as r:
        answer = json.load(r)
    listed = json.loads(answer["choices"][0]["message"]["content"])["placeholders"]
    return list(dict.fromkeys(listed)), answer.get("usage", {})


def ranks(scores):
    order = np.argsort(-np.asarray(scores), kind="stable")
    r = np.empty(len(order), int)
    r[order] = np.arange(1, len(order) + 1)
    return r


def average_precision(rank, positive):
    hits = np.sort(rank[positive])
    return float(np.mean(np.arange(1, len(hits) + 1) / hits)) if len(hits) else float("nan")


def rerank_column(url, column, static, k):
    static_rank = ranks(static)
    top = [int(i) for i in np.argsort(-np.asarray(static), kind="stable")[:k]]
    q = question(column, top)
    listed, usage = ask(url, q)
    picked = {v for v in listed}
    first = [i for i in top if column["values"][i][:MAX_CHARS] in picked]
    rest = [i for i in top if column["values"][i][:MAX_CHARS] not in picked]
    new_rank = static_rank.copy()
    for pos, i in enumerate(first + rest, 1):
        new_rank[i] = pos
    return static_rank, new_rank, top, first, usage


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("--url", default="http://localhost:8090/v1")
    parser.add_argument("--k", type=int, default=30)
    parser.add_argument("--sample", type=int, default=200)
    parser.add_argument("--seed", type=int, default=0, help="the same seed picks the same columns as rerank.py")
    parser.add_argument("--column", help="show one test column")
    args = parser.parse_args()

    saved = {}
    with open(SCORES) as f:
        for line in f:
            r = json.loads(line)
            saved[r["id"]] = np.asarray(r["scores"])
    columns = {}
    with open(COLUMNS) as f:
        for line in f:
            c = json.loads(line)
            if args.column is None or c["id"] == args.column:
                columns[c["id"]] = c

    if args.column:
        c = columns[args.column]
        s_rank, r_rank, top, first, usage = rerank_column(args.url, c, saved[args.column], args.k)
        print(f"{args.column}: LLM listed {len(first)} of the top {args.k} ({usage})")
        for i in sorted(top, key=lambda i: r_rank[i]):
            mark = "  <-- labelled placeholder" if c["labels"].get(c["values"][i]) in PLACEHOLDER else ""
            print(f"  static {s_rank[i]:>3}  llm {r_rank[i]:>3}  {'LISTED' if i in first else '      '}  {c['values'][i][:70]!r}{mark}")
        return

    ids = [i for i, c in columns.items() if i in saved and any(x in PLACEHOLDER for x in c["labels"].values())]
    random.Random(args.seed).shuffle(ids)
    ids = ids[:args.sample]
    ks = (1, 3, 5, 10, 20)
    rec = {"static": {k: [] for k in ks}, "llm": {k: [] for k in ks}}
    ap = {"static": [], "llm": []}
    tp = fp = fn_in_top = 0
    tokens = collections.Counter()
    started = time.perf_counter()
    for n, cid in enumerate(ids, 1):
        c = columns[cid]
        s_rank, r_rank, top, first, usage = rerank_column(args.url, c, saved[cid], args.k)
        tokens.update({k: v for k, v in usage.items() if isinstance(v, int)})
        pos = np.array([c["labels"].get(v) in PLACEHOLDER for v in c["values"]])
        for name, r in (("static", s_rank), ("llm", r_rank)):
            for k in ks:
                rec[name][k].append(np.mean(r[pos] <= k))
            ap[name].append(average_precision(r, pos))
        listed = set(first)
        tp += sum(pos[i] for i in listed)
        fp += sum(not pos[i] for i in listed)
        fn_in_top += sum(pos[i] for i in top if i not in listed)
        if n % 10 == 0:
            el = time.perf_counter() - started
            print(f"  {n}/{len(ids)} columns ({el:.0f}s, {el / n:.1f}s per column)", flush=True)
    el = time.perf_counter() - started
    print(f"\n{len(ids)} test columns with placeholders, top {args.k} reranked by the LLM ({el / len(ids):.1f}s per column, "
          f"{tokens['prompt_tokens'] / len(ids):.0f} prompt + {tokens['completion_tokens'] / len(ids):.0f} answer tokens)")
    print(f"{'':8}" + "".join(f"{'R@' + str(k):>8}" for k in ks) + f"{'AP':>8}")
    for name in ("static", "llm"):
        print(f"{name:8}" + "".join(f"{np.mean(rec[name][k]):8.1%}" for k in ks) + f"{np.nanmean(ap[name]):8.3f}")
    d = np.array(ap["llm"]) - np.array(ap["static"])
    rng = np.random.default_rng(0)
    boot = [np.nanmean(d[rng.integers(0, len(d), len(d))]) for _ in range(2000)]
    print(f"AP difference {np.nanmean(d):+.3f} (95% bootstrap {np.percentile(boot, 2.5):+.3f} .. {np.percentile(boot, 97.5):+.3f}); "
          f"better in {np.sum(d > 1e-9)}, worse in {np.sum(d < -1e-9)} columns")
    print(f"LLM list vs labels (top-{args.k} candidates): precision {tp / max(1, tp + fp):.1%} ({tp} of {tp + fp} listed), "
          f"recall {tp / max(1, tp + fn_in_top):.1%} of the labelled placeholders in the top {args.k}")
    out = HERE / "results" / f"llm-rerank-k{args.k}-n{len(ids)}.json"
    out.write_text(json.dumps({"k": args.k, "columns": len(ids), "static_AP": float(np.nanmean(ap["static"])),
                               "llm_AP": float(np.nanmean(ap["llm"])),
                               "recall": {n: {k: float(np.mean(v[k])) for k in ks} for n, v in rec.items()},
                               "precision": tp / max(1, tp + fp), "recall_in_top": tp / max(1, tp + fn_in_top),
                               "seconds_per_column": el / len(ids)}, indent=1))
    print(f"written to {out}")


if __name__ == "__main__":
    main()
