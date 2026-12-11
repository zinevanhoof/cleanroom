"""Evaluate static models on the built corpus (build_corpus.py): Potion (baseline), the Tokenlearn model, and both side
by side, each in the same detection pipeline, trained on the train tables and scored on the test tables.

The pipeline (from the earlier Potion research, summed up in README.md), per model:
  classifier   logistic regression (C=0.3, balanced classes) on the model's vectors of lower-cased values:
               placeholders = the train tables' injected and native placeholders, real values = a sample of the train
               tables' other distinct values (ambiguous values are left out)
  per column   three signals per distinct value, each as a z-score within the column: the classifier's score, how
               isolated the value is from its 10 nearest neighbours in the column (for columns above 5,000 values only
               the classifier's top 2,000 are compared), and log frequency, each split over size knots (100, 1k, 3k,
               10k, 30k distinct values: linear in log10(size) between the two nearest knots, flat outside them, so
               no weight is extrapolated; --size-mode linear: each signal and each signal times log10(size) - 2, as
               before, whose classifier weight turned negative above ~4k values); and a symbol input. A knot at 10
               scored higher on the test tables but ranked frequent placeholders in small category columns
               ("onbekend" in 25% of a status column) below rare real values, an artefact of injection giving small
               columns mostly rare placeholders, so it is not a default. Static vectors of lone punctuation look like real
               text (one row serves "." on its own and "." inside a sentence), so this input does not use them:
                 relative (default)  1 for a value of only punctuation and typing characters (". - ? * / _ # ~ +"),
                                     not emoji, times (1 - the share of the column's filled cells that are such
                                     values): full strength for a lone "-", fading in a column of "*" .. "*****"
                 plain               1 when the value has no letter or digit (emoji too), else 0
                 off                 no symbol input (--symbol-signal)
               After training, four small fixed columns show how symbols rank (star ratings, emoji, a lone "-").
  combination  logistic regression on those inputs, learned on the train columns. Cross-fitted: train websites are split
               in two folds, and a column's signals come from a classifier trained on the other fold, so the weights see
               the classifier as it behaves on placeholders it has not learned. The test tables are then scored with a
               classifier trained on all train tables. The combination also learns from large merged columns
               (large_train_columns: train columns merged over websites per fold, 3k-60k distinct values, with
               injected placeholders of their own fold in 1 row up to 2% of the rows), which the tables barely have;
               large_columns.py measures the same on merged test columns.
"Side by side" appends the two models' vectors (each scaled by 1/sqrt(2), so a value's vector still has length 1).

Scored: every test column with at least one placeholder; ambiguous values are taken out of the column first. Test
placeholders are injected spellings of concepts never used in train (the honest number for new placeholders) and the
placeholders already in the data (they can be spellings that also occur in train tables, like "onbekend"); they are
reported apart. Metrics per column, averaged: recall@5, recall@20 (share of the column's placeholders ranked in its top
5 / 20 values) and AP (average precision); per group (label, language, column type, class, size) per placeholder. Every
model also gets a "classifier only" row (ranking by the classifier's score alone). At the end: paired bootstrap
intervals (over test columns) for the AP difference with Potion.

  python3 evaluate.py                                        # potion, new (models/potion-qwen4b-tables), potion+new
  python3 evaluate.py --new models/potion-bgem3-tables --name bgem3
  python3 evaluate.py --only potion+new
  python3 evaluate.py --sample 300 --name check     # a quick check on 300 train and 300 test columns
  python3 evaluate.py --final --name qwen4b-final   # the production detector (see below)
Writes results/evaluate-<name>.json (aggregate numbers only) and saves the best pipeline (highest test AP) as
models/detector-<name>/detector.json: the static models it uses, the classifier's and the combination's weights and
the signal settings, as plain JSON so the worker can run it (not with --sample).

--final trains one setup (--only, default new) the same way on every table, train and test, so the classifier also
learns the placeholder concepts held out for testing, and only saves models/detector-<name>/detector.json. Nothing is
left to score it on: the split run's numbers are the estimate of its quality.
"""
import argparse
import collections
import csv
import hashlib
import json
import math
import sys
import time
from pathlib import Path

import numpy as np
import regex
from model2vec import StaticModel
from sklearn.linear_model import LogisticRegression

HERE = Path(__file__).resolve().parent


def shown(path):
    """a path under this folder relative to it, so results/ holds no machine's own paths; a hub id stays as it is"""
    p = Path(path).resolve()
    return str(p.relative_to(HERE)) if Path(path).exists() and p.is_relative_to(HERE) else str(path)
BUILD = HERE / "data" / "build"
POTION = "minishlab/potion-multilingual-128M"
PLACEHOLDER = ("injected", "native")
NEIGHBOURS, TWO_STAGE_ABOVE, CANDIDATES = 10, 5000, 2000
SIZE_KNOTS = (100, 1000, 3000, 10000, 30000)  # distinct values; the combination's size dependence is linear between them
SIZE_MODE = "knots"  # knots / linear, set from --size-mode in main()


def stable(text):
    return int(hashlib.sha1(text.encode("utf-8")).hexdigest(), 16)


# ---- data ---------------------------------------------------------------------------------------------------------

def load_columns():
    """[{id, split, fold, lang, cls, verdict, values, counts, labels}] for every text column in data/build/columns.tsv;
    values are the column's distinct non-blank values without its ambiguous ones, labels maps value -> label"""
    csv.field_size_limit(sys.maxsize)
    with open(BUILD / "labels.tsv", encoding="utf-8", newline="") as f:
        labels = collections.defaultdict(dict)
        for row in csv.DictReader(f, delimiter="\t"):
            labels[row["split"], row["table"], row["column"]][row["value"]] = row["label"]
    with open(BUILD / "columns.tsv", encoding="utf-8", newline="") as f:
        listed = collections.defaultdict(list)
        for row in csv.DictReader(f, delimiter="\t"):
            listed[row["split"], row["table"]].append(row)
    columns = []
    for (split, table), rows in sorted(listed.items()):
        with open(BUILD / split / table, encoding="utf-8", newline="") as f:
            reader = csv.reader(f)
            header = next(reader)
            data = list(reader)
        lang, cls, site = table.split("/")[0], table.split("/")[2], Path(table).stem
        for row in rows:
            j = header.index(row["column"])
            column_labels = labels.get((split, table, row["column"]), {})
            counts = collections.Counter(r[j] for r in data if j < len(r) and r[j].strip()
                                         and column_labels.get(r[j]) != "ambiguous")
            if not counts:
                continue
            values = list(counts)
            columns.append({"id": f"{split}/{table}/{row['column']}", "split": split, "lang": lang, "cls": cls,
                            "fold": "AB"[stable(f"fold|{site}") % 2], "verdict": row["verdict"], "values": values,
                            "counts": np.array([counts[v] for v in values], dtype=np.float64),
                            "labels": {v: x for v, x in column_labels.items() if x != "ambiguous"}})
    return columns


def split_values(columns):
    """placeholders and other distinct values of a list of columns (lower-case dedup; a value that is a placeholder
    anywhere is not a real value)"""
    pos, neg = {}, {}
    for c in columns:
        for v in c["values"]:
            (pos if c["labels"].get(v) in PLACEHOLDER else neg).setdefault(v.lower(), v)
    for k in pos:
        neg.pop(k, None)
    return list(pos.values()), list(neg.values())


def sample(values, n, seed):
    if len(values) <= n:
        return values
    rng = np.random.default_rng(seed)
    return [values[i] for i in sorted(rng.choice(len(values), n, replace=False))]


# ---- models and pipeline ------------------------------------------------------------------------------------------

def embedder(models):
    """lower-cased values -> unit vectors; several models side by side, each scaled by 1/sqrt(n)"""
    def embed(texts):
        lowered = [t.lower() for t in texts]
        vectors = [m.encode(lowered, normalize=True, batch_size=4096) for m in models]
        return vectors[0] if len(vectors) == 1 else np.concatenate(vectors, axis=1) / math.sqrt(len(vectors))
    return embed


class Classifier:
    def __init__(self, embed, positives, negatives, C):
        x = embed(positives + negatives)
        y = np.array([1] * len(positives) + [0] * len(negatives))
        weight = np.where(y == 1, len(y) / (2 * len(positives)), len(y) / (2 * len(negatives)))
        self.model = LogisticRegression(C=C, max_iter=5000).fit(x, y, sample_weight=weight)

    def score(self, v):
        return self.model.decision_function(v)


def zscore(x):
    return (x - x.mean()) / (x.std() or 1.0)


def isolation(v, first):
    """1 - mean cosine to the value's NEIGHBOURS nearest values in the column; above TWO_STAGE_ABOVE values only for
    the CANDIDATES best by `first` (the others get the median)"""
    k = min(NEIGHBOURS, len(v) - 1)
    if k < 1:
        return np.zeros(len(v), dtype=np.float32)
    rows = np.arange(len(v)) if len(v) <= TWO_STAGE_ABOVE else np.argsort(-first)[:CANDIDATES]
    out = np.full(len(v), np.nan, dtype=np.float32)
    for start in range(0, len(rows), 2048):
        idx = rows[start:start + 2048]
        sims = v[idx] @ v.T
        sims[np.arange(len(idx)), idx] = -np.inf  # not its own neighbour
        out[idx] = 1 - np.partition(sims, -k, axis=1)[:, -k:].mean(1)
    out[np.isnan(out)] = np.nanmedian(out)
    return out


SYMBOL_SIGNAL = "relative"  # off / plain / relative, set from --symbol-signal in main()


def no_letter_or_digit(value):
    return not any(ch.isalnum() for ch in value)


# whitespace, Unicode punctuation and ASCII that is not a letter or digit; emoji and other symbols do not count
# (the same expression as in rust-detector/src/main.rs)
PUNCTUATION = regex.compile(r"(?V1)[\s\p{P}[\x00-\x7F--[0-9A-Za-z]]]+")


def punctuation_only(value):
    """only punctuation and typing characters (. - ? * / _ # ~ + = | ...): no letters, digits or emoji"""
    return bool(value.strip()) and PUNCTUATION.fullmatch(value) is not None


def symbol_signal(values, counts):
    """the symbol input per value (see the module docstring)"""
    if SYMBOL_SIGNAL == "plain":
        return np.array([no_letter_or_digit(x) for x in values], dtype=np.float64)
    flags = np.array([punctuation_only(x) for x in values], dtype=np.float64)
    return flags * (1 - (flags * counts).sum() / counts.sum())


def knot_weights(n):
    """how much each of SIZE_KNOTS counts for a column of n distinct values: linear in log10(n) between the two
    nearest knots, all on the first or last knot outside them (so nothing is extrapolated); the weights sum to 1"""
    x, knots = math.log10(max(n, 1)), [math.log10(k) for k in SIZE_KNOTS]
    w = np.zeros(len(knots))
    if x <= knots[0]:
        w[0] = 1.0
    elif x >= knots[-1]:
        w[-1] = 1.0
    else:
        j = int(np.searchsorted(knots, x))  # knots[j - 1] < x <= knots[j]
        t = (x - knots[j - 1]) / (knots[j] - knots[j - 1])
        w[j - 1], w[j] = 1.0 - t, t
    return w


def features(clf_score, v, counts, values):
    signals = np.stack([zscore(clf_score), zscore(isolation(v, clf_score)), zscore(np.log(counts))], axis=1)
    if SIZE_MODE == "knots":
        parts = [signals * w for w in knot_weights(len(counts))]
    else:
        size = math.log10(len(counts)) - 2  # 0 at 100 distinct values
        parts = [signals, signals * size]
    if SYMBOL_SIGNAL != "off":
        parts.append(symbol_signal(values, np.asarray(counts, dtype=np.float64))[:, None])
    return np.concatenate(parts, axis=1)


def learn_combiner(embed, columns, classifier_for, seed=0):
    """combination weights on train columns; classifier_for(column) has not seen that column's placeholders"""
    rng = np.random.default_rng(seed)
    xs, ys = [], []
    for c in columns:
        v = embed(c["values"])
        f = features(classifier_for(c).score(v), v, c["counts"], c["values"])
        y = np.array([c["labels"].get(x) in PLACEHOLDER for x in c["values"]])
        keep = np.where(y | (rng.random(len(y)) < min(1.0, 2000 / len(y))))[0]  # every placeholder, <= 2000 others
        xs.append(f[keep])
        ys.append(y[keep])
    return LogisticRegression(class_weight="balanced", max_iter=5000).fit(np.concatenate(xs), np.concatenate(ys))


def large_train_columns(columns, trials, min_size=1000, seed=11):
    """large columns for learning the combination, which the tables alone barely have: per fold, the columns of one
    (language, class, column name), and of one (class, column name) across languages, merged over websites, with every
    known placeholder taken out; the 8 largest of each kind with at least 3,000 distinct values, cut to nested sizes
    (1,000, 3,000, 10,000, 30,000 and all, at most 60,000). Each size gets `trials` columns with 5 injected
    placeholders of the same fold that the other fold does not have (so the cross-fitted classifier has not learned
    them), in the column's language (any for the multilingual ones), each in 1 up to 2% of the rows (log-uniform)."""
    rng = np.random.default_rng(seed)
    known = {"A": set(), "B": set()}
    for c in columns:
        known[c["fold"]].update(v.lower() for v, x in c["labels"].items() if x in PLACEHOLDER)
    pools = {"A": collections.defaultdict(set), "B": collections.defaultdict(set)}
    for c in columns:
        other = "B" if c["fold"] == "A" else "A"
        for v, x in c["labels"].items():
            if x in PLACEHOLDER and v.lower() not in known[other]:
                pools[c["fold"]][c["lang"]].add(v)
                pools[c["fold"]]["all"].add(v)
    every = known["A"] | known["B"]
    out = []
    for fold in ("A", "B"):
        groups = collections.defaultdict(collections.Counter)
        for c in columns:
            if c["fold"] != fold:
                continue
            name = c["id"].rsplit("/", 1)[1]
            for v, n in zip(c["values"], c["counts"]):
                if v.lower() not in every:
                    groups[c["lang"], c["cls"], name][v] += int(n)
                    groups["all", c["cls"], name][v] += int(n)
        pool = {lang: sorted(vs) for lang, vs in pools[fold].items()}
        for multilingual in (False, True):
            keys = [k for k in groups if (k[0] == "all") == multilingual and len(groups[k]) >= 3000]
            for key in sorted(keys, key=lambda k: -len(groups[k]))[:8]:
                counter = groups[key]
                values = list(counter)
                values = [values[i] for i in rng.permutation(len(values))]
                sizes = [s for s in (1000, 3000, 10000, 30000) if min_size <= s < len(values)] + [min(len(values), 60000)]
                taken = {v.lower() for v in values}
                choices = pool[key[0]] if len(pool.get(key[0], [])) >= 20 else pool["all"]
                for size in sizes:
                    base = values[:size]
                    counts = [counter[v] for v in base]
                    rows = sum(counts)
                    for t in range(trials):
                        phs = []
                        while len(phs) < 5:
                            v = choices[rng.integers(len(choices))]
                            if v.lower() not in taken and v.lower() not in {p.lower() for p in phs}:
                                phs.append(v)
                        top = math.log(max(2.0, 0.02 * rows))
                        k = [max(1, round(math.exp(rng.uniform(0, top)))) for _ in phs]
                        out.append({"id": f"large/{fold}/{'/'.join(key)}/{size}/{t}", "split": "large", "fold": fold,
                                    "lang": key[0], "cls": key[1], "verdict": "large", "values": base + phs,
                                    "counts": np.array(counts + k, dtype=np.float64),
                                    "labels": {v: "injected" for v in phs}})
    return out


def run(name, embed, train, test, args):
    """({"pipeline": {column id: scores}, "classifier only": {...}} for the test columns, the trained parts)"""
    started = time.perf_counter()
    fold_classifier = {}
    for fold, other, seed in (("A", "B", 1), ("B", "A", 2)):
        pos, neg = split_values([c for c in train if c["fold"] == other])
        fold_classifier[fold] = Classifier(embed, pos, sample(neg, args.negatives, seed), args.C)
    # the classifiers learn from the tables only; the combination also from the large merged columns
    combiner = learn_combiner(embed, train + args.large, lambda c: fold_classifier[c["fold"]])
    pos, neg = split_values(train)
    classifier = Classifier(embed, pos, sample(neg, args.negatives, 3), args.C)
    weights = " ".join(f"{w:+.2f}" for w in combiner.coef_[0])
    print(f"  {name}: trained in {time.perf_counter() - started:.0f}s ({len(pos):,} train placeholders, "
          f"{min(len(neg), args.negatives):,} real values); weights clf/iso/freq, then x size"
          f"{', then symbol (' + SYMBOL_SIGNAL + ')' if SYMBOL_SIGNAL != 'off' else ''}: {weights}", flush=True)
    checks = {}
    for title, values, counts, report in args.checks:
        v = embed(values)
        p = combiner.decision_function(features(classifier.score(v), v, np.array(counts, dtype=np.float64), values))
        rank = {values[i]: r + 1 for r, i in enumerate(np.argsort(-p, kind="stable"))}
        checks[title] = {x: rank[x] for x in report}
        print(f"    check: {title} ({len(values)} values): " + ", ".join(f"{x!r} #{rank[x]}" for x in report), flush=True)
    scores = {"pipeline": {}, "classifier only": {}}
    for c in test:
        v = embed(c["values"])
        s = classifier.score(v)
        scores["classifier only"][c["id"]] = s
        scores["pipeline"][c["id"]] = combiner.decision_function(features(s, v, c["counts"], c["values"]))
    print(f"  {name}: done in {time.perf_counter() - started:.0f}s", flush=True)
    trained = {"classifier": classifier.model, "combiner": combiner, "placeholders": len(pos),
               "real_values": min(len(neg), args.negatives), "large_columns": len(args.large), "checks": checks}
    return scores, trained


def save_detector(path, name, model_paths, trained, test_result, args,
                  corpus="detector/data/build train tables"):
    """everything needed to run the pipeline elsewhere (the worker), as plain JSON: which static models, how values
    are embedded, the classifier's and the combination's weights, and the signal settings"""
    clf, comb = trained["classifier"], trained["combiner"]
    detector = {
        "setup": name,
        "embedding": {"models": model_paths, "lowercase": True, "normalize_each_model": True,
                      "side_by_side": "concatenate the models' vectors, each multiplied by 1/sqrt(number of models)"},
        "classifier": {"type": "logistic regression", "score": "coef . vector + intercept", "C": args.C,
                       "coef": clf.coef_[0].tolist(), "intercept": float(clf.intercept_[0])},
        "signals": {"order": ["classifier", "isolation", "log_count"],
                    "zscore": "per column: (x - mean) / std (std 0 -> 1)",
                    "isolation": {"neighbours": NEIGHBOURS, "two_stage_above": TWO_STAGE_ABOVE,
                                  "candidates": CANDIDATES,
                                  "definition": "1 - mean cosine to the nearest neighbours in the column; above "
                                                "two_stage_above values only for the classifier's top candidates, "
                                                "the others get the median"},
                    **({"size_knots": list(SIZE_KNOTS),
                        "size": "per knot k, input z_<signal>@k = the z-score times the knot's weight: linear in "
                                "log10(distinct values) between the two nearest knots, all on the first or last knot "
                                "outside them; a column's weights sum to 1"}
                       if SIZE_MODE == "knots" else {"size": "log10(distinct values in the column) - 2"})},
        "combination": {"inputs": ([f"{s}@{k}" for k in SIZE_KNOTS for s in ("z_classifier", "z_isolation", "z_log_count")]
                                   if SIZE_MODE == "knots" else
                                   ["z_classifier", "z_isolation", "z_log_count", "z_classifier*size",
                                    "z_isolation*size", "z_log_count*size"])
                                  + (["symbol"] if SYMBOL_SIGNAL != "off" else []),
                        "symbol": {"relative": "1 when the value has only punctuation and typing characters (Unicode "
                                               "category P*, or ASCII that is not a letter or digit; no emoji), times "
                                               "(1 - share of the column's filled cells that are such values)",
                                   "plain": "1 when the value contains no letter or digit, else 0",
                                   "off": "not used"}[SYMBOL_SIGNAL],
                        "score": "coef . inputs + intercept (higher = more likely a placeholder)",
                        "coef": comb.coef_[0].tolist(), "intercept": float(comb.intercept_[0])},
        "trained_on": {"placeholders": trained["placeholders"], "real_values": trained["real_values"],
                       "large_columns_for_combination": trained["large_columns"], "corpus": corpus},
        "test": test_result,
    }
    path.mkdir(parents=True, exist_ok=True)
    (path / "detector.json").write_text(json.dumps(detector, indent=1))
    return path / "detector.json"


def check_columns(train, seed=7):
    """small fixed columns to see how symbols rank: [(title, values, counts, values to report)]"""
    _, real = split_values(train)
    rng = np.random.default_rng(seed)
    short = [v for v in real if 3 <= len(v) <= 30 and any(ch.isalpha() for ch in v)]
    base = [short[i] for i in rng.choice(len(short), 300, replace=False)]
    base_counts = [int(k) for k in rng.integers(1, 4, len(base))]
    stars = ["*", "**", "***", "****", "*****"]
    black = [x.replace("*", "\u2605") for x in stars]
    emoji = ["\U0001F44D", "\U0001F60A", "\U0001F642"]
    return [("ratings * .. *****, plus n/a", stars + ["n/a"], [40, 80, 120, 90, 60, 5], stars + ["n/a"]),
            ("ratings \u2605 .. \u2605\u2605\u2605\u2605\u2605, plus n/a", black + ["n/a"],
             [40, 80, 120, 90, 60, 5], black + ["n/a"]),
            ("300 real values, emoji and '...'", base + emoji + ["..."], base_counts + [4, 3, 2, 6], emoji + ["..."]),
            ("300 real values and one '-'", base + ["-"], base_counts + [12], ["-"])]


# ---- metrics ------------------------------------------------------------------------------------------------------

def size_group(n):
    return "size <100" if n < 100 else "size 100-999" if n < 1000 else "size 1000+"


def evaluate(columns, scores):
    """mean (recall@5, recall@20, AP) over columns with placeholders; per-placeholder hits per group; AP per column"""
    per_column, ap_of, groups = [], {}, collections.defaultdict(list)
    for c in columns:
        nulls = [v for v in c["values"] if c["labels"].get(v) in PLACEHOLDER]
        if not nulls:
            continue
        order = np.argsort(-scores[c["id"]], kind="stable")
        rank = {c["values"][i]: r + 1 for r, i in enumerate(order)}
        ranks = sorted(rank[v] for v in nulls)
        ap = float(np.mean([(i + 1) / r for i, r in enumerate(ranks)]))
        per_column.append((np.mean([r <= 5 for r in ranks]), np.mean([r <= 20 for r in ranks]), ap))
        ap_of[c["id"]] = ap
        for v in nulls:
            hit = (rank[v] <= 5, rank[v] <= 20)
            kind = "punctuation only" if punctuation_only(v) else "with letters"
            for g in (c["labels"][v], f"{c['labels'][v]} {kind}", f"lang {c['lang']}", c["verdict"], c["cls"],
                      size_group(len(c["values"]))):
                groups[g].append(hit)
    return np.mean(per_column, axis=0), {g: np.mean(h, axis=0) for g, h in groups.items()}, ap_of, len(per_column)


def final(args, columns, setups, model_paths, wanted):
    """--final: train one setup on every table (train and test) and save its detector; nothing is left to score"""
    if len(wanted) != 1 or wanted[0] not in setups:
        raise SystemExit(f"--final trains one setup: --only one of {', '.join(setups)}")
    name = wanted[0]
    _, trained = run(name, embedder(setups[name]), columns, [], args)
    saved = save_detector(HERE / "models" / f"detector-{args.name}", name, model_paths[name], trained,
                          {"not_measured": "trained on the train and test tables, so no held-out columns are left; "
                                           "the split run's numbers are the estimate"},
                          args, corpus="detector/data/build train and test tables")
    print(f"\nfinal detector ({name}, {trained['placeholders']:,} placeholders, {trained['real_values']:,} real values) "
          f"saved to {saved}")


def main():
    global SYMBOL_SIGNAL, SIZE_MODE, SIZE_KNOTS
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("--potion", default=POTION, help="the baseline model")
    parser.add_argument("--new", default=str(HERE / "models" / "potion-qwen4b-tables"), help="the trained model")
    parser.add_argument("--only", help="comma separated: potion,new,potion+new")
    parser.add_argument("--negatives", type=int, default=60_000, help="real train values per classifier")
    parser.add_argument("--C", type=float, default=0.3)
    parser.add_argument("--name", default="qwen4b", help="results/evaluate-<name>.json")
    parser.add_argument("--sample", type=int, help="a quick check: only this many train and test columns")
    parser.add_argument("--symbol-signal", choices=("relative", "plain", "off"), default="relative",
                        help="the symbol input: relative (default), plain (no letter or digit) or off")
    parser.add_argument("--final", action="store_true",
                        help="train one setup (--only, default new) on the train and test tables and only save it")
    parser.add_argument("--size-mode", choices=("knots", "linear"), default="knots",
                        help="how the combination depends on column size: knots (default) or linear (as before)")
    parser.add_argument("--large-trials", type=int, default=2,
                        help="columns per merged column and size for the combination (0: no large columns)")
    parser.add_argument("--size-knots", default=",".join(map(str, SIZE_KNOTS)),
                        help="comma separated distinct-value counts, ascending (with --size-mode knots)")
    parser.add_argument("--large-min-size", type=int, default=3000,
                        help="the smallest size the merged columns are cut to (1000, 3000, 10000 or 30000)")
    args = parser.parse_args()
    if args.final and args.sample:
        parser.error("--final trains on every table; it does not take --sample")
    SYMBOL_SIGNAL, SIZE_MODE = args.symbol_signal, args.size_mode
    SIZE_KNOTS = tuple(int(k) for k in args.size_knots.split(","))
    if list(SIZE_KNOTS) != sorted(set(SIZE_KNOTS)) or SIZE_KNOTS[0] < 1:
        parser.error("--size-knots must be ascending positive counts")

    started = time.perf_counter()
    columns = load_columns()
    train = [c for c in columns if c["split"] == "train"]
    test = [c for c in columns if c["split"] == "test"]
    test_with = [c for c in test if any(x in PLACEHOLDER for x in c["labels"].values())]
    if args.sample:
        train, test_with = sample(train, args.sample, 4), sample(test_with, args.sample, 5)
    if args.final:
        train, test_with = columns, []
    args.checks = check_columns(train)
    args.large = large_train_columns(train, args.large_trials, args.large_min_size) if args.large_trials else []
    print(f"{len(args.large):,} large merged columns for the combination "
          f"({sum(len(c['values']) for c in args.large):,} values)", flush=True)
    print(f"{len(train):,} train and {len(test):,} test columns ({len(test_with):,} with placeholders), "
          f"read in {time.perf_counter() - started:.0f}s", flush=True)

    potion, new = StaticModel.from_pretrained(args.potion), StaticModel.from_pretrained(args.new)
    setups = {"potion": [potion], "new": [new], "potion+new": [potion, new]}
    model_paths = {"potion": [args.potion], "new": [args.new], "potion+new": [args.potion, args.new]}
    wanted = args.only.split(",") if args.only else list(setups)
    if args.final:
        final(args, train, setups, model_paths, args.only.split(",") if args.only else ["new"])
        return
    results, trained = {}, {}
    for name in wanted:
        scores, trained[name] = run(name, embedder(setups[name]), train, test_with, args)
        for kind, by_column in scores.items():
            results[f"{name} | {kind}"] = evaluate(test_with, by_column)

    group_names = ["injected", "native", "native punctuation only", "native with letters", "lang nl", "lang fr", "lang de", "lang en", "text", "small list", "long text",
                   "size <100", "size 100-999", "size 1000+"]
    print(f"\n{len(test_with):,} test columns with placeholders (unseen concepts injected + placeholders already there)")
    short = {"native punctuation only": "nat.punct", "native with letters": "nat.words", "lang nl": "nl", "lang fr": "fr", "lang de": "de", "lang en": "en", "small list": "list", "long text": "long",
             "size <100": "<100", "size 100-999": "100-999", "size 1000+": "1000+"}
    print(f"{'':30} {'R@5':>5} {'R@20':>5} {'AP':>5} | recall@20 per group:")
    print(f"{'':50} " + " ".join(f"{short.get(g, g):>9}" for g in group_names))
    summary = {"test_columns": len(test_with), "models": {"potion": shown(args.potion), "new": shown(args.new)}, "results": {}}
    for key, (mean, groups, _, _) in results.items():
        line = " ".join(f"{groups[g][1]:9.0%}" if g in groups else f"{'-':>9}" for g in group_names)
        print(f"{key:30} {mean[0]:5.0%} {mean[1]:5.0%} {mean[2]:5.2f} | {line}")
        summary["results"][key] = {"recall@5": mean[0], "recall@20": mean[1], "AP": mean[2],
                                   "groups": {g: {"recall@5": h[0], "recall@20": h[1]} for g, h in groups.items()}}
    classes = sorted({c["cls"] for c in test_with})
    print("\nrecall@20 per class (pipeline):")
    for key, (_, groups, _, _) in results.items():
        if key.endswith("pipeline"):
            print(f"  {key.split(' |')[0]:12} " + "  ".join(f"{cls} {groups[cls][1]:.0%}" for cls in classes
                                                             if cls in groups))

    if "potion | pipeline" in results:
        rng = np.random.default_rng(0)
        print("\nAP difference with Potion (paired bootstrap over test columns, 95% interval):")
        for kind in ("pipeline", "classifier only"):
            base = results[f"potion | {kind}"][2]
            for name in (n for n in wanted if n != "potion"):
                other = results[f"{name} | {kind}"][2]
                d = np.array([other[k] - base[k] for k in base])
                boot = np.array([d[rng.integers(0, len(d), len(d))].mean() for _ in range(5000)])
                lo, hi = np.percentile(boot, [2.5, 97.5])
                print(f"  {name:12} {kind:16} {d.mean():+.3f}  ({lo:+.3f} .. {hi:+.3f})")
                summary["results"][f"{name} | {kind}"]["AP_minus_potion"] = {"mean": float(d.mean()),
                                                                             "ci95": [float(lo), float(hi)]}
    best = max(wanted, key=lambda n: results[f"{n} | pipeline"][0][2])
    if not args.sample:  # a quick check is not a detector worth keeping
        mean = results[f"{best} | pipeline"][0]
        saved = save_detector(HERE / "models" / f"detector-{args.name}", best, model_paths[best], trained[best],
                              {"columns": len(test_with), "recall@5": float(mean[0]), "recall@20": float(mean[1]),
                               "AP": float(mean[2])}, args)
        summary["saved_detector"] = {"setup": best, "path": shown(saved)}
        print(f"\nbest pipeline by AP: {best}; saved to {saved}")
    summary["checks"] = {name: trained[name]["checks"] for name in wanted}
    summary["symbol_signal"] = SYMBOL_SIGNAL
    out = HERE / "results" / f"evaluate-{args.name}.json"
    out.parent.mkdir(exist_ok=True)
    out.write_text(json.dumps(summary, indent=1, default=float))
    print(f"written to {out} ({time.perf_counter() - started:.0f}s in total)")


if __name__ == "__main__":
    main()
