"""HTTP inference service (Keras/TensorFlow): mesma API que o serve.py anterior.

  uvicorn serve:app --host 0.0.0.0 --port 8001

  GET  /health   -> {"status": "ok", "modelVersion": "...", "device": "cpu", "classes": 20}
  POST /predict  -> multipart field `file` (image), optional ?top=5
                    {"modelVersion": "...", "labels": [{"name": "golden retriever", "score": 0.82}, ...]}

MODEL_CKPT aponta para o ficheiro .keras (default: runs/modelo_museu.keras).
"""
import io
import os

import numpy as np
from fastapi import FastAPI, HTTPException, Query, UploadFile
from PIL import Image, ImageOps, UnidentifiedImageError

os.environ["TF_CPP_MIN_LOG_LEVEL"] = "3"  # suprimir avisos do TensorFlow
import tensorflow as tf

CKPT = os.getenv("MODEL_CKPT", "runs/modelo_museu.keras")
GDRIVE_ID = "1wq5Q72qb3UiqJQLqpXKUty8FgrOhTlq0"

if not os.path.exists(CKPT):
    print(f"Modelo não encontrado em {CKPT}. A descarregar do Google Drive...")
    import gdown
    os.makedirs(os.path.dirname(CKPT), exist_ok=True)
    gdown.download(id=GDRIVE_ID, output=CKPT, quiet=False)
    print("Download concluído.")
MAX_BYTES = int(os.getenv("MAX_UPLOAD_BYTES", str(10 * 1024 * 1024)))
IMG_SIZE = 64

# Classes na mesma ordem usada no treino
CLASS_NAMES = [
    "goldfish", "bullfrog", "tarantula", "koala", "golden retriever",
    "tabby", "ladybug", "sulphur butterfly", "guinea pig", "orangutan",
    "lesser panda", "academic gown", "apron", "barrel", "bow tie",
    "chest", "dumbbell", "jinrikisha", "rocking chair", "school bus",
]

model = tf.keras.models.load_model(CKPT)
MODEL_VERSION = os.getenv("MODEL_VERSION") or os.path.splitext(os.path.basename(CKPT))[0]

app = FastAPI(title="Museu Virtual — rede neuronal (Keras)", version="1.0.0")


def preprocess(image: Image.Image) -> np.ndarray:
    img = image.convert("RGB").resize((IMG_SIZE, IMG_SIZE))
    x = np.array(img, dtype="float32") / 255.0
    return np.expand_dims(x, axis=0)


@app.get("/health")
def health():
    return {
        "status": "ok",
        "modelVersion": MODEL_VERSION,
        "device": "cpu",
        "classes": len(CLASS_NAMES),
    }


@app.post("/predict")
async def predict(file: UploadFile, top: int = Query(default=5, ge=1, le=20)):
    data = await file.read(MAX_BYTES + 1)
    if len(data) > MAX_BYTES:
        raise HTTPException(413, "Imagem excede o tamanho máximo")
    try:
        with Image.open(io.BytesIO(data)) as im:
            x = preprocess(ImageOps.exif_transpose(im))
    except (UnidentifiedImageError, OSError):
        raise HTTPException(415, "Ficheiro não é uma imagem válida")

    probs = model.predict(x, verbose=0)[0]
    top_k = min(top, len(CLASS_NAMES))
    idx = np.argsort(probs)[::-1][:top_k]
    return {
        "modelVersion": MODEL_VERSION,
        "labels": [
            {"name": CLASS_NAMES[i], "score": round(float(probs[i]), 4)}
            for i in idx
        ],
    }
