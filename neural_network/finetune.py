"""Fine-tune an ImageNet-pretrained timm model on Tiny ImageNet (cached by make_cache.py).

The whole dataset lives in RAM as uint8 64x64 images; cropping, flipping, upscaling and
mixup/cutmix all run on the GPU, so the Windows data loader is never the bottleneck.
The new 200-class head starts as the matching 200 rows of the model's ImageNet-1k head.

  python finetune.py                                        # defaults: ViT-B/16, 224px, 8 epochs
  python finetune.py --model deit3_base_patch16_224.fb_in22k_ft_in1k --epochs 6
  python finetune.py --eval-only runs/pretrained/<name>/best.pt
"""
import argparse, math, os, time
import numpy as np
import torch, torch.nn as nn, torch.nn.functional as F
import timm
from timm.data import ImageNetInfo, Mixup, resolve_data_config
from timm.loss import SoftTargetCrossEntropy
from timm.utils import ModelEmaV3
from torchvision.ops import roi_align


def load_split(split):
    d = np.load(f"cache/tiny_{split}.npz")
    x = torch.from_numpy(d["x"])  # N,64,64,3 uint8; permuted to NCHW on the GPU (no extra RAM copy)
    return x, torch.from_numpy(d["y"].astype(np.int64)), [str(c) for c in d["classes"]], [str(n) for n in d["names"]]


class GpuAug:
    """Per-sample RandomResizedCrop (on the 64px source) + flip, resized straight to `size`."""
    def __init__(self, size, mean, std, scale=(0.35, 1.0), ratio=(3 / 4, 4 / 3)):
        self.size, self.scale, self.ratio = size, scale, ratio
        self.mean = torch.tensor(mean, device="cuda").view(1, 3, 1, 1)
        self.std = torch.tensor(std, device="cuda").view(1, 3, 1, 1)

    def norm(self, x):
        return (x - self.mean) / self.std

    def train(self, xb):
        x = xb.permute(0, 3, 1, 2).float() / 255
        n, _, h, w = x.shape
        area = torch.empty(n, device="cuda").uniform_(*self.scale) * h * w
        logr = torch.empty(n, device="cuda").uniform_(math.log(self.ratio[0]), math.log(self.ratio[1]))
        cw = (area * logr.exp()).sqrt().clamp(8, w)
        ch = (area / logr.exp()).sqrt().clamp(8, h)
        x0 = torch.rand(n, device="cuda") * (w - cw)
        y0 = torch.rand(n, device="cuda") * (h - ch)
        boxes = torch.stack([torch.arange(n, device="cuda", dtype=torch.float), x0, y0, x0 + cw, y0 + ch], 1)
        out = roi_align(x, boxes, (self.size, self.size), spatial_scale=1.0, sampling_ratio=2, aligned=True)
        flip = torch.rand(n, device="cuda") < 0.5
        out = torch.where(flip.view(n, 1, 1, 1), out.flip(3), out)
        return self.norm(out.clamp(0, 1))

    def eval(self, xb, flip=False):
        x = F.interpolate(xb.permute(0, 3, 1, 2).float() / 255, size=(self.size, self.size), mode="bicubic", align_corners=False)
        x = self.norm(x.clamp(0, 1))
        return x.flip(3) if flip else x


def param_groups(model, lr, wd, layer_decay):
    """AdamW groups with layer-wise lr decay (ViT-style) when the model exposes `blocks`."""
    n_layers = len(model.blocks) + 1 if hasattr(model, "blocks") else None
    groups = {}
    for name, p in model.named_parameters():
        if not p.requires_grad:
            continue
        no_wd = p.ndim <= 1 or name.endswith(".bias") or name in ("cls_token", "pos_embed", "reg_token")
        if n_layers is None or layer_decay >= 1:
            layer = 0; scale = 1.0
        else:
            if name.startswith(("cls_token", "pos_embed", "patch_embed", "reg_token")):
                layer = 0
            elif name.startswith("blocks."):
                layer = int(name.split(".")[1]) + 1
            else:
                layer = n_layers
            scale = layer_decay ** (n_layers - layer)
        key = (layer, no_wd)
        if key not in groups:
            groups[key] = {"params": [], "weight_decay": 0.0 if no_wd else wd, "lr_scale": scale}
        groups[key]["params"].append(p)
    return list(groups.values())


@torch.no_grad()
def evaluate(model, x_val, y_val, aug, bs=200, tta=False):
    model.eval()
    correct = c5 = 0
    loss = 0.0
    for i in range(0, len(x_val), bs):
        xb = x_val[i:i + bs].cuda(non_blocking=True)
        yb = y_val[i:i + bs].cuda(non_blocking=True)
        with torch.autocast("cuda", dtype=torch.bfloat16):
            out = model(aug.eval(xb)).float()
            if tta:
                out = out.softmax(1) + model(aug.eval(xb, flip=True)).float().softmax(1)
                out = out.log()
        loss += F.cross_entropy(out, yb, reduction="sum").item()
        top = out.topk(5, 1).indices
        correct += (top[:, 0] == yb).sum().item()
        c5 += (top == yb[:, None]).any(1).sum().item()
    n = len(x_val)
    return loss / n, correct / n, c5 / n


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--model", default="vit_base_patch16_224.augreg2_in21k_ft_in1k")
    ap.add_argument("--img-size", type=int, help="default: the model's pretraining resolution")
    ap.add_argument("--epochs", type=int, default=8)
    ap.add_argument("--batch-size", type=int, default=64)
    ap.add_argument("--accum", type=int, default=1, help="gradient accumulation steps")
    ap.add_argument("--lr", type=float, default=1e-4, help="peak lr for the top layer (per batch*accum of 64)")
    ap.add_argument("--wd", type=float, default=0.05)
    ap.add_argument("--layer-decay", type=float, default=0.75)
    ap.add_argument("--drop-path", type=float, default=0.1)
    ap.add_argument("--mixup", type=float, default=0.8)
    ap.add_argument("--cutmix", type=float, default=1.0)
    ap.add_argument("--mix-prob", type=float, default=0.5)
    ap.add_argument("--smoothing", type=float, default=0.1)
    ap.add_argument("--ema", type=float, default=0.9998)
    ap.add_argument("--grad-ckpt", action="store_true", help="trade speed for memory")
    ap.add_argument("--max-steps", type=int, help="stop after N steps (speed test)")
    ap.add_argument("--eval-only", help="evaluate a checkpoint (with flip TTA) and exit")
    ap.add_argument("--out", default="runs/pretrained")
    ap.add_argument("--seed", type=int, default=0)
    args = ap.parse_args()
    torch.manual_seed(args.seed)
    torch.backends.cuda.matmul.allow_tf32 = True
    torch.backends.cudnn.allow_tf32 = True
    torch.backends.cudnn.benchmark = True

    x_val, y_val, classes, names = load_split("val")

    if args.eval_only:
        ck = torch.load(args.eval_only, map_location="cpu", weights_only=False)
        cfg = ck["config"]
        model = timm.create_model(cfg["timm_name"], pretrained=False, num_classes=len(classes),
                                  img_size=cfg["img_size"]).cuda()
        model.load_state_dict(ck["model"])
        aug = GpuAug(cfg["img_size"], cfg["mean"], cfg["std"])
        for tta in (False, True):
            l, a1, a5 = evaluate(model, x_val, y_val, aug, tta=tta)
            print(f"{'flip-TTA' if tta else 'plain   '}  val loss {l:.3f}  top1 {a1:.2%}  top5 {a5:.2%}")
        return

    x_tr, y_tr, _, _ = load_split("train")

    # model + head initialised from the ImageNet-1k rows of the 200 Tiny ImageNet classes
    src = timm.create_model(args.model, pretrained=True)
    dcfg = resolve_data_config({}, model=src)
    img_size = args.img_size or dcfg["input_size"][-1]
    kw = {"img_size": img_size} if "vit" in args.model or "deit" in args.model or "beit" in args.model else {}
    model = timm.create_model(args.model, pretrained=True, num_classes=len(classes),
                              drop_path_rate=args.drop_path, **kw)
    in1k = ImageNetInfo().label_names()
    rows = torch.tensor([in1k.index(c) for c in classes])
    with torch.no_grad():
        src_head, dst_head = src.get_classifier(), model.get_classifier()
        dst_head.weight.copy_(src_head.weight[rows]); dst_head.bias.copy_(src_head.bias[rows])
    del src
    model.cuda()
    if args.grad_ckpt:
        model.set_grad_checkpointing(True)
    aug = GpuAug(img_size, dcfg["mean"], dcfg["std"])

    eff_bs = args.batch_size * args.accum
    peak = args.lr * eff_bs / 64
    groups = param_groups(model, peak, args.wd, args.layer_decay)
    opt = torch.optim.AdamW(groups, lr=peak, betas=(0.9, 0.999), fused=True)
    steps_per_epoch = len(x_tr) // eff_bs
    total = args.epochs * steps_per_epoch
    warmup = min(steps_per_epoch // 2, total // 10)

    def lr_at(s):
        if s < warmup:
            return peak * (s + 1) / warmup
        return peak * (1e-2 + (1 - 1e-2) * 0.5 * (1 + math.cos(math.pi * (s - warmup) / max(1, total - warmup))))

    mix = Mixup(mixup_alpha=args.mixup, cutmix_alpha=args.cutmix, prob=args.mix_prob,
                label_smoothing=args.smoothing, num_classes=len(classes)) if args.mix_prob > 0 else None
    crit = SoftTargetCrossEntropy() if mix else nn.CrossEntropyLoss(label_smoothing=args.smoothing)
    ema = ModelEmaV3(model, decay=args.ema) if args.ema > 0 else None

    out_dir = os.path.join(args.out, args.model.replace("/", "_"))
    os.makedirs(out_dir, exist_ok=True)
    config = dict(timm_name=args.model, img_size=img_size, mean=dcfg["mean"], std=dcfg["std"],
                  dataset="tiny", args=vars(args))

    last_path = os.path.join(out_dir, "last.pt")
    l0, a0, _ = (0, 0, 0) if os.path.exists(last_path) else evaluate(model, x_val, y_val, aug)
    print(f"{args.model} | img {img_size} | {sum(p.numel() for p in model.parameters())/1e6:.0f}M params | "
          f"epochs {args.epochs} | batch {args.batch_size}x{args.accum} | peak lr {peak:.2e} | "
          f"{steps_per_epoch} steps/epoch\nbefore training: val top1 {a0:.2%}", flush=True)

    best, history, step, start = 0.0, [], 0, 0
    if os.path.exists(last_path):  # resume an interrupted run
        ck = torch.load(last_path, map_location="cpu", weights_only=False)
        model.load_state_dict(ck["model"]); opt.load_state_dict(ck["opt"])
        if ema and ck["ema"] is not None:
            ema.module.load_state_dict(ck["ema"])
        best, history, step, start = ck["best"], ck["history"], ck["step"], ck["epoch"] + 1
        print(f"Resumed after epoch {start} (best val top1 {best:.2%})", flush=True)
        del ck
    for epoch in range(start, args.epochs):
        torch.manual_seed(args.seed + epoch)
        model.train()
        perm = torch.randperm(len(x_tr))
        t0, run_loss, seen = time.time(), 0.0, 0
        for it in range(steps_per_epoch):
            for g in opt.param_groups:
                g["lr"] = lr_at(step) * g["lr_scale"]
            for a in range(args.accum):
                idx = perm[(it * args.accum + a) * args.batch_size:(it * args.accum + a + 1) * args.batch_size]
                xb = x_tr[idx].cuda(non_blocking=True)
                yb = y_tr[idx].cuda(non_blocking=True)
                x = aug.train(xb)
                if mix:
                    x, yb = mix(x, yb)
                with torch.autocast("cuda", dtype=torch.bfloat16):
                    loss = crit(model(x), yb) / args.accum
                loss.backward()
                run_loss += loss.item() * args.accum * len(idx); seen += len(idx)
            nn.utils.clip_grad_norm_(model.parameters(), 1.0)
            opt.step(); opt.zero_grad(set_to_none=True)
            if ema:
                ema.update(model, step=step)
            step += 1
            if it % 25 == 0:
                el = time.time() - t0
                print(f"\r  ep {epoch+1} [{it}/{steps_per_epoch}] loss {run_loss/seen:.3f} lr {lr_at(step):.2e} "
                      f"{seen/el:.0f} img/s eta {el/(it+1)*(steps_per_epoch-it-1)/60:.1f} min   ", end="", flush=True)
            if args.max_steps and step >= args.max_steps:
                print(f"\nspeed test: {seen/(time.time()-t0):.0f} img/s, "
                      f"peak mem {torch.cuda.max_memory_allocated()/2**30:.2f} GiB"); return

        vl, va, v5 = evaluate(model, x_val, y_val, aug)
        rec = dict(epoch=epoch + 1, train_loss=run_loss / seen, val_loss=vl, val_acc=va, val_top5=v5)
        cands = [("model", model, va)]
        if ema:
            el_, ea, e5 = evaluate(ema.module, x_val, y_val, aug)
            rec.update(ema_val_loss=el_, ema_val_acc=ea, ema_val_top5=e5)
            cands.append(("ema", ema.module, ea))
        history.append(rec)
        tag, net, acc = max(cands, key=lambda c: c[2])
        star = ""
        if acc > best:
            best = acc; star = f" *best ({tag})*"
            torch.save(dict(model=net.state_dict(), classes=classes, class_names=names, config=config,
                            best_acc=acc, history=history), os.path.join(out_dir, "best.pt"))
        torch.save(dict(model=model.state_dict(), opt=opt.state_dict(),
                        ema=ema.module.state_dict() if ema else None,
                        best=best, history=history, step=step, epoch=epoch), last_path + ".tmp")
        os.replace(last_path + ".tmp", last_path)
        print(f"\rEpoch {epoch+1}/{args.epochs} | train loss {run_loss/seen:.3f} | val loss {vl:.3f} top1 {va:.2%} "
              f"top5 {v5:.2%}" + (f" | EMA top1 {rec['ema_val_acc']:.2%}" if ema else "")
              + f" | {(time.time()-t0)/60:.1f} min{star}" + " " * 10, flush=True)

    print(f"\nDone. Best val top-1: {best:.2%}  ->  {os.path.join(out_dir, 'best.pt')}")


if __name__ == "__main__":
    main()
