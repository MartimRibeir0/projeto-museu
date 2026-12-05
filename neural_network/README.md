# Neural Network Training

Train a CNN on Tiny ImageNet or ImageNet-1k (part 1) from Kaggle, on your own computer.

## Datasets

| Name          | Kaggle dataset                | Description                              |
|---------------|-------------------------------|------------------------------------------|
| `tiny`        | `akash2sharma/tiny-imagenet`  | 200 classes, 64x64, ~0.5 GB              |
| `imagenet1k1` | `sautkin/imagenet1k1`         | 500 classes, full size, very large       |

## Setup (once)

1. Install PyTorch for your machine from <https://pytorch.org/get-started/locally/>
   (pick the CUDA build if you have an NVIDIA GPU).
2. Install the other dependencies:

   ```bash
   pip install -r requirements.txt
   ```

3. Get a Kaggle token: kaggle.com → Settings → API → Generate New Token, then paste it into the `.env` file in this folder (see `.env.example`):

   ```
   KAGGLE_API_TOKEN=your_token
   ```

   `train.py` loads `.env` automatically, and `.gitignore` keeps it out of git. Or set it as an environment variable instead:

   - **Windows (PowerShell):**

     ```powershell
     $env:KAGGLE_API_TOKEN="your_token"
     ```

   - **macOS / Linux:**

     ```bash
     export KAGGLE_API_TOKEN="your_token"
     ```

   or save the token as plain text in `~/.kaggle/access_token`.

## Run

```bash
python train.py                                         # Tiny ImageNet, ResNet-18, defaults
python train.py --dataset imagenet1k1 --img-size 128
python train.py --data-dir D:/datasets/tiny-imagenet    # use an already-downloaded copy
python train.py --epochs 5 --max-per-class 100          # quick test run
```

Stop any time with **Ctrl+C**. Running the same command again resumes from the last epoch.

## Test the model on your own images

`predict.py` shows the model's top guesses (tags) for an image, with a confidence for each:

```powershell
python predict.py "C:\path\to\your\photo.jpg"
```

```
photo.jpg
     82.3%  golden retriever
      6.1%  Labrador retriever
      ...
```

More options:

```powershell
python predict.py photo.jpg --top 10          # show 10 guesses instead of 5
python predict.py some_folder\                # every image in a folder
python predict.py                             # 10 random validation images, marked OK/WRONG against the true label
python predict.py --random 50                 # 50 random validation images
python predict.py --ckpt runs/finetune/tiny_resnet18/best.pt photo.jpg   # use the ResNet-18 checkpoint instead
```

What to expect:

- **Model:** by default it loads the fine-tuned ViT-B at
  `runs/pretrained/vit_base_patch16_224.augreg2_in21k_ft_in1k/best.pt`, falling back to
  `runs/finetune/tiny_resnet18/best.pt` if that file is missing.
- **Tags it can return:** only the 200 Tiny ImageNet classes. A photo of something outside
  that list still gets the closest of those 200.
- **Image size:** the model was trained on 64×64 images, so your photo is shrunk to 64px
  (and then scaled back up for the ViT). Photos with one clear, centred subject work best.
- **While training runs:** prediction shares the GPU and is slower, but works. `best.pt` is
  updated whenever an epoch scores higher, so results can change between runs.

## Serve the model (Docker)

`serve.py` exposes the model as an HTTP API; `docker compose up --build` at the repo root runs it as the
`ml` service (port 8001), and the backend calls it to suggest labels for every uploaded photo.

```bash
curl -F "file=@imagens_teste/cat-8416518__480.jpg" "http://localhost:8001/predict?top=5"
```

The image holds only the code (CPU PyTorch); the weights are mounted from `runs/`, so retraining needs
only `docker compose restart ml`. `MODEL_CKPT` in `docker-compose.yml` picks the checkpoint.
