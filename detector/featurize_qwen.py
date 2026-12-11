"""Step 1 of 2: featurize the corpus with a Sentence Transformers teacher, in Tokenlearn's own output format.

This is tokenlearn.featurize (tokenlearn 0.2.1) with as little changed as possible. Kept: the batching, a
feature_<i>.json (texts) + feature_<i>.npy (vectors) pair every 32 batches, the resume rule (batches up to the
highest saved feature_<i> are skipped) and the text truncation, so tokenlearn.utils.collect_means_and_texts reads the
output as it is. Changed:
  1. Texts come from a text file, one per line (data/build/tokenlearn_texts.txt), not from a Hugging Face dataset.
     They are shuffled first with a fixed seed: the file is sorted by frequency, and tokenlearn.train takes the last
     10K texts as its validation set.
  2. The target is the teacher's own sentence embedding (model.encode: for Qwen3-Embedding last-token pooling plus
     normalisation), not tokenlearn's mean of the token embeddings, which is not how a last-token model embeds text.
     --pooling token-mean gives tokenlearn's original target; use that for bge-m3, as tokenlearn itself would.
  3. A batch of --batch-size texts (tokenlearn: 32) goes to encode in GPU batches of --encode-batch-size (Sentence
     Transformers sorts each batch by length first, so short values are not padded to long ones), and the model loads
     in bfloat16 with left padding, as the Qwen3-Embedding model card does. That matters for a 4B model on 12 GB.
No prompt is added: these are the document-side embeddings. --prompt "Instruct: ...\\nQuery:" tries the query side.

  python3 featurize_qwen.py --max-means 200000      # pilot: speed and GPU memory on the first 200K texts
  python3 featurize_qwen.py                         # all texts (Qwen/Qwen3-Embedding-4B); run again to resume
  python3 featurize_qwen.py --model-name BAAI/bge-m3 --pooling token-mean --dtype float16    # bge-m3 comparison
Output: data/featurized/<model name>/feature_<i>.json and .npy. Qwen3-4B vectors have 2560 dimensions (10 KB per text
in float32, about 12 GB for 1.2M texts). If the GPU runs out of memory, lower --encode-batch-size.

Needs PyTorch with CUDA (your user packages) and sentence-transformers, installed without its dependencies so it
cannot replace your PyTorch:
  python3 -m pip install --user --no-deps sentence-transformers
  python3 -m pip check          # install what it lists, one by one, never torch
"""
import argparse
import json
import logging
import random
from itertools import batched
from pathlib import Path

import numpy as np
import torch
from sentence_transformers import SentenceTransformer
from tqdm import tqdm

_SAVE_EVERY = 32
HERE = Path(__file__).resolve().parent

logger = logging.getLogger(__name__)


def featurize(texts, model, output_dir, max_means, batch_size, pooling, prompt, encode_batch_size):
    """tokenlearn.featurize.featurize, reading a list of texts and with the target chosen by pooling"""
    output_dir_path = Path(output_dir)
    output_dir_path.mkdir(parents=True, exist_ok=True)

    # tokenlearn's resume rule
    largest_batch = max([int(x.stem.split("_")[1]) for x in output_dir_path.glob("*.json")], default=0)
    if largest_batch:
        logger.info(f"Resuming from batch {largest_batch}, skipping previous batches.")

    out_texts, embeddings = [], []
    tokenizer = model.tokenizer
    i = 0
    total = (min(len(texts), max_means) + batch_size - 1) // batch_size
    for i, batch in tqdm(enumerate(batched(texts, batch_size)), total=total):
        if i * batch_size >= max_means:
            logger.info(f"Reached maximum number of means: {max_means}")
            break
        if largest_batch and i <= largest_batch:
            continue
        batch = list(batch)
        if pooling == "token-mean":  # tokenlearn's target: the mean of the token embeddings without the first and last
            token_embeddings = model.encode(batch, output_value="token_embeddings", show_progress_bar=False,
                                            batch_size=encode_batch_size)
            vectors = [e[1:-1].float().mean(axis=0).cpu().numpy() for e in token_embeddings]
        else:                        # the teacher's own embedding
            vectors = model.encode(batch, batch_size=encode_batch_size, prompt=prompt, convert_to_numpy=True,
                                   show_progress_bar=False)
        for text, vector in zip(batch, vectors):
            out_texts.append(_truncate_text(tokenizer, text))
            embeddings.append(np.asarray(vector, dtype=np.float32))
        if i and i % _SAVE_EVERY == 0:
            json.dump(out_texts, open(output_dir_path / f"feature_{i}.json", "w"), indent=4)
            np.save(output_dir_path / f"feature_{i}.npy", embeddings)
            out_texts, embeddings = [], []
    if out_texts:
        json.dump(out_texts, open(output_dir_path / f"feature_{i}.json", "w"), indent=4)
        np.save(output_dir_path / f"feature_{i}.npy", embeddings)


def _truncate_text(tokenizer, text):
    """Truncate text to fit the tokenizer's maximum length (tokenlearn.featurize._truncate_text)."""
    tokens = tokenizer.encode(text, truncation=True, max_length=tokenizer.model_max_length)
    return tokenizer.decode(tokens, skip_special_tokens=True)


def main():
    parser = argparse.ArgumentParser(description="Featurize texts using a sentence transformer.")
    parser.add_argument("--model-name", default="Qwen/Qwen3-Embedding-4B", help="the teacher (Sentence Transformers)")
    parser.add_argument("--texts", default=str(HERE / "data" / "build" / "tokenlearn_texts.txt"),
                        help="text file, one text per line")
    parser.add_argument("--output-dir", default=None, help="default: data/featurized/<model name>")
    parser.add_argument("--max-means", type=int, default=None, help="featurize at most this many texts (default: all)")
    parser.add_argument("--batch-size", type=int, default=2048,
                        help="texts per encode call (a file is saved every 32 of these)")
    parser.add_argument("--encode-batch-size", type=int, default=128, help="texts per GPU batch")
    parser.add_argument("--pooling", choices=("sentence", "token-mean"), default="sentence",
                        help="sentence: the teacher's own embedding; token-mean: tokenlearn's original target")
    parser.add_argument("--dtype", choices=("bfloat16", "float16", "float32"), default="bfloat16")
    parser.add_argument("--attn-implementation", default="sdpa",
                        help="sdpa (PyTorch, default), flash_attention_2 (needs the flash-attn package) "
                             "or a Hub kernel such as kernels-community/flash-attn2 (needs the kernels package)")
    parser.add_argument("--prompt", default=None, help="text put before every input (query side); default none")
    parser.add_argument("--seed", type=int, default=42, help="seed for shuffling the texts")
    args = parser.parse_args()
    logging.basicConfig(level=logging.INFO)

    output_dir = args.output_dir or str(HERE / "data" / "featurized" / args.model_name.replace("/", "_"))
    with open(args.texts, encoding="utf-8") as f:
        texts = [line.rstrip("\n") for line in f if line.strip()]
    random.Random(args.seed).shuffle(texts)
    logger.info(f"{len(texts):,} texts from {args.texts}, writing to {output_dir}")

    # left padding for last-token pooling (Qwen3-Embedding model card); token-mean keeps the model's own padding,
    # because Sentence Transformers trims token embeddings at the end, which assumes right padding
    padding = {"padding_side": "left"} if args.pooling == "sentence" else {}
    model_kwargs = {"dtype": getattr(torch, args.dtype), "attn_implementation": args.attn_implementation}
    try:  # Sentence Transformers 6 calls it processor_kwargs, older versions tokenizer_kwargs
        model = SentenceTransformer(args.model_name, device="cuda", model_kwargs=model_kwargs, processor_kwargs=padding)
    except TypeError:
        model = SentenceTransformer(args.model_name, device="cuda", model_kwargs=model_kwargs, tokenizer_kwargs=padding)
    featurize(texts, model, output_dir, args.max_means or len(texts), args.batch_size, args.pooling, args.prompt,
              args.encode_batch_size)


if __name__ == "__main__":
    main()
