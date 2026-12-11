"""Trim a static model's vocabulary to the pieces Dutch, French, German and English text can use, and write a detector
that uses the trimmed model (same weights, other model path).

A piece stays when it is a special token ([PAD], [UNK]), a single character of any script (so any text can still be
split, just more coarsely), has no letters (punctuation, digits), or is spelled only with lower-case letters of the
nl/fr/de/en alphabets (a-z, é è ê ë à â ä ç î ï ô ö û ù ü ÿ œ æ ß, and the Dutch stress accents á í ó ú). Pieces with
upper-case letters go: the detector lower-cases every value first, so they are never used.

The tokenizer (Unigram) keeps the remaining pieces with their original probabilities, in their original order, so a
text whose pieces all survive is split exactly as before and gets exactly the same vector; a text that needed a removed
piece is split into smaller pieces. The vector table keeps the same rows in the same order.

  python3 trim_vocab.py
  python3 trim_vocab.py --model models/potion-qwen4b-tables --detector models/detector-qwen4b-final/detector.json
Writes models/<model>-nlfrdeen/ and models/<detector folder>-nlfrdeen/detector.json; the detector refers to the
model by a path relative to its own folder (../<model>-nlfrdeen).
"""
import argparse
import json
import os
import shutil
from pathlib import Path

import numpy as np
from safetensors.numpy import load_file, save_file

HERE = Path(__file__).resolve().parent
ALPHABET = set("abcdefghijklmnopqrstuvwxyz" "éèêëàâäçîïôöûùüÿœæß" "áíóú")


def keep(piece, special):
    if piece in special:
        return True
    text = piece.replace("▁", "")  # the word-start marker is not a letter
    letters = [ch for ch in text if ch.isalpha()]
    if len(text) <= 1 or not letters:
        return True
    return all(ch in ALPHABET for ch in letters)  # upper-case letters are not in ALPHABET


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("--model", default=str(HERE / "models" / "potion-qwen4b-tables"))
    parser.add_argument("--detector", default=str(HERE / "models" / "detector-qwen4b-final" / "detector.json"))
    args = parser.parse_args()
    model, detector_path = Path(args.model), Path(args.detector)
    out = model.with_name(model.name + "-nlfrdeen")

    tokenizer = json.loads((model / "tokenizer.json").read_text())
    vocab = tokenizer["model"]["vocab"]
    special = {t["content"] for t in tokenizer["added_tokens"]}
    kept = [i for i, (piece, _) in enumerate(vocab) if keep(piece, special)]
    new_id = {old: new for new, old in enumerate(kept)}

    tokenizer["model"]["vocab"] = [vocab[i] for i in kept]
    tokenizer["model"]["unk_id"] = new_id[tokenizer["model"]["unk_id"]]
    for token in tokenizer["added_tokens"]:
        token["id"] = new_id[token["id"]]
    table = load_file(str(model / "model.safetensors"))["embeddings"]

    out.mkdir(parents=True, exist_ok=True)
    (out / "tokenizer.json").write_text(json.dumps(tokenizer, ensure_ascii=False))
    save_file({"embeddings": np.ascontiguousarray(table[kept])}, str(out / "model.safetensors"))
    for name in ("config.json", "modules.json", "README.md"):
        if (model / name).exists():
            shutil.copy(model / name, out / name)
    print(f"{len(kept):,} of {len(vocab):,} pieces kept ({len(kept) / len(vocab):.0%}) -> {out}")

    detector = json.loads(detector_path.read_text())
    detector_out = detector_path.parent.with_name(detector_path.parent.name + "-nlfrdeen") / "detector.json"
    # relative to the detector's folder, so the detector and its model can be copied together (e.g. into an image)
    detector["embedding"]["models"] = [os.path.relpath(out, detector_out.parent)]
    detector["embedding"]["vocabulary"] = "trimmed to nl/fr/de/en by trim_vocab.py"
    detector_out.parent.mkdir(parents=True, exist_ok=True)
    detector_out.write_text(json.dumps(detector, indent=1))
    print(f"detector with the trimmed model -> {detector_out}")


if __name__ == "__main__":
    main()
