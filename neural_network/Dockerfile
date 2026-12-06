# Inference only (CPU). The checkpoint is not baked in: docker-compose mounts ./neural_network/runs at /app/runs.
FROM python:3.11-slim
WORKDIR /app
RUN pip install --no-cache-dir --index-url https://download.pytorch.org/whl/cpu torch torchvision \
 && pip install --no-cache-dir timm pillow numpy fastapi==0.115.6 uvicorn==0.34.0 python-multipart==0.0.20
COPY train.py predict.py serve.py experiments.py ./
EXPOSE 8001
CMD ["uvicorn", "serve:app", "--host", "0.0.0.0", "--port", "8001"]
