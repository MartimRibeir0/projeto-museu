import argparse, math, os, random, re, sys, time
from collections import Counter, defaultdict

import torch
import torch.nn as nn
import torchvision.models as tvm
from PIL import Image
from torch.utils.data import DataLoader, Dataset
from torchvision import transforms as T

KAGGLE_IDS = {"tiny": "akash2sharma/tiny-imagenet", "imagenet1k1": "sautkin/imagenet1k1"}
DEFAULTS = {  # img_size, epochs, batch, weight_decay
    "tiny": (64, 40, 256, 5e-4),
    "imagenet1k1": (160, 16, 256, 5e-5),
}
MEAN, STD = (0.485, 0.456, 0.406), (0.229, 0.224, 0.225)
IMG_EXT = {".jpg", ".jpeg", ".png", ".bmp", ".webp"}
WNID = re.compile(r"^n\d{8}$")
VAL_NAMES = {"val", "valid", "validation"}
SKIP_DIRS = {"test", "__macosx"}


def load_env(path=os.path.join(os.path.dirname(os.path.abspath(__file__)), ".env")):
    """Load KEY=VALUE lines from .env into os.environ (existing env vars win)."""
    if not os.path.isfile(path):
        return
    with open(path, encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if not line or line.startswith("#") or "=" not in line:
                continue
            key, value = line.split("=", 1)
            key, value = key.strip(), value.strip().strip('"').strip("'")
            if key and value:
                os.environ.setdefault(key, value)


# ----------------------------------------------------------------------------- data
def download(dataset):
    load_env()
    import kagglehub
    print(f"Downloading {KAGGLE_IDS[dataset]} with kagglehub (cached after the first time)...")
    return kagglehub.dataset_download(KAGGLE_IDS[dataset])


def index_dataset(root):
    """Find every labelled image. Label = nearest folder named like n01443537 (else parent folder).
    Images under val/valid/validation go to validation; Tiny ImageNet's flat val/images folder is
    labelled from val_annotations.txt; test folders (unlabelled) are skipped."""
    val_ann = {}
    for dp, _, fns in os.walk(root):
        if "val_annotations.txt" in fns:
            for line in open(os.path.join(dp, "val_annotations.txt")):
                p = line.strip().split("\t")
                if len(p) >= 2:
                    val_ann[p[0]] = p[1]

    train, val = [], []
    for dp, dns, fns in os.walk(root):
        dns[:] = [d for d in dns if d.lower() not in SKIP_DIRS]
        parts = os.path.relpath(dp, root).split(os.sep)
        imgs = [f for f in fns if os.path.splitext(f)[1].lower() in IMG_EXT]
        if not imgs:
            continue
        is_val = any(p.lower() in VAL_NAMES for p in parts)
        wn = next((p for p in reversed(parts) if WNID.match(p)), None)
        if wn is None:
            cand = [p for p in parts if p.lower() not in {"images", "train", "val", "valid", "validation", "."}]
            wn = cand[-1] if cand else None
        for f in imgs:
            label = val_ann.get(f, wn) if is_val else wn
            if label is not None:
                (val if is_val else train).append((os.path.join(dp, f), label))
    return train, val


def dedup(items):
    """Some uploads contain the same folder twice; ImageNet file names are unique."""
    seen, out = set(), []
    for p, l in items:
        k = (os.path.basename(p), l)
        if k not in seen:
            seen.add(k)
            out.append((p, l))
    return out


def class_names_for(root, classes):
    names = {}
    for dp, _, fns in os.walk(root):
        for fn in ("words.txt", "LOC_synset_mapping.txt"):
            if fn in fns:
                for line in open(os.path.join(dp, fn)):
                    p = re.split(r"[\t ]", line.strip(), maxsplit=1)
                    if len(p) == 2:
                        names[p[0]] = p[1].split(",")[0]
    return [names.get(c, c) for c in classes]


def build_splits(root, val_fraction, max_per_class, seed):
    train_items, val_items = index_dataset(root)
    n0 = (len(train_items), len(val_items))
    train_items, val_items = dedup(train_items), dedup(val_items)
    if (len(train_items), len(val_items)) != n0:
        print(f"Removed duplicate copies: train {n0[0]:,} -> {len(train_items):,}, val {n0[1]:,} -> {len(val_items):,}")

    classes = sorted({l for _, l in train_items})
    idx = {c: i for i, c in enumerate(classes)}
    val_items = [(p, l) for p, l in val_items if l in idx]
    rng = random.Random(seed)

    if max_per_class:
        by_c = defaultdict(list)
        for it in train_items:
            by_c[it[1]].append(it)
        train_items = [x for c in classes for x in rng.sample(by_c[c], min(len(by_c[c]), max_per_class))]

    if not val_items:
        by_c = defaultdict(list)
        for it in train_items:
            by_c[it[1]].append(it)
        train_items, val_items = [], []
        for c in classes:
            items = by_c[c]
            rng.shuffle(items)
            k = max(1, int(len(items) * val_fraction))
            val_items += items[:k]
            train_items += items[k:]
        print(f"No labelled val split found -> held out {val_fraction:.0%} of each class")

    train = [(p, idx[l]) for p, l in train_items]
    val = [(p, idx[l]) for p, l in val_items]
    if len(classes) < 2 or not train:
        sys.exit(f"Could not find labelled images under {root}")
    cnt = Counter(l for _, l in train)
    print(f"classes={len(classes)}  train={len(train):,}  val={len(val):,}  "
          f"images/class {min(cnt.values())}-{max(cnt.values())}")
    return train, val, classes


def make_transforms(img_size):
    if img_size <= 64:
        train_tf = T.Compose([
            T.RandomResizedCrop(img_size, scale=(0.35, 1.0)), T.RandomHorizontalFlip(), T.TrivialAugmentWide(),
            T.ToTensor(), T.Normalize(MEAN, STD), T.RandomErasing(p=0.25)])
        val_tf = T.Compose([T.Resize(img_size), T.CenterCrop(img_size), T.ToTensor(), T.Normalize(MEAN, STD)])
    else:
        train_tf = T.Compose([
            T.RandomResizedCrop(img_size, scale=(0.25, 1.0)), T.RandomHorizontalFlip(), T.TrivialAugmentWide(),
            T.ToTensor(), T.Normalize(MEAN, STD)])
        val_tf = T.Compose([T.Resize(int(img_size / 0.875)), T.CenterCrop(img_size), T.ToTensor(), T.Normalize(MEAN, STD)])
    return train_tf, val_tf


class ImageList(Dataset):
    def __init__(self, samples, tf, img_size):
        self.samples, self.tf, self.img_size = samples, tf, img_size

    def __len__(self):
        return len(self.samples)

    def __getitem__(self, i):
        path, y = self.samples[i]
        with Image.open(path) as im:
            if self.img_size > 64:
                im.draft("RGB", (self.img_size * 2, self.img_size * 2))  # fast JPEG downscale
            img = im.convert("RGB")
        return self.tf(img), y


# ----------------------------------------------------------------------------- model
def build_model(name, num_classes, img_size, pretrained=False):
    m = getattr(tvm, name)(weights="DEFAULT" if pretrained else None)
    if name.startswith("resnet"):
        if img_size <= 64:  # small images: 3x3 stride-1 stem, no max-pool
            m.conv1 = nn.Conv2d(3, 64, 3, 1, 1, bias=False)
            m.maxpool = nn.Identity()
        m.fc = nn.Linear(m.fc.in_features, num_classes)
    elif name.startswith(("efficientnet", "convnext")):
        m.classifier[-1] = nn.Linear(m.classifier[-1].in_features, num_classes)
    else:
        raise ValueError(f"unsupported model {name}")
    return m


def pick_device():
    if torch.cuda.is_available():
        print("Training on GPU:", torch.cuda.get_device_name(0))
        return "cuda"
    if getattr(torch.backends, "mps", None) and torch.backends.mps.is_available():
        print("Training on Apple GPU (MPS)")
        return "mps"
    print("WARNING: no GPU found - training on CPU will be very slow. "
          "If you have an NVIDIA GPU, install the CUDA build of PyTorch from pytorch.org.")
    return "cpu"


# ----------------------------------------------------------------------------- train
@torch.no_grad()
def evaluate(model, loader, device, amp_dtype):
    model.eval()
    n = c1 = c5 = 0
    loss_sum = 0.0
    for x, y in loader:
        x = x.to(device, non_blocking=True, memory_format=torch.channels_last)
        y = y.to(device, non_blocking=True)
        with torch.autocast(device_type="cuda", dtype=amp_dtype, enabled=device == "cuda"):
            out = model(x)
        loss_sum += nn.functional.cross_entropy(out.float(), y, reduction="sum").item()
        k = min(5, out.size(1))
        topk = out.topk(k, 1).indices
        c1 += (topk[:, 0] == y).sum().item()
        c5 += (topk == y[:, None]).any(1).sum().item()
        n += y.numel()
    return loss_sum / n, c1 / n, c5 / n


def save_plot(history, path):
    try:
        import matplotlib
        matplotlib.use("Agg")
        import matplotlib.pyplot as plt
    except ImportError:
        return
    ep = [h["epoch"] for h in history]
    fig, (a1, a2) = plt.subplots(1, 2, figsize=(12, 4))
    a1.plot(ep, [h["train_loss"] for h in history], label="train")
    a1.plot(ep, [h["val_loss"] for h in history], label="val")
    a1.set_title("Loss"); a1.set_xlabel("epoch"); a1.legend()
    a2.plot(ep, [h["train_acc"] for h in history], label="train top-1")
    a2.plot(ep, [h["val_acc"] for h in history], label="val top-1")
    a2.plot(ep, [h["val_top5"] for h in history], label="val top-5", ls="--")
    a2.set_title("Accuracy"); a2.set_xlabel("epoch"); a2.legend()
    fig.tight_layout(); fig.savefig(path, dpi=110); plt.close(fig)


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--dataset", choices=list(KAGGLE_IDS), default="tiny")
    ap.add_argument("--data-dir", help="use an already-downloaded/extracted dataset folder instead of downloading")
    ap.add_argument("--model", default="resnet18",
                    help="resnet18 | resnet34 | resnet50 | efficientnet_b0 | convnext_tiny")
    ap.add_argument("--pretrained", action="store_true", help="start from torchvision ImageNet weights")
    ap.add_argument("--init-from", help="fine-tune: load model weights from this checkpoint (fresh optimizer and "
                                        "schedule); ignored when resuming from last.pt in the output folder")
    ap.add_argument("--img-size", type=int)
    ap.add_argument("--epochs", type=int)
    ap.add_argument("--batch-size", type=int)
    ap.add_argument("--lr", type=float, help="default: 0.1 * batch/256")
    ap.add_argument("--workers", type=int, default=min(4, os.cpu_count() or 2))
    ap.add_argument("--val-fraction", type=float, default=0.05)
    ap.add_argument("--max-per-class", type=int, help="train on a subset (images per class)")
    ap.add_argument("--out", default="runs", help="folder for checkpoints and plots")
    ap.add_argument("--seed", type=int, default=42)
    args = ap.parse_args()

    img_size, epochs, batch, wd = DEFAULTS[args.dataset]
    img_size = args.img_size or img_size
    epochs = args.epochs or epochs
    batch = args.batch_size or batch
    lr = args.lr or 0.1 * batch / 256
    random.seed(args.seed); torch.manual_seed(args.seed)

    device = pick_device()
    data_root = args.data_dir or download(args.dataset)
    print("Dataset folder:", data_root)
    train_s, val_s, classes = build_splits(data_root, args.val_fraction, args.max_per_class, args.seed)
    class_names = class_names_for(data_root, classes)

    train_tf, val_tf = make_transforms(img_size)
    pin = device == "cuda"
    kw = dict(num_workers=args.workers, pin_memory=pin)
    if args.workers > 0:
        kw["prefetch_factor"] = 2
    # Only the train workers persist; val workers start per evaluation and exit, so the two
    # pools never hold RAM at the same time (16 GB machines ran out of pinned memory otherwise).
    train_loader = DataLoader(ImageList(train_s, train_tf, img_size), batch_size=batch, shuffle=True,
                              drop_last=len(train_s) > batch, persistent_workers=args.workers > 0, **kw)
    val_loader = DataLoader(ImageList(val_s, val_tf, img_size), batch_size=batch, shuffle=False, **kw)

    model = build_model(args.model, len(classes), img_size, args.pretrained)
    model = model.to(device).to(memory_format=torch.channels_last)
    print(f"{args.model}: {sum(p.numel() for p in model.parameters())/1e6:.1f}M params | img {img_size} | "
          f"epochs {epochs} | batch {batch} | lr {lr:.3g} | {len(train_loader)} batches/epoch | "
          f"{args.workers} data workers")

    decay = [p for p in model.parameters() if p.ndim > 1]
    no_decay = [p for p in model.parameters() if p.ndim <= 1]
    optimizer = torch.optim.SGD([{"params": decay, "weight_decay": wd},
                                 {"params": no_decay, "weight_decay": 0.0}],
                                lr=lr, momentum=0.9, nesterov=True)
    steps_per_epoch = len(train_loader)
    total = epochs * steps_per_epoch
    warmup = min(2 * steps_per_epoch, max(1, total // 10))

    def lr_at(step):  # linear warm-up then cosine decay
        if step < warmup:
            return lr * (step + 1) / warmup
        t = (step - warmup) / max(1, total - warmup)
        return lr * 0.5 * (1 + math.cos(math.pi * t))

    criterion = nn.CrossEntropyLoss(label_smoothing=0.1)
    use_bf16 = device == "cuda" and torch.cuda.is_bf16_supported()
    amp_dtype = torch.bfloat16 if use_bf16 else torch.float16
    scaler = torch.amp.GradScaler("cuda", enabled=(device == "cuda" and not use_bf16))
    if device == "cuda":
        torch.backends.cudnn.benchmark = True

    out_dir = os.path.join(args.out, f"{args.dataset}_{args.model}")
    os.makedirs(out_dir, exist_ok=True)
    last_ckpt, best_ckpt = os.path.join(out_dir, "last.pt"), os.path.join(out_dir, "best.pt")
    start_epoch, best_acc, history = 0, 0.0, []
    if os.path.exists(last_ckpt):
        ck = torch.load(last_ckpt, map_location=device, weights_only=False)
        if ck["classes"] == classes:
            model.load_state_dict(ck["model"]); optimizer.load_state_dict(ck["optimizer"])
            scaler.load_state_dict(ck["scaler"])
            start_epoch, best_acc, history = ck["epoch"] + 1, ck["best_acc"], ck["history"]
            print(f"Resumed after epoch {start_epoch} (best val top-1 {best_acc:.2%})")
        else:
            print("Existing checkpoint is for a different class list - starting fresh")
    elif args.init_from:
        ck = torch.load(args.init_from, map_location=device, weights_only=False)
        if ck["classes"] != classes:
            sys.exit(f"{args.init_from} was trained on a different class list")
        model.load_state_dict(ck["model"])
        print(f"Fine-tuning from {args.init_from} (its val top-1 {ck.get('best_acc', float('nan')):.2%})")

    for epoch in range(start_epoch, epochs):
        model.train()
        t0 = time.time()
        run_loss = run_correct = seen = 0
        for i, (x, y) in enumerate(train_loader):
            step = epoch * steps_per_epoch + i
            for g in optimizer.param_groups:
                g["lr"] = lr_at(step)
            x = x.to(device, non_blocking=True, memory_format=torch.channels_last)
            y = y.to(device, non_blocking=True)
            with torch.autocast(device_type="cuda", dtype=amp_dtype, enabled=device == "cuda"):
                out = model(x)
                loss = criterion(out, y)
            optimizer.zero_grad(set_to_none=True)
            scaler.scale(loss).backward()
            scaler.unscale_(optimizer)
            nn.utils.clip_grad_norm_(model.parameters(), 5.0)
            scaler.step(optimizer)
            scaler.update()
            run_loss += loss.item() * y.size(0)
            run_correct += (out.argmax(1) == y).sum().item()
            seen += y.size(0)
            if i % 20 == 0:
                el = time.time() - t0
                eta = el / (i + 1) * (steps_per_epoch - i - 1)
                print(f"\r  ep {epoch+1} [{i}/{steps_per_epoch}] loss {run_loss/seen:.3f} "
                      f"acc {run_correct/seen:.2%} lr {lr_at(step):.4f} {seen/el:.0f} img/s "
                      f"eta {eta/60:.1f} min   ", end="", flush=True)

        tr_loss, tr_acc = run_loss / seen, run_correct / seen
        va_loss, va_acc, va_top5 = evaluate(model, val_loader, device, amp_dtype)
        history.append(dict(epoch=epoch + 1, train_loss=tr_loss, train_acc=tr_acc,
                            val_loss=va_loss, val_acc=va_acc, val_top5=va_top5))
        is_best = va_acc > best_acc
        best_acc = max(best_acc, va_acc)
        print(f"\rEpoch {epoch+1}/{epochs} | train loss {tr_loss:.3f} acc {tr_acc:.2%} | val loss {va_loss:.3f} "
              f"top1 {va_acc:.2%} top5 {va_top5:.2%} | {(time.time()-t0)/60:.1f} min {'*best*' if is_best else ''}"
              + " " * 20)

        ck = dict(model=model.state_dict(), optimizer=optimizer.state_dict(), scaler=scaler.state_dict(),
                  epoch=epoch, best_acc=best_acc, history=history, classes=classes, class_names=class_names,
                  config=dict(model=args.model, img_size=img_size, dataset=args.dataset))
        torch.save(ck, last_ckpt + ".tmp")
        os.replace(last_ckpt + ".tmp", last_ckpt)
        if is_best:
            torch.save({k: ck[k] for k in ("model", "classes", "class_names", "config", "best_acc")}, best_ckpt)
        save_plot(history, os.path.join(out_dir, "curves.png"))

    print(f"\nDone. Best val top-1: {best_acc:.2%}")
    print(f"Best weights: {best_ckpt}\nTraining curves: {os.path.join(out_dir, 'curves.png')}")


if __name__ == "__main__":  # required on Windows for multi-process data loading
    main()