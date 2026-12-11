"""Build the train/test corpus from the downloaded WDC tables: find the placeholders already in the data, split the
websites 2/3 train and 1/3 test, and inject generated placeholders (train placeholders only into train tables, test
placeholders only into test tables, never the same spelling on both sides).

  1. Every table under data/raw/<lang>/wdc/ is read and each column gets textcheck.py's verdict. Only text columns
     ("text", "small list", "long text", with at least MIN_FILLED filled cells) are used: those are the columns the
     detector scans.
  2. Placeholders already in the data (textcheck.is_placeholder: the 10K generated list, the built-in list,
     punctuation and dummy dates) are labelled per column:
       native     a general placeholder, or one whose domain fits the column (a stand-in name in an author column)
       ambiguous  a domain-specific spelling in another kind of column ("bar" among shop names), a one-word
                  placeholder in a title column ("Missing" is a film), or a word that is often a real value ("geen",
                  "none", "test", US state codes like "nv"): left out of scoring
     The cells they take count towards the column's placeholder share, so injection keeps it under MAX_SHARE.
  3. Websites are split by a stable hash: 1/3 test, 2/3 train (all tables of a website on the same side).
     Generated placeholders are split by concept: ordered by domain and then by hash, every third concept goes to
     test (1/3 overall, spread over the domains), so test placeholders are concepts never seen in training. A spelling whose accent-, case- and punctuation-free key
     is on both sides is dropped, and so is every spelling found in the data as an ambiguous value.
  4. Injection, per table: about INJECT_SHARE of the text columns get 1-3 spellings (fewer when the column already has
     placeholders, at most MAX_DISTINCT per column in total), 80% in the table's language and 20% English, only from
     domains that fit the column. A spelling keeps one casing per column (onbekend / Onbekend / ONBEKEND) and fills a
     few cells up to several percent of the rows: empty cells first, then random real cells.

  python3 build_corpus.py
Writes data/build/ (gitignored, like all of data/):
  train/, test/            the tables with the injected placeholders, same layout as data/raw (<lang>/wdc/<Class>/)
  columns.tsv              every text column: split, table, column, verdict, size, placeholder cells before and after
  labels.tsv               every placeholder value per column: injected / native / ambiguous, concept, language, cells
  placeholders_split.tsv   every generated spelling with its side (train, test, or why it was left out)
  tokenlearn_texts.txt     distinct values of the train tables' text columns (<= 200 characters), most widespread first
"""
import collections
import csv
import hashlib
import math
import random
import statistics
import sys
import unicodedata
from pathlib import Path

from textcheck import NINES, describe, is_placeholder

HERE = Path(__file__).resolve().parent
RAW = HERE / "data" / "raw"
BUILD = HERE / "data" / "build"
GENERATED_LIST = HERE / "placeholders_generated_all.tsv"

SEED = 21
INJECT_SHARE = 0.4      # share of text columns that get injected placeholders
MAX_SHARE = 0.2         # placeholder cells (already there + injected) per column at most, as a share of its rows
MAX_DISTINCT = 3        # placeholder spellings per column at most (already there + injected)
SPELLINGS = ((1, 0.6), (2, 0.3), (3, 0.1))   # how many spellings an injected column gets, with probabilities
ENGLISH_SHARE = 0.2     # injected spellings in English instead of the table's language
MIN_FILLED = 20
TEXT_VERDICTS = ("text", "small list", "long text")
TOKENLEARN_MAX_LEN = 200

ALWAYS = ("general", "data entry", "systems")   # domains that fit every column
# parts of a column name -> the domains whose placeholders fit that column
COLUMN_DOMAINS = (
    (("author", "actor", "director", "performer", "creator", "illustrator", "editor", "contributor", "musicby",
      "producer", "translator", "composer", "artist"), ("people", "privacy")),
    (("location", "address", "locality", "region", "city", "country", "street", "postal", "place", "venue", "area"),
     ("places", "privacy")),
    (("telephone", "phone", "email", "fax", "contact"), ("contact", "privacy")),
    (("brand", "offers", "availability", "category", "color", "colour", "material", "condition", "pricerange",
      "seller", "manufacturer"), ("retail",)),
    (("publisher", "bookformat", "isbn", "series", "edition"), ("bibliographic",)),
    (("salary", "price"), ("finance",)),
)
# words on the placeholder lists that are often real values: never labelled as placeholders, never injected
AMBIGUOUS = {"geen", "keine", "kein", "aucun", "aucune", "ohne", "none", "divers", "diverse", "diversen", "various",
             "idem", "test", "x", "xx", "nr", "nc", "nd", "na", "ka", "so", "nb", "other", "autre", "andere", "overig",
             "overige", "sonstiges", "bar", "foo", "baby", "infant", "nourrisson", "offline", "time out", "timeout",
             "blanc", "blanco", "nv", "sd", "sn", "falsch", "tbs"}
# columns that hold titles ("Missing", "Nothing" and "Unknown" are film titles): a one-word placeholder there is ambiguous
TITLE_COLUMNS = {"name", "headline", "title", "alternatename", "url_name", "mainentityofpage_name", "workexample_name"}


def stable(text):
    return int(hashlib.sha1(text.encode("utf-8")).hexdigest(), 16)


def key(text):
    """lower-case, without accents and without anything but letters and digits: 'N.v.t.' and 'nvt' share a key"""
    t = unicodedata.normalize("NFKD", text.lower().replace("ß", "ss"))
    return "".join(ch for ch in t if ch.isalnum())


def unwrap(low):
    return low[1:-1].strip() if len(low) >= 2 and low[0] + low[-1] in ("()", "[]", "{}", "<>", '""', "''") else low


def column_domains(name):
    name = name.lower()
    return {d for parts, domains in COLUMN_DOMAINS if any(p in name for p in parts) for d in domains}


# ---- the generated placeholders and their split -------------------------------------------------------------------

def load_generated():
    """{spelling: {"concepts", "langs", "domains"}} and {concept: domain}"""
    spellings, concept_domain = {}, {}
    with open(GENERATED_LIST, encoding="utf-8", newline="") as f:
        for row in csv.DictReader(f, delimiter="\t"):
            value = row["value"].strip().lower()
            entry = spellings.setdefault(value, {"concepts": set(), "langs": set(), "domains": set()})
            entry["concepts"].add(row["concept"])
            entry["langs"].add(row["lang"])
            entry["domains"].add(row["domain"])
            concept_domain[row["concept"]] = row["domain"]
    return spellings, concept_domain


def split_placeholders(spellings, concept_domain, ambiguous_in_data):
    """{spelling: side} with side train / test, and {spelling: note} for the ones left out"""
    # concepts ordered by domain, then by hash; every third one to test: 1/3 overall, spread over the domains
    ordered = sorted(concept_domain, key=lambda c: (concept_domain[c], stable(f"concept|{c}")))
    concept_side = {c: "test" if i % 3 == 1 else "train" for i, c in enumerate(ordered)}
    side, notes = {}, {}
    for value, entry in spellings.items():
        sides = {concept_side[c] for c in entry["concepts"]}
        if len(sides) > 1:
            notes[value] = "concepts on both sides"
        elif not key(value):
            notes[value] = "no letters or digits"
        elif value in AMBIGUOUS or value in ambiguous_in_data:
            notes[value] = "ambiguous in the data or often a real value"
        else:
            side[value] = sides.pop()
    keys = collections.defaultdict(set)
    for value, s in side.items():
        keys[key(value)].add(s)
    for value in [v for v, s in side.items() if len(keys[key(v)]) > 1]:
        notes[value] = "same key as a spelling on the other side"
        del side[value]
    return side, notes, concept_side


# ---- reading and analysing tables ---------------------------------------------------------------------------------

def read_table(path):
    with open(path, encoding="utf-8", newline="") as f:
        reader = csv.reader(f)
        header = next(reader)
        rows = [row + [""] * (len(header) - len(row)) for row in reader]
    return header, rows


def native_label(value, reason, domains_here, spellings, column_name):
    low = unwrap(value.strip().lower())
    if low in AMBIGUOUS or value.strip().lower() in AMBIGUOUS:
        return "ambiguous"
    if reason == "sentinel":
        return "native"
    if column_name.lower() in TITLE_COLUMNS and low.isalpha():
        return "ambiguous"
    if reason == "list":
        return "native"
    entry = spellings.get(value.strip().lower()) or spellings.get(low)
    if entry and ("general" in entry["domains"] or entry["domains"] & domains_here):
        return "native"
    return "ambiguous"


def analyse(header, rows, spellings):
    """the text columns of a table: [{index, name, verdict, rows, filled, distinct, counts, natives, domains}]"""
    columns = []
    for j, name in enumerate(header):
        counts = collections.Counter(row[j] for row in rows if row[j].strip())
        filled = sum(counts.values())
        if filled < MIN_FILLED:
            continue
        top = counts.most_common()
        verdict = describe(top[:50_000], len(top))["verdict"]
        if verdict not in TEXT_VERDICTS:
            continue
        domains_here = column_domains(name)
        typical = statistics.median(k for _, k in top)
        natives = []
        for value, k in top:
            reason = is_placeholder(value)
            if not reason or (NINES.match(value.strip()) and (k < 2 or k < typical)):
                continue
            natives.append((value, k, native_label(value, reason, domains_here, spellings, name), reason))
        columns.append({"index": j, "name": name, "verdict": verdict, "rows": len(rows), "filled": filled,
                        "distinct": len(top), "counts": counts, "natives": natives, "domains": domains_here})
    return columns


# ---- injection ----------------------------------------------------------------------------------------------------

def styled(value, rng):
    """one casing per column: lower (50%), first letter upper (35%) or all upper (15%)"""
    u = rng.random()
    if u < 0.5:
        return value
    if u < 0.85:
        for i, ch in enumerate(value):
            if ch.isalpha():
                return value[:i] + ch.upper() + value[i + 1:]
        return value
    return value.upper()


def cell_count(rows, rng):
    u = rng.random()
    if u < 0.4:
        return rng.randint(1, 3)                                         # a few cells
    if u < 0.8:
        return round(rows * 10 ** rng.uniform(-3, math.log10(0.02)))    # 0.1% .. 2% of the rows
    return round(rows * rng.uniform(0.02, 0.10))                         # 2% .. 10%


def pick_spelling(pools, side, lang, domains_here, avoid_keys, rng):
    for _ in range(30):
        language = "en" if rng.random() < ENGLISH_SHARE else lang
        if domains_here and rng.random() < 0.35:
            domain = rng.choice(sorted(domains_here))
        else:
            domain = rng.choices(ALWAYS, weights=(0.6, 0.25, 0.15))[0]
        pool = pools.get((side, language, domain)) or pools.get((side, language, "general"))
        if not pool:
            continue
        value = rng.choice(pool)
        if key(value) not in avoid_keys:
            return value
    return None


def inject(column, rows, side, lang, pools, rng):
    """[(injected text, spelling, cells)] for one column, writing into rows"""
    native_cells = sum(k for _, k, _, _ in column["natives"])
    budget = int(MAX_SHARE * column["rows"]) - native_cells
    wanted = rng.choices([n for n, _ in SPELLINGS], weights=[p for _, p in SPELLINGS])[0]
    wanted = min(wanted, MAX_DISTINCT - len(column["natives"]))
    if wanted <= 0 or budget < 1:
        return []
    j = column["index"]
    avoid = {key(v) for v in column["counts"]}
    native_values = {v for v, _, _, _ in column["natives"]}
    empty = [i for i, row in enumerate(rows) if not row[j].strip()]
    real = [i for i, row in enumerate(rows) if row[j].strip() and row[j] not in native_values]
    rng.shuffle(empty)
    rng.shuffle(real)
    free = empty + real   # empty cells first
    done = []
    for _ in range(wanted):
        spelling = pick_spelling(pools, side, lang, column["domains"], avoid, rng)
        if spelling is None:
            break
        n = max(1, min(cell_count(column["rows"], rng), budget, len(free)))
        if n < 1 or not free:
            break
        text = styled(spelling, rng)
        for i in free[:n]:
            rows[i][j] = text
        free = free[n:]
        budget -= n
        avoid.add(key(spelling))
        done.append((text, spelling, n))
        if budget < 1:
            break
    return done


# ---- main ---------------------------------------------------------------------------------------------------------

def main():
    csv.field_size_limit(sys.maxsize)
    spellings, concept_domain = load_generated()
    tables = sorted(RAW.glob("*/wdc/*/*.csv"))
    if not tables:
        sys.exit(f"no tables under {RAW}/<lang>/wdc/: run wdc_download.py first")

    # pass 1: placeholders already in the data
    print(f"pass 1: placeholders already in {len(tables):,} tables", flush=True)
    native_columns, ambiguous_columns = collections.Counter(), collections.Counter()
    ambiguous_in_data = set()
    for n, path in enumerate(tables, 1):
        header, rows = read_table(path)
        for column in analyse(header, rows, spellings):
            for value, _, label, _ in column["natives"]:
                low = value.strip().lower()
                (native_columns if label == "native" else ambiguous_columns)[low] += 1
                if label == "ambiguous":
                    ambiguous_in_data.add(low)
                    ambiguous_in_data.add(unwrap(low))
        if n % 200 == 0:
            print(f"  {n:,} tables", flush=True)
    print("  most widespread placeholders already in the data (columns): "
          + ", ".join(f"{v!r} {k}" for v, k in native_columns.most_common(15)))
    print("  most widespread ambiguous values (columns): "
          + ", ".join(f"{v!r} {k}" for v, k in ambiguous_columns.most_common(10)))

    side_of, notes, concept_side = split_placeholders(spellings, concept_domain, ambiguous_in_data)
    pools = collections.defaultdict(list)
    for value, side in sorted(side_of.items()):
        for lang in spellings[value]["langs"]:
            for domain in spellings[value]["domains"]:
                pools[side, lang, domain].append(value)
    BUILD.mkdir(parents=True, exist_ok=True)
    with open(BUILD / "placeholders_split.tsv", "w", encoding="utf-8", newline="") as f:
        out = csv.writer(f, delimiter="\t")
        out.writerow(["value", "side", "concepts", "langs", "domains", "note"])
        for value in sorted(spellings):
            e = spellings[value]
            out.writerow([value, side_of.get(value, "left out"), " | ".join(sorted(e["concepts"])),
                          " | ".join(sorted(e["langs"])), " | ".join(sorted(e["domains"])), notes.get(value, "")])
    sides = collections.Counter(side_of.values())
    concepts = collections.Counter(concept_side.values())
    print(f"placeholders: {concepts['train']} train / {concepts['test']} test concepts; {sides['train']:,} train / "
          f"{sides['test']:,} test spellings, {len(notes):,} left out (see placeholders_split.tsv)", flush=True)

    # pass 2: split the websites, inject, write
    print("pass 2: split and inject", flush=True)
    columns_file = open(BUILD / "columns.tsv", "w", encoding="utf-8", newline="")
    labels_file = open(BUILD / "labels.tsv", "w", encoding="utf-8", newline="")
    columns_out = csv.writer(columns_file, delimiter="\t")
    labels_out = csv.writer(labels_file, delimiter="\t")
    columns_out.writerow(["split", "table", "column", "verdict", "rows", "filled", "distinct", "native_cells",
                          "ambiguous_cells", "injected_cells", "injected", "domains"])
    labels_out.writerow(["split", "table", "column", "value", "label", "concepts", "langs", "domains", "cells"])
    stats = {s: collections.Counter() for s in ("train", "test")}
    injected_keys = {"train": set(), "test": set()}
    texts = collections.Counter()
    for n, path in enumerate(tables, 1):
        lang, site = path.parts[-4], path.stem
        side = "test" if stable(f"site|{site}") % 3 == 0 else "train"
        relative = path.relative_to(RAW)
        rng = random.Random(f"{SEED}|{relative}")
        header, rows = read_table(path)
        columns = analyse(header, rows, spellings)
        s = stats[side]
        s["tables"] += 1
        for column in columns:
            s["columns"] += 1
            native_cells = sum(k for _, k, label, _ in column["natives"] if label == "native")
            ambiguous_cells = sum(k for _, k, label, _ in column["natives"] if label == "ambiguous")
            s["columns with native placeholders"] += native_cells > 0
            s["native cells"] += native_cells
            done = inject(column, rows, side, lang, pools, rng) if rng.random() < INJECT_SHARE else []
            s["injected columns"] += bool(done)
            s["injected cells"] += sum(k for _, _, k in done)
            for value, k, label, reason in column["natives"]:
                e = spellings.get(value.strip().lower()) or spellings.get(unwrap(value.strip().lower())) or {}
                labels_out.writerow([side, relative, column["name"], value, label,
                                     " | ".join(sorted(e.get("concepts", []))) or reason,
                                     " | ".join(sorted(e.get("langs", []))), " | ".join(sorted(e.get("domains", []))),
                                     k])
            for text, spelling, k in done:
                e = spellings[spelling]
                injected_keys[side].add(key(spelling))
                labels_out.writerow([side, relative, column["name"], text, "injected",
                                     " | ".join(sorted(e["concepts"])), " | ".join(sorted(e["langs"])),
                                     " | ".join(sorted(e["domains"])), k])
            columns_out.writerow([side, relative, column["name"], column["verdict"], column["rows"], column["filled"],
                                  column["distinct"], native_cells, ambiguous_cells, sum(k for _, _, k in done),
                                  " | ".join(t for t, _, _ in done), " | ".join(sorted(column["domains"]))])
            if side == "train":
                for value in {row[column["index"]].strip() for row in rows}:
                    if value and len(value) <= TOKENLEARN_MAX_LEN:
                        texts[value] += 1
        out = BUILD / side / relative
        out.parent.mkdir(parents=True, exist_ok=True)
        with open(out, "w", encoding="utf-8", newline="") as f:
            writer = csv.writer(f)
            writer.writerow(header)
            writer.writerows(rows)
        if n % 200 == 0:
            print(f"  {n:,} tables", flush=True)
    columns_file.close()
    labels_file.close()
    with open(BUILD / "tokenlearn_texts.txt", "w", encoding="utf-8") as f:
        for value, _ in sorted(texts.items(), key=lambda x: (-x[1], x[0])):
            f.write(value.replace("\n", " ").replace("\r", " ") + "\n")

    overlap = injected_keys["train"] & injected_keys["test"]
    print(f"\n{'':34} {'train':>10} {'test':>10}")
    for name in ("tables", "columns", "columns with native placeholders", "native cells", "injected columns",
                 "injected cells"):
        print(f"{name:34} {stats['train'][name]:>10,} {stats['test'][name]:>10,}")
    print(f"{'distinct injected spellings':34} {len(injected_keys['train']):>10,} {len(injected_keys['test']):>10,}")
    print(f"injected spellings on both sides: {len(overlap)}")
    print(f"tokenlearn_texts.txt: {len(texts):,} distinct train values")
    print(f"written to {BUILD}")


if __name__ == "__main__":
    main()
