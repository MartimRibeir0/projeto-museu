"""Test a trained network on your own images.

  python predict.py photo.jpg other.png          # top-5 guesses for each image
  python predict.py some_folder/                 # every image in a folder
  python predict.py                              # 10 random validation images, with the true label
  python predict.py --random 50                  # 50 random validation images
  python predict.py --ckpt runs/tiny_resnet18/best.pt cat.jpg   # use a different checkpoint
  python predict.py --ckpt runs/experiments/T4_ft_aug/best.pt cat.jpg   # a model from experiments.py
"""
import argparse, os, random, sys

import torch
import torch.nn.functional as F
from PIL import Image
from torchvision import transforms as T

from train import IMG_EXT, build_model, build_splits, make_transforms

DEFAULT_CKPT = "runs/pretrained/vit_base_patch16_224.augreg2_in21k_ft_in1k/best.pt"
if not os.path.exists(DEFAULT_CKPT):
    DEFAULT_CKPT = "runs/finetune/tiny_resnet18/best.pt"
DATA_ROOT = os.path.expanduser("~/.cache/kagglehub/datasets/akash2sharma/tiny-imagenet/versions/1")


def load(ckpt_path, device):
    ck = torch.load(ckpt_path, map_location="cpu", weights_only=False)
    cfg = ck["config"]
    if "timm_name" in cfg:  # pretrained model fine-tuned by finetune.py: trained on 64px images upscaled
        import timm
        model = timm.create_model(cfg["timm_name"], num_classes=len(ck["classes"]), img_size=cfg["img_size"])
        size, mean, std = cfg["img_size"], torch.tensor(cfg["mean"]).view(3, 1, 1), torch.tensor(cfg["std"]).view(3, 1, 1)
        base = T.Compose([T.Resize(64), T.CenterCrop(64), T.ToTensor()])
        tf = lambda im: (F.interpolate(base(im)[None], size=(size, size), mode="bicubic",
                                       align_corners=False)[0].clamp(0, 1) - mean) / std
        cfg = dict(cfg, model=cfg["timm_name"])
    elif cfg.get("arch") in ("model_s", "model_t"):  # trained by experiments.py on 64px images
        from experiments import build_model as build_experiment_model
        model = build_experiment_model(cfg, len(ck["classes"]), pretrained=False)
        size, mean, std = cfg["img_size"], torch.tensor(cfg["mean"]).view(3, 1, 1), torch.tensor(cfg["std"]).view(3, 1, 1)
        base = T.Compose([T.Resize(64), T.CenterCrop(64), T.ToTensor()])
        tf = lambda im: (F.interpolate(base(im)[None], size=(size, size), mode="bilinear",
                                       align_corners=False)[0] - mean) / std
        cfg = dict(cfg, model=f"{cfg['name']} ({'ResNet-18 transfer' if cfg['arch'] == 'model_t' else 'Model S'})")
    else:
        model = build_model(cfg["model"], len(ck["classes"]), cfg["img_size"])
        _, tf = make_transforms(cfg["img_size"])
    model.load_state_dict(ck["model"])
    model.to(device).eval()
    print(f"Loaded {ckpt_path}: {cfg['model']}, {len(ck['classes'])} classes, "
          f"img {cfg['img_size']}, val top-1 {ck.get('best_acc', 0):.2%}\n")
    return model, tf, ck["classes"], ck["class_names"]


def image_paths(args):
    out = []
    for p in args:
        if os.path.isdir(p):
            out += sorted(os.path.join(dp, f) for dp, _, fns in os.walk(p)
                          for f in fns if os.path.splitext(f)[1].lower() in IMG_EXT)
        else:
            out.append(p)
    return out


@torch.no_grad()
def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("images", nargs="*", help="image files or folders")
    ap.add_argument("--ckpt", default=DEFAULT_CKPT)
    ap.add_argument("--random", type=int, default=10, help="how many validation images to test when none are given")
    ap.add_argument("--data-dir", default=DATA_ROOT)
    ap.add_argument("--top", type=int, default=5)
    args = ap.parse_args()

    device = "cuda" if torch.cuda.is_available() else "cpu"
    model, tf, classes, names = load(args.ckpt, device)

    if args.images:
        items = [(p, None) for p in image_paths(args.images)]
    else:
        _, val, val_classes = build_splits(args.data_dir, 0.05, None, 42)
        items = [(p, val_classes[y]) for p, y in random.sample(val, min(args.random, len(val)))]
        print()

    correct = 0
    for path, true in items:
        try:
            with Image.open(path) as im:
                x = tf(im.convert("RGB")).unsqueeze(0).to(device)
        except Exception as e:
            print(f"{path}: could not open ({e})")
            continue
        probs = model(x).softmax(1)[0]
        p, idx = probs.topk(args.top)
        guesses = [classes[i] for i in idx.tolist()]
        line = os.path.basename(path)
        if true is not None:
            ok = guesses[0] == true
            correct += ok
            line += f"  [true: {names[classes.index(true)]}]  {'OK' if ok else 'WRONG'}"
        print(line)
        for pi, i in zip(p.tolist(), idx.tolist()):
            print(f"    {pi:6.1%}  {names[i]}")

    if items and items[0][1] is not None:
        print(f"\nTop-1 correct: {correct}/{len(items)}")


if __name__ == "__main__":
    main()
