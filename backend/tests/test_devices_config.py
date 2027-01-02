import json
import uuid

import pytest
from fastapi import FastAPI
from fastapi.testclient import TestClient

import test_api  # noqa: F401  (configura DATABASE_URL/STORAGE_DIR antes de importar app)

from app import mqtt  # noqa: E402
from app.db import Base, SessionLocal, engine  # noqa: E402
from app.routers import auth, devices  # noqa: E402

_app = FastAPI()
_app.include_router(auth.router, prefix="/api/v1")
_app.include_router(devices.router, prefix="/api/v1")
client = TestClient(_app)
API = "/api/v1"
SENSOR, LIGHT, FAN = (d[0] for d in mqtt.DEMO_DEVICES)


class FakeClient:
    def __init__(self, rc=0):
        self.rc, self.sent = rc, []

    def publish(self, topic, payload, qos):
        self.sent.append((topic, json.loads(payload)))
        return type("Info", (), {"rc": self.rc})()


@pytest.fixture(autouse=True)
def fresh_db():
    Base.metadata.drop_all(engine)
    Base.metadata.create_all(engine)
    with SessionLocal() as db:
        mqtt.seed_devices(db)
    client.headers["Authorization"] = f"Bearer {test_api.demo_token()}"
    yield


def test_sensor_interval_via_config_endpoint_and_mqtt_ack(monkeypatch):
    fake = FakeClient()
    monkeypatch.setattr(mqtt, "_client", fake)

    cid = str(uuid.uuid4())
    r = client.put(f"{API}/devices/{SENSOR}/config", json={"readingIntervalSeconds": 15, "commandId": cid})
    assert r.status_code == 202
    cmd = r.json()
    assert cmd["id"] == cid and cmd["status"] == "sent" and cmd["desiredState"] == {"readingIntervalSeconds": 15}
    topic, payload = fake.sent[0]
    assert topic == f"museu/v1/commands/{SENSOR}"
    assert payload["commandId"] == cid and payload["desiredState"] == {"readingIntervalSeconds": 15}

    # Idempotente com o mesmo commandId
    r2 = client.put(f"{API}/devices/{SENSOR}/config", json={"readingIntervalSeconds": 15, "commandId": cid})
    assert r2.status_code == 202 and r2.json() == cmd

    # Confirmação física via MQTT ack
    with SessionLocal() as db:
        mqtt.handle_message(
            db,
            f"museu/v1/ack/{SENSOR}",
            json.dumps({"commandId": cid, "result": "applied", "observedState": {"readingIntervalSeconds": 15}}).encode(),
        )
    confirmed = client.get(f"{API}/commands/{cid}").json()
    assert confirmed["status"] == "confirmed" and confirmed["observedState"] == {"readingIntervalSeconds": 15}

    sensor = next(d for d in client.get(f"{API}/devices").json() if d["id"] == str(SENSOR))
    assert sensor["observedState"] == {"readingIntervalSeconds": 15}

    # Histórico auditável de mudanças
    history = client.get(f"{API}/devices/{SENSOR}/commands").json()
    assert len(history) == 1 and history[0]["id"] == cid and history[0]["status"] == "confirmed"


def test_sensor_interval_via_commands_endpoint_and_bounds_validation(monkeypatch):
    monkeypatch.setattr(mqtt, "_client", FakeClient())

    # Válido via POST /devices/{id}/commands
    r = client.post(f"{API}/devices/{SENSOR}/commands", json={"desiredState": {"readingIntervalSeconds": 30}})
    assert r.status_code == 202 and r.json()["desiredState"] == {"readingIntervalSeconds": 30}

    # Limites e tipos inválidos
    assert client.post(f"{API}/devices/{SENSOR}/commands", json={"desiredState": {"readingIntervalSeconds": 1}}).status_code == 400
    assert client.post(f"{API}/devices/{SENSOR}/commands", json={"desiredState": {"readingIntervalSeconds": 3601}}).status_code == 400
    assert client.post(f"{API}/devices/{SENSOR}/commands", json={"desiredState": {"readingIntervalSeconds": True}}).status_code == 400
    assert client.post(f"{API}/devices/{SENSOR}/commands", json={"desiredState": {"on": True}}).status_code == 400
    assert client.put(f"{API}/devices/{SENSOR}/config", json={"readingIntervalSeconds": 1}).status_code == 422
    assert client.put(f"{API}/devices/{SENSOR}/config", json={"readingIntervalSeconds": 9999}).status_code == 422

    # Atuador não aceita readingIntervalSeconds nem valor não booleano em 'on'
    assert client.put(f"{API}/devices/{LIGHT}/config", json={"readingIntervalSeconds": 10}).status_code == 400
    assert client.post(f"{API}/devices/{LIGHT}/commands", json={"desiredState": {"readingIntervalSeconds": 10}}).status_code == 400
    assert client.post(f"{API}/devices/{FAN}/commands", json={"desiredState": {"on": 1}}).status_code == 400


def test_ack_type_mismatch_bool_vs_int_rejected(monkeypatch):
    monkeypatch.setattr(mqtt, "_client", FakeClient())
    c = client.post(f"{API}/devices/{LIGHT}/commands", json={"desiredState": {"on": True}}).json()
    with SessionLocal() as db:
        mqtt.handle_message(
            db,
            f"museu/v1/ack/{LIGHT}",
            json.dumps({"commandId": c["id"], "result": "applied", "observedState": {"on": 1}}).encode(),
        )
    assert client.get(f"{API}/commands/{c['id']}").json()["status"] == "failed"


def test_light_color_white_and_brightness():
    def send(device, state):
        return client.post(f"{API}/devices/{device}/commands", json={"desiredState": state})

    r = send(LIGHT, {"on": True, "color": "#ff8800", "brightness": 40})
    assert r.status_code == 202 and r.json()["desiredState"] == {"on": True, "color": "#FF8800", "brightness": 40}
    assert send(LIGHT, {"on": True, "colorTemperature": 2700}).status_code == 202
    for bad in [
        {"color": "#FF0000"},
        {"on": False, "brightness": 40},
        {"on": True, "brightness": 0},
        {"on": True, "brightness": True},
        {"on": True, "color": "red"},
        {"on": True, "color": "#000000"},
        {"on": True, "color": 5},
        {"on": True, "colorTemperature": 7000},
        {"on": True, "color": "#FF0000", "colorTemperature": 3000},
    ]:
        assert send(LIGHT, bad).status_code == 400, bad
    assert send(FAN, {"on": True, "brightness": 40}).status_code == 400
