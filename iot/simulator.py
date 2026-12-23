"""Simulador do módulo IoT (substitui o ESP32 até haver hardware) — contrato em contracts/v1.md §4.

Uso: python iot/simulator.py --host localhost --interval 5
Publica temperatura simulada e estado (retido, com LWT offline) do sensor, luz e ventoinha,
e aplica comandos `setDesiredState` (ligar/desligar atuadores e configurar intervalo do sensor)
com ack, deduplicação por commandId e expiração.
"""

import argparse
import json
import logging
import random
import threading
from collections import OrderedDict
from datetime import datetime, timezone

PREFIX = "museu/v1"
MIN_READING_INTERVAL_SECONDS = 2
MAX_READING_INTERVAL_SECONDS = 3600
log = logging.getLogger("iot-sim")


def now_iso() -> str:
    return datetime.now(timezone.utc).isoformat().replace("+00:00", "Z")


def parse_iso(s: str) -> datetime:
    return datetime.fromisoformat(s.replace("Z", "+00:00"))


class Actuator:
    """Luz ou ventoinha: estado observado + memória dos últimos commandId."""

    def __init__(self, device_id: str, max_seen: int = 100):
        self.device_id = device_id
        self.state = {"on": False}
        self._seen: OrderedDict[str, dict] = OrderedDict()
        self._max_seen = max_seen

    def handle(self, payload: dict, now: datetime | None = None) -> dict:
        """Devolve o ack. Repetidos devolvem o ack original sem voltar a atuar."""
        cid = payload.get("commandId")
        if not cid:
            return {"commandId": None, "result": "rejected", "observedState": dict(self.state), "ts": now_iso()}
        if cid in self._seen:
            return self._seen[cid]

        now = now or datetime.now(timezone.utc)
        desired = payload.get("desiredState")
        expires = payload.get("expiresAt")
        if expires and parse_iso(expires) < now:
            result = "expired"
        elif not isinstance(desired, dict) or set(desired) != {"on"} or not isinstance(desired.get("on"), bool):
            result = "rejected"
        else:
            self.state = {"on": desired["on"]}  # no ESP32: escrever GPIO e ler de volta
            result = "applied"

        ack = {"commandId": cid, "result": result, "observedState": dict(self.state), "ts": now_iso()}
        self._seen[cid] = ack
        if len(self._seen) > self._max_seen:
            self._seen.popitem(last=False)
        return ack


class Sensor:
    """Sensor de temperatura com intervalo de leitura configurável remotamente (T112)."""

    def __init__(self, device_id: str, interval_seconds: int = 5, max_seen: int = 100):
        self.device_id = device_id
        clamped = max(MIN_READING_INTERVAL_SECONDS, min(MAX_READING_INTERVAL_SECONDS, int(interval_seconds)))
        self.state = {"readingIntervalSeconds": clamped}
        self._seen: OrderedDict[str, dict] = OrderedDict()
        self._max_seen = max_seen

    @property
    def interval_seconds(self) -> int:
        return int(self.state["readingIntervalSeconds"])

    def handle(self, payload: dict, now: datetime | None = None) -> dict:
        """Aplica configuração suportada (readingIntervalSeconds dentro de limites seguros)."""
        cid = payload.get("commandId")
        if not cid:
            return {"commandId": None, "result": "rejected", "observedState": dict(self.state), "ts": now_iso()}
        if cid in self._seen:
            return self._seen[cid]

        now = now or datetime.now(timezone.utc)
        desired = payload.get("desiredState")
        expires = payload.get("expiresAt")
        if expires and parse_iso(expires) < now:
            result = "expired"
        elif not isinstance(desired, dict) or set(desired) != {"readingIntervalSeconds"}:
            result = "rejected"
        else:
            interval = desired.get("readingIntervalSeconds")
            if (
                isinstance(interval, bool)
                or not isinstance(interval, int)
                or not (MIN_READING_INTERVAL_SECONDS <= interval <= MAX_READING_INTERVAL_SECONDS)
            ):
                result = "rejected"
            else:
                self.state = {"readingIntervalSeconds": interval}
                result = "applied"

        ack = {"commandId": cid, "result": result, "observedState": dict(self.state), "ts": now_iso()}
        self._seen[cid] = ack
        if len(self._seen) > self._max_seen:
            self._seen.popitem(last=False)
        return ack


def run(host: str, port: int, interval: float, sensor_id: str, light_id: str, fan_id: str) -> None:
    import paho.mqtt.client as mqtt

    sensor = Sensor(sensor_id, interval_seconds=max(MIN_READING_INTERVAL_SECONDS, int(round(interval))))
    devices: dict[str, Actuator | Sensor] = {
        sensor_id: sensor,
        light_id: Actuator(light_id),
        fan_id: Actuator(fan_id),
    }
    interval_changed = threading.Event()
    client = mqtt.Client(mqtt.CallbackAPIVersion.VERSION2, client_id="museu-iot-sim")
    # LWT só cobre um tópico por ligação; usa-se o do sensor como disponibilidade do módulo.
    client.will_set(f"{PREFIX}/status/{sensor_id}", json.dumps({"online": False}), qos=1, retain=True)

    def publish_status(device_id: str, observed: dict | None) -> None:
        body = {"online": True, "observedState": observed, "ts": now_iso()}
        client.publish(f"{PREFIX}/status/{device_id}", json.dumps(body), qos=1, retain=True)

    def on_connect(c, _userdata, _flags, reason, _props):
        log.info("ligado ao broker %s:%s (%s)", host, port, reason)
        for dev_id, dev in devices.items():
            c.subscribe(f"{PREFIX}/commands/{dev_id}", qos=1)
            publish_status(dev_id, dev.state)

    def on_message(c, _userdata, msg):
        dev_id = msg.topic.rsplit("/", 1)[-1]
        dev = devices.get(dev_id)
        if dev is None:
            return
        try:
            payload = json.loads(msg.payload)
        except ValueError:
            log.warning("payload inválido em %s", msg.topic)
            return
        ack = dev.handle(payload)
        log.info("comando %s -> %s %s", payload.get("commandId"), ack["result"], ack["observedState"])
        c.publish(f"{PREFIX}/ack/{dev_id}", json.dumps(ack), qos=1)
        publish_status(dev_id, dev.state)
        if dev_id == sensor_id and ack["result"] == "applied":
            interval_changed.set()

    client.on_connect = on_connect
    client.on_message = on_message
    client.reconnect_delay_set(min_delay=1, max_delay=30)
    client.connect(host, port, keepalive=30)
    client.loop_start()

    temp = 21.0
    try:
        while True:
            temp = round(min(30.0, max(15.0, temp + random.uniform(-0.3, 0.3))), 1)
            reading = {"value": temp, "unit": "C", "measuredAt": now_iso()}
            client.publish(f"{PREFIX}/readings/{sensor_id}", json.dumps(reading), qos=1)
            log.info("leitura %s (intervalo=%ss)", reading, sensor.interval_seconds)
            interval_changed.clear()
            interval_changed.wait(timeout=sensor.interval_seconds)
    except KeyboardInterrupt:
        pass
    finally:
        client.publish(f"{PREFIX}/status/{sensor_id}", json.dumps({"online": False}), qos=1, retain=True)
        client.loop_stop()
        client.disconnect()


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("--host", default="localhost")
    ap.add_argument("--port", type=int, default=1883)
    ap.add_argument("--interval", type=float, default=5.0)
    ap.add_argument("--sensor-id", default="00000000-0000-4000-8000-0000000000a1")
    ap.add_argument("--light-id", default="00000000-0000-4000-8000-0000000000a2")
    ap.add_argument("--fan-id", default="00000000-0000-4000-8000-0000000000a3")
    a = ap.parse_args()
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(message)s")
    run(a.host, a.port, a.interval, a.sensor_id, a.light_id, a.fan_id)
