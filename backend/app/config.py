import os
from pathlib import Path

DATABASE_URL = os.getenv("DATABASE_URL", "sqlite:///./dev.db")
STORAGE_DIR = Path(os.getenv("STORAGE_DIR", "./storage")).resolve()
MAX_UPLOAD_BYTES = int(os.getenv("MAX_UPLOAD_BYTES", str(10 * 1024 * 1024)))
THUMB_SIZE = 400
API_PREFIX = "/api/v1"
MQTT_HOST = os.getenv("MQTT_HOST", "")  # vazio = ponte MQTT desligada
MQTT_PORT = int(os.getenv("MQTT_PORT", "1883"))
ML_URL = os.getenv("ML_URL", "").rstrip("/")  # vazio = sem sugestões IA (ex.: http://ml:8001)
ML_TOP_K = int(os.getenv("ML_TOP_K", "5"))
ML_MIN_SCORE = float(os.getenv("ML_MIN_SCORE", "0.05"))  # sugestões abaixo disto não são guardadas
ML_TIMEOUT = float(os.getenv("ML_TIMEOUT", "30"))
ANALYSIS_STALE_SECONDS = ML_TIMEOUT + 30  # análise ativa sem progresso há mais tempo do que isto = falhada (ex.: reinício)
SESSION_TTL_DAYS = int(os.getenv("SESSION_TTL_DAYS", "30"))
DEMO_EMAIL = os.getenv("DEMO_EMAIL", "demo@museu.local").strip().lower()
DEMO_PASSWORD = os.getenv("DEMO_PASSWORD", "")  # vazio = não se pode entrar com a conta de demonstração
