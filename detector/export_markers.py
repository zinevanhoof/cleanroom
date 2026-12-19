"""Export the research corpus's placeholder spellings as the worker's list of known markers
(backend/cleanroom-app/src/main/resources/placeholder-markers.txt, one spelling per line).

The worker compares values on a key (DuckDB macro marker_key in DisguisedNullsCandidateFinder): for a value with a letter,
lower-case without accents and without anything but letters and digits ("N.v.t." and "nvt" share the key "nvt"); a
value without letters is compared lower-cased as it is ("-1" must not become "1"). This script writes one spelling per
key (the shortest, then alphabetical) and leaves out keys the worker would drop anyway: shorter than 3 characters,
except the common abbreviations below (two-letter keys like "br", "nz" or "so" are also country codes and words).

Sources: placeholders_generated_all.tsv and data/build/placeholders_split.tsv (every side: train, test, left out; the
worker wants every concept, the split is only for measuring the detector).

  python3 export_markers.py
"""
import csv
import re
import unicodedata
from pathlib import Path

HERE = Path(__file__).resolve().parent
OUT = HERE.parent / "backend" / "cleanroom-app" / "src" / "main" / "resources" / "placeholder-markers.txt"
SOURCES = (HERE / "placeholders_generated_all.tsv", HERE / "data" / "build" / "placeholders_split.tsv")
SHORT_KEYS = {"na", "nb", "nd", "nn", "nv"}  # n/a, niet bekend, no data / non déterminé, nomen nescio, niet vermeld


def key(value):
    """as the worker's marker_key (DuckDB strip_accents and regexp_replace), close enough to pick spellings"""
    if re.search(r"[^\W\d_]", value):
        stripped = "".join(c for c in unicodedata.normalize("NFKD", value.lower()) if not unicodedata.combining(c))
        return re.sub(r"[\W_]", "", stripped)
    return value.lower()


def main():
    spellings = set()
    for path in SOURCES:
        with open(path, encoding="utf-8", newline="") as f:
            for row in csv.DictReader(f, delimiter="\t"):
                value = " ".join(row["value"].split())
                if value:
                    spellings.add(value)
    by_key = {}
    for value in sorted(spellings, key=lambda v: (len(v), v)):
        k = key(value)
        if k and (len(k) >= 3 or k in SHORT_KEYS):
            by_key.setdefault(k, value)
    OUT.write_text("".join(v + "\n" for v in sorted(by_key.values())), encoding="utf-8")
    print(f"{len(spellings):,} spellings, {len(by_key):,} keys kept -> {OUT}")


if __name__ == "__main__":
    main()
