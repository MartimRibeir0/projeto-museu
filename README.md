# Museu Virtual Pessoal

Aplicação móvel que transforma fotografias pessoais em exposições num museu virtual 3D expansível, com etiquetas sugeridas por IA, exploração em RV/RA e uma pequena exposição física ligada por IoT (gémeo digital).

Projeto de Mestrado em Engenharia Informática — UCs TEI, RVA, DDM e AAP (2026/2027).

## Estrutura

| Pasta | Conteúdo | Estado |
|-------|----------|--------|
| `contracts/` | Contrato v1: arquitetura, JSON da API, tópicos MQTT | feito |
| `backend/` | API FastAPI + PostgreSQL + migrações Alembic | base feita |
| `iot/` | Simulador MQTT do módulo IoT (até haver ESP32) | feito |
| `docs/` | ADRs e documentação técnica | iniciado |
| `DOCUMENTACAO/` | Proposta, artigo e requisitos DDM (.docx) | — |
| `app-android/` | App Kotlin/Jetpack Compose | coleção, fichas e exposições ligadas à API; abre o museu |
| `museum-unity/` | Museu Unity (3D, RV) | museu modular com as exposições da API |
| `blender/` | Modelos .blend e FBX | feito (gerado por script) |
| `neural_network/` | Treino da rede (Tiny ImageNet / ImageNet) e serviço de inferência `serve.py` | ViT-B afinado (91,8 % top-1); a correr no Docker |
| `ml/` | Dataset, CNN e MobileNetV2 | por fazer |
| `tests/` | Testes ponta a ponta | por fazer |

Plano de trabalho e progresso: [`museu_virtual_checklist_atualizada.md`](museu_virtual_checklist_atualizada.md).

## Arrancar (Docker)

```sh
cp .env.example .env        # mudar POSTGRES_PASSWORD
docker compose up --build
```
- API: http://localhost:8000/api/v1/health
- Documentação interativa (OpenAPI): http://localhost:8000/docs
- MQTT: `localhost:1883`
- Rede neuronal: http://localhost:8001/health (`POST /predict` com o campo `file`)

O serviço `ml` lê os pesos de `neural_network/runs/` (fora do git, por serem grandes): é preciso ter
`neural_network/runs/pretrained/vit_base_patch16_224.augreg2_in21k_ft_in1k/best.pt` (ou mudar `MODEL_CKPT` no
`docker-compose.yml`, p. ex. para `runs/finetune/tiny_resnet18/best.pt`). Cada fotografia enviada recebe
logo etiquetas sugeridas (`source: "ai"`); `POST /api/v1/photos/{id}/analyze` volta a pedi-las.

Simulador IoT (noutro terminal):
```sh
pip install paho-mqtt==2.1.0
python iot/simulator.py --host localhost
```

## Desenvolvimento do backend sem Docker

```sh
cd backend
python -m venv .venv
.venv/Scripts/activate            # Linux/macOS: source .venv/bin/activate
pip install -r requirements-dev.txt
alembic upgrade head              # cria dev.db (SQLite) por omissão
uvicorn app.main:app --reload
python -m pytest -q               # testes
```
Variáveis: `DATABASE_URL` (omissão `sqlite:///./dev.db`), `STORAGE_DIR` (omissão `./storage`), `MAX_UPLOAD_BYTES` (omissão 10 MB), `MQTT_HOST` (vazio = ponte MQTT desligada; no Docker é `mqtt`), `MQTT_PORT` (omissão 1883), `ML_URL` (vazio = sem sugestões IA; no Docker é `http://ml:8001`), `ML_TOP_K` (5), `ML_MIN_SCORE` (0.05).

Nova migração depois de mudar `app/models.py`:
```sh
alembic revision --autogenerate -m "descricao"
```

## Versões

Python 3.11 · FastAPI 0.115 · SQLAlchemy 2.0 · Alembic 1.14 · PostgreSQL 16 · Mosquitto 2 · paho-mqtt 2.1
