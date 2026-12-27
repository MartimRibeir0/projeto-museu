# Inference only (CPU). O modelo não está na imagem: o docker-compose monta ./neural_network/runs em /app/runs.
FROM python:3.11-slim
WORKDIR /app
RUN pip install --no-cache-dir \
    tensorflow-cpu==2.19.0 \
    pillow \
    numpy \
    fastapi==0.115.6 \
    uvicorn==0.34.0 \
    python-multipart==0.0.20 \
    gdown==5.2.0
COPY serve.py ./
EXPOSE 8001
CMD ["uvicorn", "serve:app", "--host", "0.0.0.0", "--port", "8001"]
