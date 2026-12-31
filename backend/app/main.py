from contextlib import asynccontextmanager

from fastapi import APIRouter, FastAPI

from . import auth, config, mqtt
from .db import SessionLocal
from .routers import analysis, devices, exhibitions, photos
from .routers import auth as auth_router


@asynccontextmanager
async def lifespan(_app: FastAPI):
    with SessionLocal() as db:
        auth.seed_demo_user(db)
        if config.MQTT_HOST:
            mqtt.seed_devices(db)
    mqtt.start()
    yield
    mqtt.stop()


app = FastAPI(title="Museu Virtual Pessoal API", version="0.1.0", lifespan=lifespan)

api = APIRouter(prefix=config.API_PREFIX)


@api.get("/health", tags=["health"])
def health():
    return {"status": "ok"}


api.include_router(auth_router.router)
api.include_router(photos.router)
api.include_router(analysis.router)
api.include_router(exhibitions.router)
api.include_router(devices.router)
app.include_router(api)
