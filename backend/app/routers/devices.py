import logging
import re
import uuid
from datetime import timedelta

from fastapi import APIRouter, Depends, HTTPException, Query
from sqlalchemy import select
from sqlalchemy.orm import Session

from .. import mqtt
from ..db import get_db
from ..deps import current_user, device_operator
from ..models import Command, Device, Reading, utcnow
from ..schemas import CommandIn, CommandOut, DeviceConfigIn, DeviceOut, ReadingOut

router = APIRouter(tags=["devices"], dependencies=[Depends(current_user)])
log = logging.getLogger("museu.devices")

COMMAND_TTL = timedelta(seconds=30)
MIN_READING_INTERVAL_SECONDS = 2
MAX_READING_INTERVAL_SECONDS = 3600
LIGHT_RANGES = {"brightness": (1, 100), "colorTemperature": (1700, 6500)}


def get_device(db: Session, device_id: uuid.UUID) -> Device:
    device = db.get(Device, device_id)
    if device is None:
        raise HTTPException(404, "Dispositivo não encontrado")
    return device


def validate_desired_state(kind: str, desired_state: dict) -> dict:
    """Valida parâmetros e limites suportados por tipo de dispositivo (T112)."""
    if not isinstance(desired_state, dict) or not desired_state:
        raise HTTPException(400, "desiredState não pode ser vazio")

    if kind == "sensor":
        unsupported = set(desired_state) - {"readingIntervalSeconds"}
        if unsupported:
            raise HTTPException(
                400,
                f"Parâmetro(s) não suportado(s) para sensor: {', '.join(sorted(unsupported))}",
            )
        interval = desired_state.get("readingIntervalSeconds")
        if isinstance(interval, bool) or not isinstance(interval, int):
            raise HTTPException(400, "readingIntervalSeconds deve ser um número inteiro de segundos")
        if not (MIN_READING_INTERVAL_SECONDS <= interval <= MAX_READING_INTERVAL_SECONDS):
            raise HTTPException(
                400,
                f"readingIntervalSeconds fora dos limites permitidos "
                f"({MIN_READING_INTERVAL_SECONDS}–{MAX_READING_INTERVAL_SECONDS} s)",
            )
        return {"readingIntervalSeconds": interval}

    if kind in ("light", "fan"):
        look = set(LIGHT_RANGES) | {"color"} if kind == "light" else set()
        unsupported = set(desired_state) - {"on"} - look
        if unsupported:
            raise HTTPException(
                400,
                f"Parâmetro(s) não suportado(s) para {kind}: {', '.join(sorted(unsupported))}",
            )
        on = desired_state.get("on")
        if not isinstance(on, bool):
            raise HTTPException(400, "O parâmetro 'on' deve ser booleano (true/false)")
        if len(desired_state) > 1 and not on:
            raise HTTPException(400, "Cor e brilho só podem ser pedidos com 'on': true")
        if {"color", "colorTemperature"} <= set(desired_state):
            raise HTTPException(400, "Usa 'color' ou 'colorTemperature', não os dois")
        for key, (low, high) in LIGHT_RANGES.items():
            if key in desired_state and (type(desired_state[key]) is not int or not low <= desired_state[key] <= high):
                raise HTTPException(400, f"{key} deve ser um inteiro entre {low} e {high}")
        validated = dict(desired_state)
        if "color" in validated:
            color = validated["color"]
            if not isinstance(color, str) or not re.fullmatch("#[0-9A-Fa-f]{6}", color) or color == "#000000":
                raise HTTPException(400, "color deve ser #RRGGBB e diferente de preto (para apagar, 'on': false)")
            validated["color"] = color.upper()
        return validated

    raise HTTPException(400, f"Tipo de dispositivo não suportado: {kind}")


def _enqueue_command(
    db: Session,
    device: Device,
    desired_state: dict,
    command_id: uuid.UUID | None,
) -> Command:
    validated = validate_desired_state(device.kind, desired_state)
    if command_id:
        existing = db.get(Command, command_id)
        if existing is not None:  # idempotente: mesmo commandId devolve o mesmo comando
            if existing.device_id != device.id:
                raise HTTPException(409, "commandId já usado noutro dispositivo")
            return mqtt.expire_if_needed(db, existing)
    cmd = Command(
        id=command_id or uuid.uuid4(),
        device_id=device.id,
        desired_state=validated,
        expires_at=utcnow() + COMMAND_TTL,
    )
    db.add(cmd)
    db.commit()
    mqtt.publish_command(db, cmd)
    log.info(
        "comando %s registado para dispositivo %s (%s): %s -> %s",
        cmd.id,
        device.id,
        device.kind,
        validated,
        cmd.status,
    )
    return cmd


@router.get("/devices", response_model=list[DeviceOut])
def list_devices(db: Session = Depends(get_db)):
    return db.scalars(select(Device).order_by(Device.name)).all()


@router.get("/devices/{device_id}/readings/latest", response_model=ReadingOut)
def latest_reading(device_id: uuid.UUID, db: Session = Depends(get_db)):
    get_device(db, device_id)
    reading = db.scalars(
        select(Reading).where(Reading.device_id == device_id).order_by(Reading.measured_at.desc()).limit(1)
    ).first()
    if reading is None:
        raise HTTPException(404, "Sem leituras")
    return reading


@router.post("/devices/{device_id}/commands", status_code=202, response_model=CommandOut,
             dependencies=[Depends(device_operator)])
def create_command(device_id: uuid.UUID, body: CommandIn, db: Session = Depends(get_db)):
    device = get_device(db, device_id)
    return _enqueue_command(db, device, body.desired_state, body.command_id)


@router.put("/devices/{device_id}/config", status_code=202, response_model=CommandOut,
             dependencies=[Depends(device_operator)])
def update_device_config(device_id: uuid.UUID, body: DeviceConfigIn, db: Session = Depends(get_db)):
    """Configuração remota segura e auditada de parâmetros do dispositivo (ex.: intervalo do sensor, T112)."""
    device = get_device(db, device_id)
    return _enqueue_command(
        db,
        device,
        {"readingIntervalSeconds": body.reading_interval_seconds},
        body.command_id,
    )


@router.get("/devices/{device_id}/commands", response_model=list[CommandOut])
def list_device_commands(
    device_id: uuid.UUID,
    limit: int = Query(default=20, ge=1, le=100),
    db: Session = Depends(get_db),
):
    """Histórico auditável de comandos e alterações de configuração do dispositivo."""
    get_device(db, device_id)
    cmds = db.scalars(
        select(Command).where(Command.device_id == device_id).order_by(Command.created_at.desc()).limit(limit)
    ).all()
    return [mqtt.expire_if_needed(db, c) for c in cmds]


@router.get("/commands/{command_id}", response_model=CommandOut)
def get_command(command_id: uuid.UUID, db: Session = Depends(get_db)):
    cmd = db.get(Command, command_id)
    if cmd is None:
        raise HTTPException(404, "Comando não encontrado")
    return mqtt.expire_if_needed(db, cmd)
