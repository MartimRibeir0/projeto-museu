"""HTTP inference service: the trained network as a small API (used by the backend in Docker).

  uvicorn serve:app --host 0.0.0.0 --port 8001

  GET  /health   -> {"status": "ok", "modelVersion": "..."}
  POST /predict  -> multipart field `file` (image), optional ?top=5
                    {"modelVersion": "...", "labels": [{"name": "golden retriever", "score": 0.82}, ...]}

MODEL_CKPT chooses the checkpoint (default: the same one predict.py uses).
"""
import io
import os

import torch
from fastapi import FastAPI, HTTPException, Query, UploadFile
from PIL import Image, ImageOps, UnidentifiedImageError

from predict import DEFAULT_CKPT, load

CKPT = os.getenv("MODEL_CKPT", DEFAULT_CKPT)
MAX_BYTES = int(os.getenv("MAX_UPLOAD_BYTES", str(10 * 1024 * 1024)))

torch.set_num_threads(int(os.getenv("TORCH_THREADS", str(os.cpu_count() or 1))))
device = "cuda" if torch.cuda.is_available() else "cpu"
model, tf, classes, names = load(CKPT, device)
# Stored with every AI label (Label.model_version, max 50 chars): the run folder names the model.
MODEL_VERSION = os.getenv("MODEL_VERSION") or os.path.basename(os.path.dirname(os.path.abspath(CKPT)))[:50]

app = FastAPI(title="Museu Virtual — rede neuronal", version="1.0.0")


@app.get("/health")
def health():
    return {"status": "ok", "modelVersion": MODEL_VERSION, "device": device, "classes": len(classes)}


@app.post("/predict")
async def predict(file: UploadFile, top: int = Query(default=5, ge=1, le=20)):
    data = await file.read(MAX_BYTES + 1)
    if len(data) > MAX_BYTES:
        raise HTTPException(413, "Imagem excede o tamanho máximo")
    try:
        with Image.open(io.BytesIO(data)) as im:
            x = tf(ImageOps.exif_transpose(im).convert("RGB")).unsqueeze(0).to(device)
    except (UnidentifiedImageError, OSError):
        raise HTTPException(415, "Ficheiro não é uma imagem válida")
    with torch.no_grad():
        probs = model(x).softmax(1)[0]
    p, idx = probs.topk(min(top, len(classes)))
    return {
        "modelVersion": MODEL_VERSION,
        "labels": [{"name": names[i], "score": round(float(s), 4)} for s, i in zip(p.tolist(), idx.tolist())],
    }
