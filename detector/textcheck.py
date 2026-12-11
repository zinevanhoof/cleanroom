"""How much useful text is in a table file? A quick check before adding a download to the corpus.

For every table in the file(s) it lists the text columns: how many distinct values, how many of them look like words
(not codes, IDs, numbers or dates), and which values look like placeholders that are already in the data ("onbekend",
"n.v.t.", "-", "99999", ...). At the end there is one line per file with a verdict, and the number of distinct word
values per path you passed (handy for balancing the languages: pass data/raw/nl, data/raw/fr, ... separately).

  python3 textcheck.py path/to/table.gpkg
  python3 textcheck.py data/raw/nl data/raw/fr     # every supported file in these folders, recursively
  python3 textcheck.py data/raw/nl --all           # also list the code, number and empty columns

Reads CSV/TSV/TXT (also .gz), Parquet, JSON/NDJSON, XLSX (every sheet) and GeoPackage/SQLite (every table and view,
without geometry). Every value is read as text, the way the worker reads a CSV.
GeoPackage/SQLite only needs Python itself; the other formats need DuckDB (it does not pull in PyTorch):
  python3 -m pip install --user duckdb
DuckDB downloads its Excel extension the first time it reads an .xlsx.
"""
import argparse
import csv
import html
import os
import re
import sqlite3
import statistics
import sys
import zipfile
from collections import Counter

MIN_DISTINCT = 100       # a word column with at least this many distinct values counts as "text", below as "small list"
LONG_TEXT = 60           # median length above this: descriptions / remarks ("long text")
GOOD, SOME = 2000, 200   # distinct word values in a file: good for training / a little text / not for training
SHOWN = ("text", "long text", "small list")

EXTENSIONS = (".csv", ".tsv", ".txt", ".csv.gz", ".tsv.gz", ".txt.gz", ".parquet", ".json", ".jsonl", ".ndjson",
              ".xlsx", ".gpkg", ".sqlite", ".db")

# Common placeholders in en/nl/fr/de, compared lower-cased without surrounding brackets or quotes. Some are also real
# values in some columns ("geen", "keine", "none", "x"), so a hit means "look at this", not "this is a placeholder".
PLACEHOLDERS = {
    # generic
    "n/a", "na", "n.a.", "n.a", "nan", "null", "nil", "none", "empty", "missing", "unk", "tbd", "tba", "tbc", "#n/a",
    "#na", "#value!", "#ref!", "void", "undefined", "blank",
    # en
    "unknown", "not known", "not available", "not applicable", "not stated", "not specified", "unspecified",
    "not recorded", "no data", "no information", "not provided", "not given", "to be determined", "various",
    # nl
    "onbekend", "onbekende", "nvt", "n.v.t.", "n.v.t", "niet bekend", "niet van toepassing", "geen", "geen gegevens",
    "niet ingevuld", "leeg", "nb", "n.b.", "ntb", "n.t.b.", "nader te bepalen", "niet opgegeven", "diversen",
    "geen opgave", "zie boven", "idem",
    # fr
    "inconnu", "inconnue", "nc", "n.c.", "non communiqué", "non communique", "non renseigné", "non renseigne",
    "non renseignée", "nr", "n.r.", "sans objet", "s.o.", "néant", "neant", "nd", "n.d.", "non disponible",
    "non applicable", "aucun", "aucune", "ne sait pas", "nsp", "non précisé", "non precise", "divers",
    # de
    "unbekannt", "k.a.", "k. a.", "ka", "keine angabe", "keine angaben", "nicht bekannt", "entfällt", "entfaellt",
    "nicht zutreffend", "n.z.", "keine", "ohne", "nicht angegeben", "unbestimmt", "diverse", "s.o.",
}
# punctuation-only values, 999.. sentinels and dummy dates
SENTINEL = re.compile(r"^(-?9{3,}([.,]0+)?|0{4}-0{2}-0{2}|0{2}[-./]0{2}[-./]0{4}|1900-01-01|1899-12-3[01]|9999-12-31"
                      r"|[-?./x*#_ ]+)$", re.IGNORECASE)
# 999.. is also an ordinary number (an ID, an amount): only reported when it repeats at least as often as a typical value
NINES = re.compile(r"^-?9{3,}([.,]0+)?$")

try:
    import duckdb
except ImportError:
    duckdb = None


def quote(name):
    return '"' + str(name).replace('"', '""') + '"'


def literal(text):
    return "'" + str(text).replace("'", "''") + "'"


def load_generated():
    """placeholders_generated_all.tsv (generated in the earlier Potion research, see README.md): about 10K spellings of 140 concepts in
    en/nl/fr/de, with typos, abbreviations and wrappers; value -> "concept/lang". Empty when the file is missing."""
    path = os.path.join(os.path.dirname(os.path.abspath(__file__)), "placeholders_generated_all.tsv")
    if not os.path.exists(path):
        return {}
    with open(path, encoding="utf-8", newline="") as f:
        return {r["value"].strip().lower(): f"{r['concept']}/{r['lang']}" for r in csv.DictReader(f, delimiter="\t")}


GENERATED = load_generated()


def is_placeholder(value):
    """why the value looks like a placeholder ("unknown/nl", "list", "sentinel"), or "" when it does not"""
    raw = value.strip().lower()
    # one pair of brackets or quotes around the value: "(onbekend)" -> "onbekend", but '["nourrisson"]' stays a list
    v = raw[1:-1].strip() if len(raw) >= 2 and raw[0] + raw[-1] in ("()", "[]", "{}", "<>", '""', "''") else raw
    if not v:
        return ""
    if raw in GENERATED or v in GENERATED:
        return GENERATED.get(raw) or GENERATED[v]
    if v in PLACEHOLDERS:
        return "list"
    return "sentinel" if SENTINEL.match(v) else ""


def kind(value):
    """word: mostly letters (a name, category, phrase); code: camelCase or snake_case identifiers; digit: has digits"""
    s = value.strip()
    chars = s.replace(" ", "")
    letters = sum(ch.isalpha() for ch in chars)
    code = ("_" in s and " " not in s) or any(a.islower() and b.isupper() for a, b in zip(s, s[1:]))
    if letters >= 2 and letters >= 0.8 * len(chars) and not code:
        return "word"
    if code and letters >= 2:
        return "code"
    return "digit" if any(ch.isdigit() for ch in chars) else "other"


# ---- reading files: every table comes back as (name, connection, from_sql, columns, note) --------------------------

def need_duckdb(path):
    if duckdb is None:
        sys.exit(f"{path}: this format needs DuckDB:  python3 -m pip install --user duckdb")


def duckdb_table(con, name, source, note=""):
    con.execute(f"CREATE OR REPLACE VIEW {quote(name)} AS SELECT * FROM {source}")
    con.execute(f"SELECT count(*) FROM {quote(name)}").fetchone()  # reads the whole file: errors show up here
    columns = [r[0] for r in con.execute(f"DESCRIBE {quote(name)}").fetchall() if r[1] != "BLOB"]
    return name, con, quote(name), columns, note


def csv_tables(path):
    need_duckdb(path)
    con = duckdb.connect()
    # Lines up to 100 MB (cells with embedded HTML or base64 images exceed DuckDB's 2 MB default). Rows with too few
    # columns need null_padding, which DuckDB only supports with line breaks inside quotes when parallel=false.
    tries = ((", null_padding=true", ""),
             (", null_padding=true, parallel=false", ""),
             (", null_padding=true, parallel=false, encoding='latin-1'", "read as latin-1"),
             (", null_padding=true, parallel=false, encoding='latin-1', ignore_errors=true",
              "read as latin-1, unreadable rows skipped"))
    errors = []
    for extra, note in tries:
        try:
            source = f"read_csv({literal(path)}, all_varchar=true, max_line_size=100000000{extra})"
            table = duckdb_table(con, "csv", source, note)
        except duckdb.Error as e:
            errors.append(e)
            continue
        yield table
        return
    raise errors[0]  # the first attempt's error says what is wrong; the later ones only add encoding guesses


def xlsx_tables(path):
    need_duckdb(path)
    con = duckdb.connect()
    try:
        con.execute("INSTALL excel; LOAD excel")
    except duckdb.Error:
        pass  # already there, or DuckDB autoloads it on read_xlsx
    with zipfile.ZipFile(path) as z:
        workbook = z.read("xl/workbook.xml").decode("utf-8", "replace")
    sheets = [html.unescape(n) for n in re.findall(r'<(?:\w+:)?sheet\b[^>]*?\bname="([^"]*)"', workbook)]
    for sheet in sheets:
        source = f"read_xlsx({literal(path)}, sheet={literal(sheet)}, all_varchar=true, ignore_errors=true)"
        try:
            yield duckdb_table(con, sheet, source)
        except duckdb.Error as e:  # an empty or odd sheet: skip it, read the others
            yield sheet, None, None, [], f"could not be read: {str(e).splitlines()[0]}"


def sqlite_tables(path):
    con = sqlite3.connect(f"file:{path}?mode=ro", uri=True)
    names = [r[0] for r in con.execute("SELECT name FROM sqlite_master WHERE type IN ('table', 'view') ORDER BY name")]
    geometry = set()
    if "gpkg_geometry_columns" in names:
        geometry = {(t, c) for t, c in con.execute("SELECT table_name, column_name FROM gpkg_geometry_columns")}
    for name in names:
        if name.startswith(("gpkg_", "gpkgext_", "rtree_", "sqlite_")):
            continue
        columns = [c for _, c, typ, *_ in con.execute(f"PRAGMA table_info({quote(name)})")
                   if (name, c) not in geometry and (typ or "").upper() != "BLOB"]
        yield name, con, quote(name), columns, ""


def tables(path):
    low = path.lower()
    if low.endswith((".gpkg", ".sqlite", ".db")):
        return sqlite_tables(path)
    if low.endswith(".xlsx"):
        return xlsx_tables(path)
    need_duckdb(path)
    if low.endswith(".parquet"):
        return iter([duckdb_table(duckdb.connect(), "parquet", f"read_parquet({literal(path)})")])
    if low.endswith((".jsonl", ".ndjson")):
        return iter([duckdb_table(duckdb.connect(), "json",
                                  f"read_json_auto({literal(path)}, format='newline_delimited')")])
    if low.endswith(".json"):
        return iter([duckdb_table(duckdb.connect(), "json", f"read_json_auto({literal(path)})")])
    return csv_tables(path)


# ---- one column ---------------------------------------------------------------------------------------------------

def column_stats(con, source, column, sample):
    values_sql = f"SELECT CAST({quote(column)} AS TEXT) AS v FROM {source}"
    rows, nonnull, distinct, blanks = con.execute(
        f"SELECT count(*), count(v), count(DISTINCT v), sum(CASE WHEN trim(v) = '' THEN 1 ELSE 0 END) "
        f"FROM ({values_sql}) s").fetchone()
    blanks = blanks or 0
    top = con.execute(f"SELECT v, count(*) AS k FROM ({values_sql}) s WHERE trim(v) <> '' "
                      f"GROUP BY v ORDER BY k DESC, v LIMIT {int(sample)}").fetchall()
    filled = nonnull - blanks
    typical = statistics.median(k for _, k in top) if top else 0
    placeholders = [(v, k) for v, k in top
                    if is_placeholder(v) and (not NINES.match(v.strip()) or (k >= 2 and k >= typical))]
    stats = {"rows": rows, "nulls": rows - nonnull, "blanks": blanks, "filled": filled,
             "distinct": distinct - (1 if blanks else 0), "capped": len(top) >= sample, "top": top,
             "placeholders": placeholders, "words": set()}
    stats.update(describe(top, stats["distinct"]))
    return stats


def describe(top, distinct):
    """verdict, word_share, digit_share, median_len and words for a column, from its [(value, count)] (most frequent
    first, blanks left out) and its number of distinct values"""
    if not top:
        return {"verdict": "empty", "word_share": 0.0, "digit_share": 0.0, "median_len": 0, "words": set()}
    kinds = [kind(v) for v, _ in top]
    counts = Counter(kinds)
    out = {"word_share": counts["word"] / len(top), "digit_share": counts["digit"] / len(top),
           "median_len": statistics.median(len(v.strip()) for v, _ in top), "words": set()}
    if out["word_share"] >= 0.7:
        if out["median_len"] > LONG_TEXT:
            verdict = "long text"
        else:
            verdict = "text" if distinct >= MIN_DISTINCT else "small list"
    elif counts["code"] / len(top) >= 0.5:
        verdict = "codes"
    elif out["digit_share"] >= 0.7:
        verdict = "numbers/ids/dates"
    else:
        verdict = "mixed"
    out["verdict"] = verdict
    if verdict in SHOWN:
        out["words"] = {v.strip().lower() for (v, _), k in zip(top, kinds)
                        if k == "word" and len(v.strip()) <= LONG_TEXT and not is_placeholder(v)}
    return out


def show_column(column, st):
    examples = " | ".join(v.strip()[:25] for v, _ in st["top"][:4])
    missing = (st["nulls"] + st["blanks"]) / st["rows"] if st["rows"] else 0
    print(f"    {str(column)[:32]:32} {st['verdict']:17} {st['distinct']:>9,}{'+' if st['capped'] else ' '} distinct"
          f"  words {st['word_share']:4.0%}  digits {st['digit_share']:4.0%}  len {st['median_len']:>4.0f}"
          f"  null/blank {missing:4.0%}  e.g. {examples}")
    if st["placeholders"]:
        hits = ", ".join(f"{v.strip()!r} ×{k:,} ({k / st['filled']:.0%}, {is_placeholder(v)})"
                         for v, k in st["placeholders"][:6])
        print(f"      possible placeholders: {hits}")


# ---- main ---------------------------------------------------------------------------------------------------------

def files_in(path):
    if os.path.isfile(path):
        return [path]
    found = []
    for root, dirs, names in os.walk(path):
        dirs.sort()
        found += [os.path.join(root, n) for n in sorted(names) if n.lower().endswith(EXTENSIONS)]
    return found


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("paths", nargs="+", help="files or folders")
    parser.add_argument("--all", action="store_true", help="also list code, number, mixed and empty columns")
    parser.add_argument("--sample", type=int, default=50_000,
                        help="look at this many of the most frequent distinct values per column (default 50,000)")
    args = parser.parse_args()

    summary, totals = [], {}
    for arg in args.paths:
        all_words = set()
        for path in files_in(arg):
            print(f"\n{path}")
            file_words, text_columns, placeholder_columns, total_rows = set(), 0, 0, 0
            try:
                for table, con, source, columns, note in tables(path):
                    if con is None:
                        print(f"  [{table}] {note}")
                        continue
                    rows = con.execute(f"SELECT count(*) FROM {source}").fetchone()[0]
                    total_rows += rows
                    print(f"  [{table}] {rows:,} rows, {len(columns)} columns" + (f" ({note})" if note else ""))
                    hidden = Counter()
                    for column in columns:
                        try:
                            st = column_stats(con, source, column, args.sample)
                        except Exception as e:  # a broken view or an unreadable column: report and go on
                            print(f"    {str(column)[:32]:32} could not be read: {e}")
                            continue
                        file_words |= st["words"]
                        text_columns += st["verdict"] in ("text", "long text")
                        placeholder_columns += bool(st["placeholders"])
                        if args.all or st["verdict"] in SHOWN or st["placeholders"]:
                            show_column(column, st)
                        else:
                            hidden[st["verdict"]] += 1
                    if hidden:
                        print("    not shown: " + ", ".join(f"{n} {v}" for v, n in hidden.most_common()) + " (--all)")
            except Exception as e:
                print(f"  could not read this file: {e}")
                summary.append((path, 0, 0, 0, 0, "unreadable"))
                continue
            n = len(file_words)
            verdict = "good for training" if n >= GOOD else "a little text" if n >= SOME else "not for training"
            if placeholder_columns:
                verdict += f"; placeholders in {placeholder_columns} column(s): test candidate"
            summary.append((path, total_rows, text_columns, n, placeholder_columns, verdict))
            all_words |= file_words
        totals[arg] = len(all_words)

    print(f"\n{'file':60} {'rows':>11} {'text cols':>9} {'word values':>11}  verdict")
    for path, rows, text_cols, words, _, verdict in summary:
        shown = path if len(path) <= 60 else "…" + path[-59:]
        print(f"{shown:60} {rows:>11,} {text_cols:>9} {words:>11,}  {verdict}")
    print()
    for arg, n in totals.items():
        print(f"distinct word values in {arg}: {n:,}")
    print(f"(word values = distinct lower-cased values that look like words, from text and small-list columns, "
          f"at most {args.sample:,} per column)")


if __name__ == "__main__":
    main()
