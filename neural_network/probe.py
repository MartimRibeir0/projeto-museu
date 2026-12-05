"""Zero-training probe: ImageNet-1k pretrained models, logits restricted to the 200 Tiny ImageNet classes."""
import sys, time, numpy as np, torch, timm, torch.nn.functional as F
from timm.data import ImageNetInfo, resolve_data_config

d = np.load("cache/tiny_val.npz")
x_all, y_all, classes = torch.from_numpy(d["x"]), torch.from_numpy(d["y"].astype(np.int64)), list(d["classes"])
info = ImageNetInfo()
in1k_idx = torch.tensor([info.label_names().index(c) for c in classes])

for name in sys.argv[1:]:
    try:
        m = timm.create_model(name, pretrained=True).cuda().eval()
    except Exception as e:
        print(name, "FAILED", e); continue
    cfg = resolve_data_config({}, model=m)
    size = cfg["input_size"][-1]
    mean = torch.tensor(cfg["mean"], device="cuda").view(1, 3, 1, 1)
    std = torch.tensor(cfg["std"], device="cuda").view(1, 3, 1, 1)
    correct, t0 = 0, time.time()
    with torch.no_grad(), torch.autocast("cuda", dtype=torch.bfloat16):
        for i in range(0, len(x_all), 100):
            x = x_all[i:i+100].cuda().permute(0, 3, 1, 2).float() / 255
            x = F.interpolate(x, size=(size, size), mode="bicubic", align_corners=False).clamp(0, 1)
            out = m((x - mean) / std).float()[:, in1k_idx.cuda()]
            correct += (out.argmax(1).cpu() == y_all[i:i+100]).sum().item()
    print(f"{name:55s} size {size}  params {sum(p.numel() for p in m.parameters())/1e6:.0f}M  "
          f"top1 {correct/len(x_all):.2%}  ({time.time()-t0:.0f}s)", flush=True)
    del m; torch.cuda.empty_cache()
