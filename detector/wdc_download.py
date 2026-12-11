"""Download text-rich tables from the WDC Schema.org Table Corpus 2023 (one table per website), balanced over
en/nl/fr/de, for the training corpus.

  1. Reads each class's table statistics (sorted by row count, so only the start is read) and keeps websites with at
     least the class's minimum rows, at least 2 well-filled text columns, and a domain that fits a target language:
     .nl -> nl; .de/.at -> de; .fr -> fr; .be/.ch/.lu -> nl/fr/de; .com/.ie/.uk -> en.
  2. Lists the class's zip archives remotely with HTTP range requests (only the zip's table of contents, cached in
     data/wdc_cache/) and downloads just the chosen websites' tables, never a whole archive. Tables bigger than
     MAX_BYTES are cut after MAX_BYTES (their first rows).
  3. Checks every table's language with stopword counts (an English shop on .nl is skipped, .be goes to nl or fr),
     flattens nested values (location -> location_name, offers -> offers_price, ...), shuffles the rows and keeps them
     until the table gives PER_SITE distinct word values (or MAX_ROWS rows).
  4. Classes take turns per language until a language has TARGET distinct word values. Product may give at most 25% of
     a language's word values, the address-heavy LocalBusiness and Place 5% each (shares of what the language has so
     far, so they also hold when a language ends below the target).
A "word value" is what textcheck.py counts: a distinct lower-cased value that looks like words (not a code, number or
date), at most 60 characters, not a known placeholder.

  python3 wdc_download.py --dry-run            # count candidate websites per class and language, download nothing
  python3 wdc_download.py --target 3000        # a quick test
  python3 wdc_download.py                      # the full download; run it again to resume

Writes data/raw/<lang>/wdc/<Class>/<website>.csv (UTF-8) and data/raw/wdc_inventory.tsv: every website looked at, kept
or skipped (and why). Only needs Python itself. The corpus is for research use only (webdatacommons.org); tables can
contain contact details, so data/ stays out of git.
"""
import argparse
import ast
import collections
import csv
import json
import random
import re
import struct
import sys
import time
import urllib.error
import urllib.request
import zlib
from pathlib import Path

from textcheck import LONG_TEXT, is_placeholder, kind

BASE = "https://data.dws.informatik.uni-mannheim.de/structureddata/schemaorgtables/2023"
HERE = Path(__file__).resolve().parent
RAW = HERE / "data" / "raw"
CACHE = HERE / "data" / "wdc_cache"
INVENTORY = RAW / "wdc_inventory.tsv"

LANGS = ("en", "nl", "fr", "de")
TARGET = 300_000      # distinct word values per language
PER_SITE = 5_000      # distinct word values per website at most
MAX_ROWS = 20_000     # rows kept per website at most
MAX_BYTES = 40 << 20  # download at most this much of one table
MAX_CELL = 2_000      # characters per cell (long HTML descriptions are cut)
SEED = 13

# class -> (minimum rows per table, maximum share of a language's word values)
CLASSES = {
    "Product": (1000, 0.25),
    "Book": (300, 1.0), "Recipe": (300, 1.0), "JobPosting": (300, 1.0), "Event": (300, 1.0),
    "Movie": (300, 1.0), "TVEpisode": (300, 1.0), "Hotel": (300, 1.0), "Question": (300, 1.0),
    "CreativeWork": (300, 1.0), "Dataset": (300, 1.0),
    "LocalBusiness": (300, 0.05), "Place": (300, 0.05),
}
DOMAINS = {"nl": ("nl",), "de": ("de",), "at": ("de",), "fr": ("fr",), "be": ("nl", "fr"), "ch": ("de", "fr"),
           "lu": ("fr", "de"), "com": ("en",), "ie": ("en",), "uk": ("en",)}
# column names that are not text: a table needs at least 2 other columns filled for >= 50% of its rows
NONTEXT = ("url", "image", "logo", "photo", "video", "sku", "gtin", "mpn", "isbn", "productid", "identifier", "geo",
           "telephone", "email", "fax", "date", "time", "price", "rating", "number", "count", "weight", "duration",
           "sameas", "mainentityofpage")
SKIP_KEYS = {"row_id", "page_url"}

# Stopwords for the language check; a word in two lists says nothing and is dropped. es/it/pt are there to recognise
# tables in those languages (they are skipped), not to download them.
_STOP = {
    "en": "the and of to for with on this that are from by at your you our be or as it will can more all new has have "
          "not we",
    "nl": "de het een en van voor met op dit die zijn uit bij aan naar ook niet wordt deze je uw wij onze meer als door "
          "heeft worden tot maar",
    "fr": "le la les des et du un une pour avec sur est dans par au aux ce cette qui que vous votre nos plus pas sont "
          "ou en de",
    "de": "der die und das ist mit für von den dem ein eine auf zu nicht sich auch im bei des aus wir sie ihr oder "
          "werden wird nach über sind unsere noch",
    "es": "el los las del por con una para que es más y",
    "it": "il di per con che della del una sono gli alla nel",
    "pt": "os do da em para com uma não são",
}
_seen = collections.Counter(w for words in _STOP.values() for w in set(words.split()))
STOPWORDS = {w: lang for lang, words in _STOP.items() for w in words.split() if _seen[w] == 1}


# ---- HTTP and remote zip archives ---------------------------------------------------------------------------------

def fetch(url, start=None, end=None, head=False):
    """bytes start..end (inclusive) of url, or its headers; retries when the server refuses or drops a connection"""
    headers = {"User-Agent": "cleanroom-research-downloader/0.1"}
    if start is not None:
        headers["Range"] = f"bytes={start}-{end}"
    for attempt in range(10):
        try:
            request = urllib.request.Request(url, headers=headers, method="HEAD" if head else "GET")
            with urllib.request.urlopen(request, timeout=180) as response:
                return response.headers if head else response.read()
        except urllib.error.HTTPError as e:
            if e.code in (404, 416):
                raise
            error = e
        except (urllib.error.URLError, ConnectionError, TimeoutError, OSError) as e:
            error = e
        wait = min(60, 5 * (attempt + 1))
        print(f"    ({error}; retrying in {wait}s)", flush=True)
        time.sleep(wait)
    raise RuntimeError(f"giving up on {url}")


def zip_directory(url, wanted=None):
    """{member name: (offset of its local header, compressed size, method)} for a remote zip, read from the zip's
    central directory with range requests; only the names in wanted (all when None)"""
    size = int(fetch(url, head=True)["Content-Length"])
    tail = fetch(url, max(0, size - 65_558), size - 1)
    i = tail.rfind(b"PK\x05\x06")
    _, _, _, _, n, cd_size, cd_offset, _ = struct.unpack_from("<4s4H2LH", tail, i)
    if n == 0xFFFF or cd_size == 0xFFFFFFFF or cd_offset == 0xFFFFFFFF:  # zip64
        j = tail.rfind(b"PK\x06\x06")
        *_, cd_size, cd_offset = struct.unpack_from("<4sQ2H2L4Q", tail, j)
    found, buf, k, pos, end = {}, b"", 0, cd_offset, cd_offset + cd_size
    started, reported = time.time(), 0
    while True:
        if len(buf) - k < (1 << 20) and pos < end:
            nxt = min(end, pos + (16 << 20))
            buf, k = buf[k:] + fetch(url, pos, nxt - 1), 0
            pos = nxt
            if cd_size > (64 << 20) and pos - cd_offset - reported > (64 << 20):
                reported = pos - cd_offset
                print(f"    table of contents: {reported >> 20} of {cd_size >> 20} MB "
                      f"({time.time() - started:.0f}s)", flush=True)
        if len(buf) - k < 46:
            break
        fields = struct.unpack_from("<4s6H3L5H2L", buf, k)
        if fields[0] != b"PK\x01\x02":
            break
        flags, method, csize, usize = fields[3], fields[4], fields[8], fields[9]
        nlen, elen, clen, offset = fields[10], fields[11], fields[12], fields[16]
        name = buf[k + 46:k + 46 + nlen].decode("utf-8" if flags & 0x800 else "cp437")
        if wanted is None or name in wanted:
            extra, e = buf[k + 46 + nlen:k + 46 + nlen + elen], 0
            while e + 4 <= len(extra):  # zip64 sizes and offset
                tag, length = struct.unpack_from("<2H", extra, e)
                if tag == 1:
                    values = list(struct.unpack_from(f"<{length // 8}Q", extra, e + 4))
                    if usize == 0xFFFFFFFF:
                        usize = values.pop(0)
                    if csize == 0xFFFFFFFF:
                        csize = values.pop(0)
                    if offset == 0xFFFFFFFF:
                        offset = values.pop(0)
                e += 4 + length
            found[name] = (offset, csize, method)
            if wanted is not None and len(found) == len(wanted):
                break
        k += 46 + nlen + elen + clen
    return found


def member_chunks(url, entry, limit=None, chunk=4 << 20):
    """the bytes of one zip member, in chunks (deflated members are inflated); at most limit compressed bytes"""
    offset, csize, method = entry
    nlen, elen = struct.unpack_from("<2H", fetch(url, offset, offset + 29), 26)
    pos = offset + 30 + nlen + elen
    end = pos + min(csize, limit or csize)
    inflate = zlib.decompressobj(-15) if method == 8 else None
    while pos < end:
        nxt = min(end, pos + chunk)
        data = fetch(url, pos, nxt - 1)
        pos = nxt
        yield inflate.decompress(data) if inflate else data


# ---- statistics, candidates and archive locations (cached) --------------------------------------------------------

def stats_rows(cls):
    """the class's table statistics, one dict per table, largest tables first"""
    url = f"{BASE}/{cls}/statistics/{cls}_statistics.zip"
    directory = zip_directory(url)
    name = next(n for n in directory if n.startswith("table_statistics/") and n.endswith("_statistics.csv")
                and "_rest" not in n)
    header, rest = None, b""
    for data in member_chunks(url, directory[name], chunk=1 << 20):
        rest += data
        *lines, rest = rest.split(b"\n")
        for line in lines:
            row = next(csv.reader([line.decode("utf-8")]))
            if header is None:
                header = row
            elif row:
                yield dict(zip(header, row))


def tld(host):
    return host.rsplit(".", 1)[-1].lower()


def candidates(cls, min_rows):
    """[(host, rows, split)] for websites with >= min_rows rows, a target-language domain and 2+ text columns"""
    path = CACHE / f"{cls}_candidates_min{min_rows}.tsv"
    if path.exists():
        with open(path, encoding="utf-8") as f:
            return [(h, int(r), s) for h, r, s in csv.reader(f, delimiter="\t")]
    found = []
    for i, row in enumerate(stats_rows(cls)):
        rows = int(row["number_of_rows"])
        if rows < min_rows:
            break
        host = row["host"]
        if tld(host) not in DOMAINS:
            continue
        density = ast.literal_eval(row["column_name_and_density"])
        text = [c for c, d in density.items() if d >= 50 and not any(s in c for s in NONTEXT)]
        if len(text) >= 2:
            found.append((host, rows, "top100" if i < 100 else "minimum3"))
    CACHE.mkdir(parents=True, exist_ok=True)
    with open(path, "w", encoding="utf-8", newline="") as f:
        csv.writer(f, delimiter="\t").writerows(found)
    return found


def member_name(cls, host):
    return f"{cls}_{host}_October2023.json.gz"


def locations(cls, min_rows, hosts):
    """{host: (zip url, (offset, compressed size, method))} for the candidate hosts, from both archives"""
    path = CACHE / f"{cls}_members_min{min_rows}.tsv"
    if path.exists():
        with open(path, encoding="utf-8") as f:
            return {h: (u, (int(o), int(c), int(m))) for h, u, o, c, m in csv.reader(f, delimiter="\t")}
    wanted = {member_name(cls, h): h for h in hosts}
    found = {}
    for split in ("top100", "minimum3"):
        url = f"{BASE}/{cls}/full/{cls}_{split}.zip"
        print(f"  reading the table of contents of {cls}_{split}.zip ...", flush=True)
        try:
            members = zip_directory(url, set(wanted) - {member_name(cls, h) for h in found})
        except urllib.error.HTTPError:
            continue  # some classes have no minimum3 archive
        for name, entry in members.items():
            found[wanted[name]] = (url, entry)
    CACHE.mkdir(parents=True, exist_ok=True)
    with open(path, "w", encoding="utf-8", newline="") as f:
        csv.writer(f, delimiter="\t").writerows((h, u, *e) for h, (u, e) in found.items())
    return found


# ---- one table ----------------------------------------------------------------------------------------------------

def read_table(url, entry):
    """the table's rows (dicts); a table bigger than MAX_BYTES only gives its first rows"""
    gunzip = zlib.decompressobj(31)
    text = b"".join(gunzip.decompress(data) for data in member_chunks(url, entry, limit=MAX_BYTES))
    rows = []
    for line in text.split(b"\n"):
        try:
            rows.append(json.loads(line))
        except ValueError:
            pass  # an empty line, or the last line of a table that was cut
    return [r for r in rows if isinstance(r, dict)]


def flatten(row):
    """{column: text}: nested objects become key_subkey, lists are joined with ' | ', deeper objects give their name"""
    out = {}

    def put(key, value, depth):
        if value is None or key.startswith("@"):
            return
        if isinstance(value, dict):
            if depth >= 1:
                put(key, value.get("name"), depth + 1)
                return
            for sub, v in value.items():
                if not sub.startswith("@"):
                    put(f"{key}_{sub}", v, depth + 1)
            return
        if isinstance(value, list):
            scalars = [str(v).strip() for v in value if v is not None and not isinstance(v, (dict, list))]
            objects = [v for v in value if isinstance(v, dict)]
            if any(scalars):
                put(key, " | ".join(dict.fromkeys(s for s in scalars if s)), depth)
            elif objects:
                names = [o["name"] for o in objects if isinstance(o.get("name"), str) and o["name"].strip()]
                if names:
                    put(key if depth else f"{key}_name", " | ".join(dict.fromkeys(n.strip() for n in names)), depth)
                else:
                    put(key, objects[0], depth)
            return
        text = str(value).strip()
        if text:
            out[key] = text[:MAX_CELL]

    for key, value in row.items():
        if key not in SKIP_KEYS:
            put(key, value, 0)
    return out


def word_values(values):
    return {v.strip().lower() for v in values
            if len(v.strip()) <= LONG_TEXT and kind(v) == "word" and not is_placeholder(v)}


def detect_language(flat_rows):
    """the language with clearly the most stopwords in the table's text, or 'unsure'"""
    hits = collections.Counter()
    for row in flat_rows:
        for value in row.values():
            if not value.startswith("http"):
                hits.update(STOPWORDS[w] for w in re.findall(r"[^\W\d_]+", value.lower()) if w in STOPWORDS)
    ranked = hits.most_common(2) + [("", 0), ("", 0)]
    (best, n), (_, second) = ranked[0], ranked[1]
    return best if n >= 15 and n >= 2 * second else "unsure"


def safe(name):
    return re.sub(r"[^\w.-]+", "_", name).strip("_")


def table_path(lang, cls, host):
    return RAW / lang / "wdc" / cls / f"{safe(host)}.csv"


def keep_rows(flat_rows):
    """rows in the order given, until PER_SITE word values or MAX_ROWS rows; then the columns filled in >= 5% of them"""
    kept, seen = [], set()
    for row in flat_rows:
        kept.append(row)
        seen |= word_values(row.values())
        if len(seen) >= PER_SITE or len(kept) >= MAX_ROWS:
            break
    filled = collections.Counter(k for row in kept for k in row)
    columns, seen_columns = [], set()
    for c, n in filled.most_common():
        values = tuple(row.get(c, "") for row in kept)
        if n >= 0.05 * len(kept) and values not in seen_columns:  # websites often repeat a field (name, workexample_name)
            columns.append(c)
            seen_columns.add(values)
    return kept, columns[:40]


def write_table(path, rows, columns):
    path.parent.mkdir(parents=True, exist_ok=True)
    with open(path, "w", encoding="utf-8", newline="") as f:
        writer = csv.writer(f)
        writer.writerow(columns)
        writer.writerows([row.get(c, "") for c in columns] for row in rows)


def csv_words(path):
    csv.field_size_limit(sys.maxsize)
    with open(path, encoding="utf-8", newline="") as f:
        reader = csv.reader(f)
        next(reader, None)
        return word_values(v for row in reader for v in row)


# ---- main ---------------------------------------------------------------------------------------------------------

INVENTORY_FIELDS = ["status", "lang", "class", "host", "rows_in_corpus", "rows_kept", "columns", "site_words",
                    "new_words", "lang_total", "note"]


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("--dry-run", action="store_true", help="only count candidate websites, download nothing")
    parser.add_argument("--target", type=int, default=TARGET, help=f"word values per language (default {TARGET:,})")
    parser.add_argument("--langs", default=",".join(LANGS))
    parser.add_argument("--classes", default=",".join(CLASSES))
    args = parser.parse_args()
    langs = args.langs.split(",")
    classes = args.classes.split(",")

    queues = {}
    print("candidate websites (statistics, cached in data/wdc_cache/):")
    for cls in classes:
        min_rows, share = CLASSES[cls]
        found = candidates(cls, min_rows)
        by_group = collections.Counter("/".join(DOMAINS[tld(h)]) for h, _, _ in found)
        print(f"  {cls:14} >= {min_rows:>5} rows, max {share:4.0%}: " + ", ".join(
            f"{g} {n}" for g, n in sorted(by_group.items(), key=lambda x: -x[1])), flush=True)
        queue = [h for h, _, _ in found]
        random.Random(f"{SEED}-{cls}").shuffle(queue)
        queues[cls] = (queue, {h: rows for h, rows, _ in found})
    if args.dry_run:
        return

    # resume: what the inventory already has
    words = {lang: set() for lang in langs}
    contrib = collections.Counter()
    done = set()
    if INVENTORY.exists():
        with open(INVENTORY, encoding="utf-8", newline="") as f:
            for row in csv.DictReader(f, delimiter="\t"):
                done.add((row["class"], row["host"]))
                if row["status"] == "kept" and row["lang"] in words:
                    new = csv_words(table_path(row["lang"], row["class"], row["host"])) - words[row["lang"]]
                    words[row["lang"]] |= new
                    contrib[row["lang"], row["class"]] += len(new)
        print("resuming: " + ", ".join(f"{lang} {len(w):,}" for lang, w in words.items()), flush=True)
    RAW.mkdir(parents=True, exist_ok=True)
    new_file = not INVENTORY.exists()
    inventory_file = open(INVENTORY, "a", encoding="utf-8", newline="")
    inventory = csv.DictWriter(inventory_file, INVENTORY_FIELDS, delimiter="\t")
    if new_file:
        inventory.writeheader()

    def needs(lang, cls):
        share = CLASSES[cls][1]
        total = len(words[lang])
        return total < args.target and (contrib[lang, cls] == 0 or contrib[lang, cls] < share * total)

    located = {}
    active = list(classes)
    while active and any(len(words[lang]) < args.target for lang in langs):
        for cls in list(active):
            queue, rows_of = queues[cls]
            host, possible = None, []
            while queue:
                h = queue.pop()
                if (cls, h) in done:
                    continue
                possible = [lang for lang in DOMAINS[tld(h)] if lang in langs and needs(lang, cls)]
                if possible:
                    host = h
                    break
            if host is None:
                active.remove(cls)
                continue
            done.add((cls, host))
            record = {"class": cls, "host": host, "rows_in_corpus": rows_of[host], "lang": "", "note": ""}
            if cls not in located:
                located[cls] = locations(cls, CLASSES[cls][0], list(rows_of))
            if host not in located[cls]:
                inventory.writerow({**record, "status": "skipped", "note": "not found in the archives"})
                continue
            try:
                rows = read_table(*located[cls][host])
            except Exception as e:  # a broken member or a server that keeps failing: note it and go on
                inventory.writerow({**record, "status": "skipped", "note": f"download failed: {e}"})
                inventory_file.flush()
                continue
            random.Random(f"{SEED}-{host}").shuffle(rows)
            flat = [f for f in (flatten(r) for r in rows) if f]
            lang = detect_language(flat[:300])
            record["lang"] = lang
            if lang not in possible:
                inventory.writerow({**record, "status": "skipped", "note": f"language {lang}, wanted "
                                                                           f"{'/'.join(possible)}"})
                inventory_file.flush()
                continue
            kept, columns = keep_rows(flat)
            path = table_path(lang, cls, host)
            write_table(path, kept, columns)
            site = csv_words(path)
            new = site - words[lang]
            words[lang] |= new
            contrib[lang, cls] += len(new)
            inventory.writerow({**record, "status": "kept", "rows_kept": len(kept), "columns": len(columns),
                                "site_words": len(site), "new_words": len(new), "lang_total": len(words[lang])})
            inventory_file.flush()
            print(f"  {lang} {cls:14} {host[:40]:40} rows {len(kept):>6,}  words {len(site):>5,}  "
                  f"new {len(new):>5,}  {lang} total {len(words[lang]):>7,}", flush=True)
            time.sleep(0.2)
    inventory_file.close()

    print("\nword values per language, and what each class gave:")
    for lang in langs:
        parts = ", ".join(f"{cls} {contrib[lang, cls]:,} ({contrib[lang, cls] / max(1, len(words[lang])):.0%})"
                          for cls in classes if contrib[lang, cls])
        print(f"  {lang}: {len(words[lang]):,}  [{parts}]")
    short = [lang for lang in langs if len(words[lang]) < args.target]
    if short:
        print(f"below the target: {', '.join(short)} (candidates ran out, or the class shares stopped Product, "
              f"LocalBusiness and Place). Lower a class's minimum rows in CLASSES to get more websites.")


if __name__ == "__main__":
    main()
