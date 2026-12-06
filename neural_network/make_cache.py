"""Decode Tiny ImageNet once into uint8 arrays (cache/tiny_{train,val}.npz) for fast GPU-side training.

  python make_cache.py                      # downloads the dataset with kagglehub if needed
  python make_cache.py D:/datasets/tiny     # or use an already-downloaded copy
"""
import os, sys
import numpy as np
from PIL import Image
from concurrent.futures import ThreadPoolExecutor
from train import build_splits, class_names_for, download

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.expanduser("~/.cache/kagglehub/datasets/akash2sharma/tiny-imagenet/versions/1")


def load(p):
    with Image.open(p) as im:
        im = im.convert("RGB")
        if im.size != (64, 64):
            im = im.resize((64, 64), Image.BICUBIC)
        return np.asarray(im)


def build_cache(root=None):
    root = root or (ROOT if os.path.isdir(ROOT) else download("tiny"))
    train, val, classes = build_splits(root, 0.05, None, 42)
    names = class_names_for(root, classes)
    os.makedirs(os.path.join(HERE, "cache"), exist_ok=True)
    for split, items in (("train", train), ("val", val)):
        with ThreadPoolExecutor(16) as ex:
            x = np.stack(list(ex.map(load, [p for p, _ in items], chunksize=256)))
        y = np.array([l for _, l in items], dtype=np.int16)
        np.savez(os.path.join(HERE, "cache", f"tiny_{split}.npz"), x=x, y=y, classes=np.array(classes),
                 names=np.array(names))
        print(split, x.shape, y.shape)


if __name__ == "__main__":
    build_cache(sys.argv[1] if len(sys.argv) > 1 else None)
