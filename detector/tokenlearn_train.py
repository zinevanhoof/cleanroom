"""Step 2 of 2: Tokenlearn, starting from Potion (minishlab/potion-multilingual-128M), on the featurized corpus.

This is tokenlearn.train (tokenlearn 0.2.1): the featurized files are read with tokenlearn.utils.collect_means_and_texts,
trained with tokenlearn.train.train_model (PCA on the targets, the last 10K texts as validation, then
tokenlearn.pretrain.train_supervised: MSE, AdamW lr 1e-3, batch 256, validation every 1000 steps, early stopping with
patience 5) and saved with save_pretrained. What differs:
  1. The student is Potion (StaticModel.from_pretrained), not a fresh distill: tokenlearn.train always distills its
     --model-name first, which would give the student Qwen's tokenizer. So there is no create_vocab and no distill.
  2. The targets are reduced to --pca-dims here, with a PCA fitted on a sample and applied file by file: 1.2M Qwen3-4B
     vectors (2560-d, about 12 GB) do not fit through one PCA in 30 GB of RAM. train_model's own PCA then only centres
     and rotates the reduced targets, so its log line says an explained variance of 1.00; the real one is logged here.
     The targets are also scaled to unit variance: train_supervised only counts a validation improvement larger than
     1e-4 (absolute), and Qwen's normalised vectors give losses around 0.002, so it would stop after 5 checks. The
     output layer is linear, so the scale changes the loss numbers, not what the static vectors learn.
  3. Three things Potion needs (found in an earlier bge-m3 run, see README.md):
     - Potion has all-zero rows. StaticModelFineTuner divides every row by its norm and 0/0 would make every batch NaN,
       so those rows get a tiny vector.
     - The linear layer that maps the student's mean to the teacher's PCA space starts at its least-squares fit
       instead of at random, so the first steps do not scramble Potion's vectors. The fit's R^2 is logged: how much of
       the teacher's targets Potion explains before training.
     - train_supervised builds the new model without Potion's normalize setting; it is switched on again before saving.
  4. The student sees lower-cased texts, because the detector lower-cases values before embedding them (the teacher saw
     the original casing).

  python3 tokenlearn_train.py              # data/featurized/Qwen_Qwen3-Embedding-4B -> models/potion-qwen4b-tables
  python3 tokenlearn_train.py --data-path data/featurized/BAAI_bge-m3 --save-path models/potion-bgem3-tables
The result loads like any Model2Vec model: StaticModel.from_pretrained("models/potion-qwen4b-tables").

Needs PyTorch with CUDA (your user packages), model2vec, tokenlearn and scikit-learn; the model2vec and tokenlearn
packages go in without their dependencies so they cannot replace your PyTorch:
  python3 -m pip install --user scikit-learn
  python3 -m pip install --user --no-deps model2vec tokenlearn skeletoken
  python3 -m pip check          # install what it lists, one by one, never torch
"""
import argparse
import logging
from pathlib import Path

import numpy as np
import torch
import tokenlearn.pretrain as pretrain
import tokenlearn.train as tokenlearn_train
from model2vec import StaticModel
from sklearn.decomposition import PCA
from tokenlearn.utils import collect_means_and_texts

HERE = Path(__file__).resolve().parent
POTION = "minishlab/potion-multilingual-128M"
PCA_SAMPLE = 200_000   # vectors the PCA is fitted on
LSQ_SAMPLE = 200_000   # texts the least-squares start is fitted on

logger = logging.getLogger(__name__)


def load_targets(paths, pca_dims, seed):
    """texts and their targets reduced to pca_dims; read with tokenlearn's own collect_means_and_texts, file by file"""
    rng = np.random.default_rng(seed)
    per_file = max(1, PCA_SAMPLE // max(1, len(paths)))
    sample = []
    for path in paths:  # pass 1: a sample of the vectors for the PCA
        _, vectors = collect_means_and_texts([path])
        if len(vectors):
            sample.append(vectors[rng.choice(len(vectors), min(per_file, len(vectors)), replace=False)])
    sample = np.concatenate(sample)
    pca = PCA(n_components=pca_dims, random_state=seed).fit(sample)
    logger.info(f"Explained variance of target embeddings: {pca.explained_variance_ratio_.sum():.2f} "
                f"({pca_dims} of {sample.shape[1]} dimensions, PCA fitted on {len(sample):,} vectors)")
    texts, targets = [], []
    for path in paths:  # pass 2: every text, its vector reduced
        file_texts, vectors = collect_means_and_texts([path])
        if len(vectors):
            texts.extend(file_texts)
            targets.append(pca.transform(vectors).astype(np.float32))
    targets = np.concatenate(targets)
    # unit variance per dimension on average: train_supervised only counts a validation improvement above 1e-4
    # (absolute), and normalised teacher vectors (Qwen) give an MSE around 0.002 where every real improvement is smaller
    scale = float(np.sqrt((targets ** 2).mean()))
    logger.info(f"targets scaled by 1/{scale:.4f} to unit variance (only the loss scale changes)")
    return texts, targets / scale


def potion_student():
    """Potion with its all-zero rows replaced by a tiny vector (StaticModelFineTuner normalises every row)"""
    model = StaticModel.from_pretrained(POTION)
    vectors = model.embedding.astype(np.float32).copy()
    zero = np.linalg.norm(vectors, axis=1) == 0
    vectors[zero] = np.random.default_rng(0).normal(size=(zero.sum(), vectors.shape[1])).astype(np.float32) * 1e-6
    logger.info(f"{zero.sum()} all-zero rows in Potion replaced by a tiny vector")
    return StaticModel(vectors=vectors, tokenizer=model.tokenizer, config=model.config)


def least_squares_start(model, dataset, seed):
    """[weights; bias] of the linear map from the student's mean (= mean of the raw token vectors, which is what
    StaticModelFineTuner computes before training) to the dataset's targets"""
    rng = np.random.default_rng(seed)
    idx = rng.choice(len(dataset), min(LSQ_SAMPLE, len(dataset)), replace=False)
    vectors = model.embedding.astype(np.float32)
    x = np.stack([vectors[dataset.tokenized_texts[i]].mean(0) if dataset.tokenized_texts[i]
                  else np.zeros(vectors.shape[1], np.float32) for i in idx])
    x = np.hstack([x, np.ones((len(x), 1), np.float32)])
    y = dataset.targets[idx].numpy()
    beta, *_ = np.linalg.lstsq(x, y, rcond=None)
    r2 = 1 - ((x @ beta - y) ** 2).sum() / ((y - y.mean(0)) ** 2).sum()
    logger.info(f"least-squares start: R^2 {r2:.2f} of the teacher's targets from Potion's means ({len(idx):,} texts)")
    return beta.astype(np.float32)


def use_least_squares_start(seed):
    """make tokenlearn.train.train_model start the linear layer at its least-squares fit (train_model calls
    train_supervised, which builds a StaticModelFineTuner; both are looked up in their modules at call time)"""
    original_train_supervised = tokenlearn_train.train_supervised
    original_fine_tuner = pretrain.StaticModelFineTuner

    def train_supervised(train_dataset, validation_dataset, model, **kwargs):
        beta = least_squares_start(model, train_dataset, seed)

        class WarmStart(original_fine_tuner):
            def __init__(self, vectors, out_dim, pad_id):
                super().__init__(vectors, out_dim, pad_id)
                with torch.no_grad():
                    self.out_layer.weight.copy_(torch.from_numpy(beta[:-1].T.copy()))
                    self.out_layer.bias.copy_(torch.from_numpy(beta[-1].copy()))

        pretrain.StaticModelFineTuner = WarmStart
        try:
            return original_train_supervised(train_dataset=train_dataset, validation_dataset=validation_dataset,
                                             model=model, **kwargs)
        finally:
            pretrain.StaticModelFineTuner = original_fine_tuner

    tokenlearn_train.train_supervised = train_supervised


def main():
    parser = argparse.ArgumentParser(description="Train a Model2Vec model from Potion using tokenlearn.")
    parser.add_argument("--data-path", default=str(HERE / "data" / "featurized" / "Qwen_Qwen3-Embedding-4B"),
                        help="folder with featurize_qwen.py's feature_<i>.json/.npy files")
    parser.add_argument("--save-path", default=str(HERE / "models" / "potion-qwen4b-tables"))
    parser.add_argument("--device", default="cuda")
    parser.add_argument("--pca-dims", type=int, default=256,
                        help="dimensions the targets are reduced to (tokenlearn's default, also Potion's size)")
    parser.add_argument("--seed", type=int, default=42)
    args = parser.parse_args()
    logging.basicConfig(level=logging.INFO)
    for noisy in ("httpx", "httpx2", "huggingface_hub"):  # one log line per downloaded file otherwise
        logging.getLogger(noisy).setLevel(logging.WARNING)

    paths = sorted(Path(args.data_path).glob("*.json"))  # as tokenlearn.train
    if not paths:
        raise SystemExit(f"no feature_<i>.json files in {args.data_path}: run featurize_qwen.py first")
    texts, targets = load_targets(paths, args.pca_dims, args.seed)
    logger.info(f"{len(texts):,} texts, targets {targets.shape}")
    texts = [t.lower() for t in texts]

    model = potion_student()
    use_least_squares_start(args.seed)
    trained = tokenlearn_train.train_model(model, texts, targets, device=args.device, pca_dims=args.pca_dims)
    trained.normalize = True  # Potion normalises its output; train_supervised does not carry that over
    trained.save_pretrained(args.save_path)
    logger.info(f"saved {args.save_path}")


if __name__ == "__main__":
    main()
