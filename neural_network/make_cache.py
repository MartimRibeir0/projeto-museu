"""Decode Tiny ImageNet once into uint8 arrays (cache/tiny_{train,val}.npz) for fast GPU-side training."""
import os, sys
import numpy as np
from PIL import Image
from concurrent.futures import ThreadPoolExecutor
from train import build_splits, class_names_for

ROOT = os.path.expanduser("~/.cache/kagglehub/datasets/akash2sharma/tiny-imagenet/versions/1")

def load(p):
    with Image.open(p) as im:
        im = im.convert("RGB")
        if im.size != (64, 64):
            im = im.resize((64, 64), Image.BICUBIC)
        return np.asarray(im)

if __name__ == "__main__":
    root = sys.argv[1] if len(sys.argv) > 1 else ROOT
    train, val, classes = build_splits(root, 0.05, None, 42)
    names = class_names_for(root, classes)
    for split, items in (("train", train), ("val", val)):
        with ThreadPoolExecutor(16) as ex:
            x = np.stack(list(ex.map(load, [p for p, _ in items], chunksize=256)))
        y = np.array([l for _, l in items], dtype=np.int16)
        np.savez(f"cache/tiny_{split}.npz", x=x, y=y, classes=np.array(classes), names=np.array(names))
        print(split, x.shape, y.shape)
