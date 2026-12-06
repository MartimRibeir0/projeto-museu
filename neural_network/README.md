# Neural Network

Image classification on **Tiny ImageNet** (200 classes, RGB, 64×64) for the virtual museum: the trained
network suggests labels (tags) for every uploaded photograph.

- **Assignment experiments** (Model S from scratch + Model T transfer learning, losses, optimizers,
  regularization, data augmentation): `experiments.py` → `report.py` → **[ACCURACY.md](ACCURACY.md)**
  (description of every experiment, metrics, confusion matrices, charts and analysis).
- **Production model** served to the backend: `finetune.py` (ViT-B fine-tuned) + `serve.py` in Docker.

## Files

| File | What it does |
|---|---|
| `experiments.py` | Runs the 12 assignment experiments (Model S and Model T) and saves results per experiment |
| `report.py` | Builds the tables and charts in `ACCURACY.md` / `report/figures/` from those results |
| `make_cache.py` | Downloads Tiny ImageNet (Kaggle) and decodes it once into `cache/*.npz` |
| `train.py` | Generic trainer (torchvision ResNet/EfficientNet/ConvNeXt), Tiny ImageNet or ImageNet-1k |
| `finetune.py` | Fine-tunes a large pretrained timm model (ViT-B) — the model used in production |
| `probe.py` | Zero-training accuracy of ImageNet-pretrained timm models on Tiny ImageNet |
| `predict.py` | Top-k labels for your own images with any checkpoint |
| `serve.py`, `Dockerfile` | HTTP inference API used by the backend (`ml` service in `docker-compose.yml`) |

## 1. Setup (once)

1. Python 3.10+ and an NVIDIA GPU are recommended (everything also runs on CPU, very slowly).
2. Install PyTorch for your machine from <https://pytorch.org/get-started/locally/>
   (pick the **CUDA** build if you have an NVIDIA GPU), then the other dependencies:

   ```bash
   cd neural_network
   pip install -r requirements.txt
   ```

3. Kaggle token (only needed to download the dataset the first time): kaggle.com → Settings → API →
   Generate New Token, and put it in `neural_network/.env` (ignored by git):

   ```
   KAGGLE_API_TOKEN=your_token
   ```

   Or set it as an environment variable — PowerShell: `$env:KAGGLE_API_TOKEN="your_token"`,
   macOS/Linux: `export KAGGLE_API_TOKEN="your_token"`.

4. Build the dataset cache (downloads ~0.5 GB, writes ~1.3 GB to `cache/`; `experiments.py` also does this
   automatically if the cache is missing):

   ```bash
   python make_cache.py                       # download with kagglehub
   python make_cache.py D:/datasets/tiny-imagenet-200   # or use a copy you already have
   ```

Check that PyTorch sees the GPU: `python -c "import torch; print(torch.cuda.is_available())"`.

## 2. Assignment experiments (Model S and Model T)

```bash
python experiments.py --list        # show the 12 experiments
python experiments.py --quick       # smoke test (~2 min): tiny subset, 1 epoch, writes runs/experiments_quick/
python experiments.py               # full run (~2 h on an RTX 3060 Laptop)
python report.py                    # tables + charts -> ACCURACY.md and report/figures/
```

Useful options:

```bash
python experiments.py --only S1 S7 T4          # run only some experiments (name prefix)
python experiments.py --only S2 --force        # retrain one that already finished
python experiments.py --s-epochs 30 --t-epochs 8
python experiments.py --train-per-class 100    # smaller training set (20,000 images), faster
python report.py --runs runs/experiments_quick --out quick_report.md   # report on the smoke test
```

- Finished experiments are skipped, so you can stop with **Ctrl+C** and run the same command again: it
  resumes the interrupted experiment from its last epoch.
- Each experiment writes `runs/experiments/<name>/`: `results.json` (config, history, test metrics),
  `confusion.npy`, `curves.png` and `best.pt` (weights of the best validation epoch).
- Running `report.py` only replaces the generated block of `ACCURACY.md` (between the `RESULTS` markers);
  the written analysis stays.

What the experiments cover:

| Requirement | Where |
|---|---|
| Train / val / test ≥ 2000 / 1000 / 1000 images | 90,000 / 10,000 / 10,000 (test = official Tiny ImageNet val) |
| RGB images (3 channels) | Tiny ImageNet JPEGs decoded as RGB 64×64×3 |
| Model S designed from scratch | `ModelS` in `experiments.py` (8 conv layers + BN, 2-layer classifier) |
| ≥ 2 loss functions | cross-entropy (S1) vs focal loss (S3); label smoothing in S8 |
| ≥ 2 optimizers | SGD + Nesterov (S1) vs AdamW (S2); AdamW also for Model T |
| ≥ 2 regularization techniques | weight decay (S5), dropout (S6), both (S1), none (S4), + label smoothing (S8) |
| Model S with / without augmentation | S1 vs S7 (and S8) |
| Model T: feature extraction and fine-tuning | ResNet-18 (ImageNet): T1/T2 frozen backbone, T3/T4 all layers |
| Model T with / without augmentation | T1 vs T2, T3 vs T4 |
| Metrics, confusion matrices, charts, analysis | [ACCURACY.md](ACCURACY.md) |

## 3. Test a model on your own images

```bash
python predict.py imagens_teste/cat-8416518__480.jpg               # default (production ViT) model
python predict.py --ckpt runs/experiments/T4_ft_aug/best.pt imagens_teste/   # an experiment model, whole folder
python predict.py --ckpt runs/experiments/S8_aug_ls/best.pt photo.jpg --top 10
python predict.py                                                  # 10 random validation images, OK/WRONG
```

```
cat-8416518__480.jpg
     59.6%  bow tie
     32.4%  Egyptian cat
      2.6%  tabby
```

- The default model is the fine-tuned ViT-B at
  `runs/pretrained/vit_base_patch16_224.augreg2_in21k_ft_in1k/best.pt` (falls back to
  `runs/finetune/tiny_resnet18/best.pt`).
- Only the 200 Tiny ImageNet classes can be returned; a photo of anything else gets the closest of them.
- Photos are shrunk to 64×64 (the training resolution), so one clear, centred subject works best.

## 4. Other training scripts

```bash
python train.py                                         # ResNet-18 from scratch on Tiny ImageNet
python train.py --dataset imagenet1k1 --img-size 128    # ImageNet-1k (part 1), 500 classes, very large
python train.py --epochs 5 --max-per-class 100          # quick test run
python finetune.py                                      # ViT-B/16 fine-tuning (production model, needs cache/)
python finetune.py --eval-only runs/pretrained/<name>/best.pt
python probe.py vit_base_patch16_224.augreg2_in21k_ft_in1k resnet50.a1_in1k
```

All of them resume from `last.pt` when run again with the same arguments.

## 5. Serve the model (Docker)

`serve.py` exposes the model as an HTTP API; `docker compose up --build` at the repo root runs it as the
`ml` service (port 8001), and the backend calls it to suggest labels for every uploaded photo.

```bash
curl -F "file=@imagens_teste/cat-8416518__480.jpg" "http://localhost:8001/predict?top=5"
```

Without Docker: `pip install fastapi uvicorn python-multipart` then `uvicorn serve:app --port 8001`.

The image holds only the code (CPU PyTorch); the weights are mounted from `runs/`, so retraining needs only
`docker compose restart ml`. `MODEL_CKPT` in `docker-compose.yml` picks the checkpoint — any experiment
checkpoint also works, e.g. `MODEL_CKPT: runs/experiments/T4_ft_aug/best.pt`.
