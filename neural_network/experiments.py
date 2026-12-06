"""Experiment suite: Model S (designed from scratch) and Model T (transfer learning) on Tiny ImageNet.

Dataset (RGB, 3 channels, 64x64, 200 classes), split per class with a fixed seed:
  train = Tiny ImageNet train minus the validation hold-out   (default 450/class -> 90,000 images)
  val   = held out from Tiny ImageNet train                    (default  50/class -> 10,000 images)
  test  = the official Tiny ImageNet validation set            (50/class -> 10,000 images, never used
                                                                for training or model selection)

Every experiment trains, keeps the epoch with the best validation accuracy, then evaluates that
checkpoint once on the test set. Results go to runs/experiments/<name>/ (results.json, confusion.npy,
curves.png, best.pt). `python report.py` turns them into ACCURACY.md.

  python experiments.py --list                  # show the experiments
  python experiments.py                         # run all (finished ones are skipped)
  python experiments.py --only S1 S7 T4         # run some of them (prefix match)
  python experiments.py --only S1 --force       # retrain even if results exist
  python experiments.py --quick                 # smoke test: small subset, 1 epoch, separate folder

Interrupt with Ctrl+C at any time; the same command resumes from the last finished epoch.
"""
import argparse, json, math, os, sys, time

import numpy as np
import torch
import torch.nn as nn
import torch.nn.functional as F
import torchvision.models as tvm
from torchvision.ops import roi_align

HERE = os.path.dirname(os.path.abspath(__file__))
CACHE_DIR = os.path.join(HERE, "cache")
MEAN, STD = (0.485, 0.456, 0.406), (0.229, 0.224, 0.225)

# Hyper-parameters per optimizer (for Model S). AdamW uses decoupled weight decay, hence the larger value.
OPT_DEFAULTS = {"sgd": dict(lr=0.1, wd=5e-4), "adamw": dict(lr=2e-3, wd=0.05)}

# ------------------------------------------------------------------------------------------ experiments
# Model S, one factor changed at a time against S1:
#   loss         S1 (cross-entropy)   vs S3 (focal loss)
#   optimizer    S1 (SGD + Nesterov)  vs S2 (AdamW)
#   regularizers S4 (none) / S5 (weight decay) / S6 (dropout) / S1 (both) / S8 (+ label smoothing)
#   augmentation S1 (without)         vs S7 (with)
# Model T (ResNet-18 pre-trained on ImageNet-1k):
#   feature extraction T1/T2 vs fine-tuning T3/T4, each without / with augmentation.
EXPERIMENTS = {
    "S1_baseline":   dict(model="S", loss="ce",    opt="sgd",   wd=True,  dropout=0.3, ls=0.0, aug=False,
                          desc="Model S, cross-entropy, SGD, weight decay + dropout, no augmentation"),
    "S2_adamw":      dict(model="S", loss="ce",    opt="adamw", wd=True,  dropout=0.3, ls=0.0, aug=False,
                          desc="As S1 but optimizer AdamW"),
    "S3_focal":      dict(model="S", loss="focal", opt="sgd",   wd=True,  dropout=0.3, ls=0.0, aug=False,
                          desc="As S1 but focal loss (gamma = 2)"),
    "S4_noreg":      dict(model="S", loss="ce",    opt="sgd",   wd=False, dropout=0.0, ls=0.0, aug=False,
                          desc="As S1 without any regularization"),
    "S5_wd_only":    dict(model="S", loss="ce",    opt="sgd",   wd=True,  dropout=0.0, ls=0.0, aug=False,
                          desc="As S1 with weight decay only (no dropout)"),
    "S6_dropout_only": dict(model="S", loss="ce",  opt="sgd",   wd=False, dropout=0.3, ls=0.0, aug=False,
                          desc="As S1 with dropout only (no weight decay)"),
    "S7_aug":        dict(model="S", loss="ce",    opt="sgd",   wd=True,  dropout=0.3, ls=0.0, aug=True,
                          desc="As S1 with data augmentation"),
    "S8_aug_ls":     dict(model="S", loss="ce",    opt="sgd",   wd=True,  dropout=0.3, ls=0.1, aug=True,
                          desc="As S7 plus label smoothing 0.1"),
    "T1_fe":         dict(model="T", mode="fe", loss="ce", opt="adamw", aug=False,
                          desc="Model T, feature extraction (frozen backbone), no augmentation"),
    "T2_fe_aug":     dict(model="T", mode="fe", loss="ce", opt="adamw", aug=True,
                          desc="Model T, feature extraction, with data augmentation"),
    "T3_ft":         dict(model="T", mode="ft", loss="ce", opt="adamw", aug=False,
                          desc="Model T, fine-tuning (all layers), no augmentation"),
    "T4_ft_aug":     dict(model="T", mode="ft", loss="ce", opt="adamw", aug=True,
                          desc="Model T, fine-tuning, with data augmentation"),
}


# ------------------------------------------------------------------------------------------ data
def ensure_cache():
    if all(os.path.exists(os.path.join(CACHE_DIR, f"tiny_{s}.npz")) for s in ("train", "val")):
        return
    print("cache/ not found: downloading Tiny ImageNet and decoding it once (a few minutes)...")
    from make_cache import build_cache
    build_cache()


def load_splits(train_per_class, val_per_class, test_per_class, seed):
    """Return uint8 NHWC arrays + labels for train/val/test and the class names."""
    ensure_cache()
    tr = np.load(os.path.join(CACHE_DIR, "tiny_train.npz"))
    te = np.load(os.path.join(CACHE_DIR, "tiny_val.npz"))
    x, y = tr["x"], tr["y"].astype(np.int64)
    classes, names = [str(c) for c in tr["classes"]], [str(n) for n in tr["names"]]
    rng = np.random.default_rng(seed)
    tr_idx, va_idx = [], []
    for c in range(len(classes)):
        idx = rng.permutation(np.flatnonzero(y == c))
        va_idx.append(idx[:val_per_class])
        rest = idx[val_per_class:]
        tr_idx.append(rest[:train_per_class] if train_per_class else rest)
    tr_idx, va_idx = np.concatenate(tr_idx), np.concatenate(va_idx)
    xt, yt = te["x"], te["y"].astype(np.int64)
    if test_per_class:
        te_idx = np.concatenate([rng.permutation(np.flatnonzero(yt == c))[:test_per_class]
                                 for c in range(len(classes))])
        xt, yt = xt[te_idx], yt[te_idx]
    splits = {
        "train": (torch.from_numpy(x[tr_idx]), torch.from_numpy(y[tr_idx])),
        "val": (torch.from_numpy(x[va_idx]), torch.from_numpy(y[va_idx])),
        "test": (torch.from_numpy(np.ascontiguousarray(xt)), torch.from_numpy(yt)),
    }
    for k, (xs, _) in splits.items():
        print(f"  {k:5s} {len(xs):6,} images  {tuple(xs.shape[1:])} (RGB)")
    return splits, classes, names


class Pipeline:
    """Runs on the GPU: uint8 NHWC batch -> normalized float NCHW at `size`, optionally augmented.
    Augmentation = random resized crop (scale 0.35-1) + horizontal flip + colour jitter
    (brightness / contrast / saturation +-30%, applied to 80% of the images)."""

    def __init__(self, size, device):
        self.size, self.device = size, device
        self.mean = torch.tensor(MEAN, device=device).view(1, 3, 1, 1)
        self.std = torch.tensor(STD, device=device).view(1, 3, 1, 1)

    def __call__(self, xb, augment):
        x = xb.to(self.device, non_blocking=True).permute(0, 3, 1, 2).float() / 255
        n, _, h, w = x.shape
        if augment:
            dev = self.device
            area = torch.empty(n, device=dev).uniform_(0.35, 1.0) * h * w
            logr = torch.empty(n, device=dev).uniform_(math.log(3 / 4), math.log(4 / 3))
            cw = (area * logr.exp()).sqrt().clamp(8, w)
            ch = (area / logr.exp()).sqrt().clamp(8, h)
            x0, y0 = torch.rand(n, device=dev) * (w - cw), torch.rand(n, device=dev) * (h - ch)
            boxes = torch.stack([torch.arange(n, device=dev, dtype=torch.float), x0, y0, x0 + cw, y0 + ch], 1)
            x = roi_align(x, boxes, (self.size, self.size), spatial_scale=1.0, sampling_ratio=2, aligned=True)
            flip = torch.rand(n, device=dev) < 0.5
            x = torch.where(flip.view(n, 1, 1, 1), x.flip(3), x)
            jit = (torch.rand(n, 1, 1, 1, device=dev) < 0.8).float()
            f = lambda: 1 + jit * (torch.rand(n, 1, 1, 1, device=dev) * 0.6 - 0.3)
            x = x * f()                                                    # brightness
            m = x.mean((1, 2, 3), keepdim=True); x = (x - m) * f() + m      # contrast
            g = (0.299 * x[:, :1] + 0.587 * x[:, 1:2] + 0.114 * x[:, 2:]); x = (x - g) * f() + g  # saturation
            x = x.clamp(0, 1)
        elif self.size != h:
            x = F.interpolate(x, size=(self.size, self.size), mode="bilinear", align_corners=False)
        return ((x - self.mean) / self.std).contiguous(memory_format=torch.channels_last)


# ------------------------------------------------------------------------------------------ models
def conv_bn(cin, cout):
    return nn.Sequential(nn.Conv2d(cin, cout, 3, padding=1, bias=False), nn.BatchNorm2d(cout), nn.ReLU(inplace=True))


class ModelS(nn.Module):
    """Model S, designed from scratch for 64x64 RGB images.
    4 stages of [conv3x3-BN-ReLU] x2 + max-pool (64 -> 32 -> 16 -> 8 -> 4 px, 64/128/256/512 channels),
    global average pooling, then a 2-layer classifier with dropout before each linear layer."""

    def __init__(self, num_classes=200, dropout=0.3, widths=(64, 128, 256, 512)):
        super().__init__()
        layers, cin = [], 3
        for w in widths:
            layers += [conv_bn(cin, w), conv_bn(w, w), nn.MaxPool2d(2)]
            cin = w
        self.features = nn.Sequential(*layers)
        self.classifier = nn.Sequential(
            nn.AdaptiveAvgPool2d(1), nn.Flatten(),
            nn.Dropout(dropout), nn.Linear(cin, 512), nn.ReLU(inplace=True),
            nn.Dropout(dropout), nn.Linear(512, num_classes))
        for m in self.modules():
            if isinstance(m, nn.Conv2d):
                nn.init.kaiming_normal_(m.weight, mode="fan_out", nonlinearity="relu")

    def forward(self, x):
        return self.classifier(self.features(x))


def model_t(num_classes, mode, pretrained=True):
    """Model T: torchvision ResNet-18 pre-trained on ImageNet-1k, new 200-class head.
    mode 'fe' = feature extraction (only the head is trained), 'ft' = fine-tuning (all layers)."""
    m = tvm.resnet18(weights=tvm.ResNet18_Weights.IMAGENET1K_V1 if pretrained else None)
    m.fc = nn.Linear(m.fc.in_features, num_classes)
    if mode == "fe":
        for n, p in m.named_parameters():
            p.requires_grad = n.startswith("fc.")
    return m


def build_model(cfg, num_classes, pretrained=True):
    if cfg["model"] == "S":
        return ModelS(num_classes, cfg.get("dropout", 0.3))
    return model_t(num_classes, cfg["mode"], pretrained)


# ------------------------------------------------------------------------------------------ losses
class FocalLoss(nn.Module):
    """Focal loss (Lin et al., 2017): cross-entropy scaled by (1 - p_true)^gamma, so easy examples
    contribute less and training focuses on the hard ones."""

    def __init__(self, gamma=2.0, label_smoothing=0.0):
        super().__init__()
        self.gamma, self.ls = gamma, label_smoothing

    def forward(self, logits, y):
        logits = logits.float()
        ce = F.cross_entropy(logits, y, reduction="none", label_smoothing=self.ls)
        p = torch.exp(-F.cross_entropy(logits, y, reduction="none"))
        return ((1 - p) ** self.gamma * ce).mean()


def make_loss(cfg):
    if cfg["loss"] == "focal":
        return FocalLoss(2.0, cfg.get("ls", 0.0))
    return nn.CrossEntropyLoss(label_smoothing=cfg.get("ls", 0.0))


def make_optimizer(model, cfg, args):
    if cfg["model"] == "S":
        lr, wd = OPT_DEFAULTS[cfg["opt"]]["lr"], OPT_DEFAULTS[cfg["opt"]]["wd"]
        wd = wd if cfg["wd"] else 0.0
        backbone_scale = 1.0
    else:  # Model T: AdamW, the pre-trained backbone gets a 10x smaller learning rate when fine-tuned
        lr, wd, backbone_scale = args.t_lr, 0.05, 0.1
    groups = {}
    for n, p in model.named_parameters():
        if not p.requires_grad:
            continue
        scale = 1.0 if (cfg["model"] == "S" or n.startswith("fc.")) else backbone_scale
        decay = p.ndim > 1  # no weight decay on biases and BatchNorm parameters
        g = groups.setdefault((scale, decay), {"params": [], "weight_decay": wd if decay else 0.0, "lr_scale": scale})
        g["params"].append(p)
    groups = list(groups.values())
    if cfg["opt"] == "sgd":
        return torch.optim.SGD(groups, lr=lr, momentum=0.9, nesterov=True), lr
    return torch.optim.AdamW(groups, lr=lr, betas=(0.9, 0.999)), lr


# ------------------------------------------------------------------------------------------ train / eval
@torch.no_grad()
def predict_logits(model, x, pipe, batch, device):
    model.eval()
    out = []
    for i in range(0, len(x), batch):
        with torch.autocast(device_type="cuda", dtype=torch.bfloat16, enabled=device == "cuda"):
            out.append(model(pipe(x[i:i + batch], False)).float().cpu())
    return torch.cat(out)


def classification_metrics(y, logits, num_classes):
    """Accuracy, top-5, macro/weighted precision, recall and F1, per-class scores and the confusion matrix."""
    pred = logits.argmax(1).numpy()
    y_np = y.numpy()
    top5 = (logits.topk(min(5, num_classes), 1).indices == y[:, None]).any(1).float().mean().item()
    cm = np.bincount(y_np * num_classes + pred, minlength=num_classes ** 2).reshape(num_classes, num_classes)
    tp = np.diag(cm).astype(float)
    with np.errstate(divide="ignore", invalid="ignore"):
        prec = np.nan_to_num(tp / cm.sum(0))
        rec = np.nan_to_num(tp / cm.sum(1))
        f1 = np.nan_to_num(2 * prec * rec / (prec + rec))
    support = cm.sum(1)
    w = support / support.sum()
    return dict(
        accuracy=float(tp.sum() / cm.sum()), top5=top5,
        precision_macro=float(prec.mean()), recall_macro=float(rec.mean()), f1_macro=float(f1.mean()),
        precision_weighted=float((prec * w).sum()), recall_weighted=float((rec * w).sum()),
        f1_weighted=float((f1 * w).sum()),
        loss=float(F.cross_entropy(logits, y).item()),
        per_class=dict(precision=prec.round(4).tolist(), recall=rec.round(4).tolist(), f1=f1.round(4).tolist()),
    ), cm


def save_curves(history, path, title):
    try:
        import matplotlib
        matplotlib.use("Agg")
        import matplotlib.pyplot as plt
    except ImportError:
        return
    ep = [h["epoch"] for h in history]
    fig, (a1, a2) = plt.subplots(1, 2, figsize=(11, 3.8))
    for ax, key, lab in ((a1, "loss", "Loss"), (a2, "acc", "Accuracy")):
        ax.plot(ep, [h[f"train_{key}"] for h in history], color="#257de0", lw=2, label="train")
        ax.plot(ep, [h[f"val_{key}"] for h in history], color="#f47230", lw=2, label="validation")
        ax.set_title(lab); ax.set_xlabel("epoch"); ax.grid(alpha=0.25); ax.legend(frameon=False)
    fig.suptitle(title); fig.tight_layout(); fig.savefig(path, dpi=110); plt.close(fig)


def run_experiment(name, cfg, splits, classes, names, args, device):
    out_dir = os.path.join(args.out, name)
    res_path, last_path, best_path = (os.path.join(out_dir, f) for f in ("results.json", "last.pt", "best.pt"))
    if os.path.exists(res_path) and not args.force:
        print(f"[{name}] already done (results.json exists) - skipped. Use --force to retrain.")
        return
    os.makedirs(out_dir, exist_ok=True)
    if args.force:
        for p in (res_path, last_path):
            if os.path.exists(p):
                os.remove(p)

    torch.manual_seed(args.seed)
    is_s = cfg["model"] == "S"
    epochs = args.epochs or (args.s_epochs if is_s else args.t_epochs)
    batch = args.s_batch if is_s else args.t_batch
    size = 64 if is_s else args.t_size
    n_cls = len(classes)
    model = build_model(cfg, n_cls, pretrained=not args.no_pretrained).to(device).to(memory_format=torch.channels_last)
    criterion = make_loss(cfg)
    optimizer, peak = make_optimizer(model, cfg, args)
    pipe = Pipeline(size, device)
    x_tr, y_tr = splits["train"]
    x_va, y_va = splits["val"]
    steps = len(x_tr) // batch
    total, warmup = epochs * steps, steps  # 1 epoch linear warm-up, then cosine decay

    def lr_at(s):
        if s < warmup:
            return peak * (s + 1) / warmup
        return peak * 0.5 * (1 + math.cos(math.pi * (s - warmup) / max(1, total - warmup)))

    n_params = sum(p.numel() for p in model.parameters())
    n_train = sum(p.numel() for p in model.parameters() if p.requires_grad)
    config = dict(cfg, name=name, arch="model_s" if is_s else "model_t", img_size=size, epochs=epochs,
                  batch=batch, lr=peak, params=n_params, trainable_params=n_train,
                  weight_decay=optimizer.param_groups[0]["weight_decay"], mean=MEAN, std=STD,
                  split_sizes={k: len(v[0]) for k, v in splits.items()}, seed=args.seed)
    print(f"\n[{name}] {cfg['desc']}\n  {n_params/1e6:.2f}M params ({n_train/1e6:.2f}M trainable) | img {size} | "
          f"epochs {epochs} | batch {batch} | {cfg['opt']} lr {peak:g} | wd {config['weight_decay']:g}", flush=True)

    history, best_acc, start, train_time = [], -1.0, 0, 0.0
    if os.path.exists(last_path):
        ck = torch.load(last_path, map_location=device, weights_only=False)
        model.load_state_dict(ck["model"]); optimizer.load_state_dict(ck["opt"])
        history, best_acc, start, train_time = ck["history"], ck["best_acc"], ck["epoch"] + 1, ck["train_time"]
        print(f"  resumed after epoch {start}")

    for epoch in range(start, epochs):
        torch.manual_seed(args.seed * 1000 + epoch)
        model.train()
        if cfg["model"] == "T" and cfg["mode"] == "fe":
            model.eval(); model.fc.train()  # frozen backbone also keeps its BatchNorm statistics
        perm = torch.randperm(len(x_tr))
        t0, run_loss, run_ok, seen = time.time(), 0.0, 0, 0
        for it in range(steps):
            step = epoch * steps + it
            for g in optimizer.param_groups:
                g["lr"] = lr_at(step) * g["lr_scale"]
            idx = perm[it * batch:(it + 1) * batch]
            x = pipe(x_tr[idx], cfg["aug"])
            y = y_tr[idx].to(device, non_blocking=True)
            with torch.autocast(device_type="cuda", dtype=torch.bfloat16, enabled=device == "cuda"):
                out = model(x)
            loss = criterion(out.float(), y)
            optimizer.zero_grad(set_to_none=True)
            loss.backward()
            nn.utils.clip_grad_norm_(model.parameters(), 5.0)
            optimizer.step()
            run_loss += loss.item() * len(y); run_ok += (out.argmax(1) == y).sum().item(); seen += len(y)
            if it % 50 == 0:
                el = time.time() - t0
                print(f"\r  ep {epoch+1} [{it}/{steps}] loss {run_loss/seen:.3f} acc {run_ok/seen:.2%} "
                      f"{seen/max(el,1e-6):.0f} img/s   ", end="", flush=True)
        train_time += time.time() - t0
        va_logits = predict_logits(model, x_va, pipe, 500, device)
        va_loss = F.cross_entropy(va_logits, y_va).item()
        va_acc = (va_logits.argmax(1) == y_va).float().mean().item()
        history.append(dict(epoch=epoch + 1, train_loss=run_loss / seen, train_acc=run_ok / seen,
                            val_loss=va_loss, val_acc=va_acc, lr=lr_at(step), time=time.time() - t0))
        best = va_acc > best_acc
        if best:
            best_acc = va_acc
            torch.save(dict(model=model.state_dict(), classes=classes, class_names=names, config=config,
                            best_acc=best_acc, epoch=epoch + 1), best_path)
        print(f"\r  epoch {epoch+1}/{epochs} | train loss {run_loss/seen:.3f} acc {run_ok/seen:.2%} | "
              f"val loss {va_loss:.3f} acc {va_acc:.2%} | {time.time()-t0:.0f}s{' *best*' if best else ''}" + " " * 10,
              flush=True)
        torch.save(dict(model=model.state_dict(), opt=optimizer.state_dict(), history=history,
                        best_acc=best_acc, epoch=epoch, train_time=train_time), last_path + ".tmp")
        os.replace(last_path + ".tmp", last_path)
        save_curves(history, os.path.join(out_dir, "curves.png"), name)

    # final evaluation of the best-validation checkpoint on the untouched test set
    ck = torch.load(best_path, map_location=device, weights_only=False)
    model.load_state_dict(ck["model"])
    x_te, y_te = splits["test"]
    test, cm = classification_metrics(y_te, predict_logits(model, x_te, pipe, 500, device), n_cls)
    np.save(os.path.join(out_dir, "confusion.npy"), cm.astype(np.int32))
    results = dict(name=name, config=config, best_epoch=ck["epoch"], best_val_acc=best_acc,
                   train_time_s=train_time, history=history, test=test, class_names=names)
    with open(res_path + ".tmp", "w", encoding="utf-8") as f:
        json.dump(results, f, indent=1)
    os.replace(res_path + ".tmp", res_path)
    os.remove(last_path)  # resume state is no longer needed; best.pt stays for inference
    print(f"  TEST (best epoch {ck['epoch']}): acc {test['accuracy']:.2%} | top-5 {test['top5']:.2%} | "
          f"macro P {test['precision_macro']:.3f} R {test['recall_macro']:.3f} F1 {test['f1_macro']:.3f}", flush=True)


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--list", action="store_true", help="print the experiments and exit")
    ap.add_argument("--only", nargs="+", help="run only experiments whose name starts with one of these")
    ap.add_argument("--force", action="store_true", help="retrain even if results.json exists")
    ap.add_argument("--quick", action="store_true", help="smoke test: 20/10/10 images per class, 1 epoch")
    ap.add_argument("--train-per-class", type=int, default=0, help="0 = all (450 with the default hold-out)")
    ap.add_argument("--val-per-class", type=int, default=50)
    ap.add_argument("--test-per-class", type=int, default=0, help="0 = all 50")
    ap.add_argument("--epochs", type=int, help="override the epochs of every experiment")
    ap.add_argument("--s-epochs", type=int, default=20)
    ap.add_argument("--t-epochs", type=int, default=6)
    ap.add_argument("--s-batch", type=int, default=256)
    ap.add_argument("--t-batch", type=int, default=128)
    ap.add_argument("--t-size", type=int, default=128, help="Model T input size (64px images are upscaled)")
    ap.add_argument("--t-lr", type=float, default=1e-3, help="Model T head learning rate (backbone: x0.1)")
    ap.add_argument("--no-pretrained", action="store_true", help=argparse.SUPPRESS)
    ap.add_argument("--out", default=os.path.join(HERE, "runs", "experiments"))
    ap.add_argument("--seed", type=int, default=42)
    args = ap.parse_args()

    if args.list:
        for n, c in EXPERIMENTS.items():
            print(f"{n:16s} {c['desc']}")
        return
    names_to_run = [n for n in EXPERIMENTS if not args.only or any(n.startswith(o) for o in args.only)]
    if not names_to_run:
        sys.exit(f"No experiment matches {args.only}. See --list.")
    if args.quick:
        args.train_per_class, args.val_per_class, args.test_per_class = 20, 10, 10
        args.epochs = args.epochs or 1
        args.out = args.out + "_quick"

    device = "cuda" if torch.cuda.is_available() else "cpu"
    print("Device:", torch.cuda.get_device_name(0) if device == "cuda" else
          "CPU (no CUDA GPU found - this will be very slow)")
    if device == "cuda":
        torch.backends.cudnn.benchmark = True
        torch.backends.cuda.matmul.allow_tf32 = torch.backends.cudnn.allow_tf32 = True
    print("Loading Tiny ImageNet from cache/ ...")
    splits, classes, names = load_splits(args.train_per_class, args.val_per_class, args.test_per_class, args.seed)
    for n in names_to_run:
        run_experiment(n, EXPERIMENTS[n], splits, classes, names, args, device)
    print(f"\nAll done. Results in {args.out}\nNext: python report.py" + (f" --runs {args.out}" if args.quick else ""))


if __name__ == "__main__":
    main()
