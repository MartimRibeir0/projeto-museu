"""Ponte entre a lâmpada Xiaomi (miIO, rede local) e o MQTT do museu — contrato em contracts/v1.md §4.

Uso: definir XIAOMI_IP e XIAOMI_TOKEN no ambiente e correr python iot/xiaomi_light.py --host localhost
Ocupa o lugar da luz simulada: correr o simulador com --no-light.
"""

import argparse
import json
import logging
import os
import queue
import time
from colorsys import hsv_to_rgb

from miio import Device, DeviceError, DeviceException

from simulator import LIGHT_ID, PREFIX, Light, now_iso

POLL_SECONDS = 5
FADE_MS = 300
PROPS = ["power", "bright", "ct", "rgb", "hue", "sat", "color_mode"]
# shortcut: interruptor em siid 2 / piid 1, como nas lâmpadas MIoT comuns; mudar se o modelo usar outro.
SWITCH = {"did": "light", "siid": 2, "piid": 1}
log = logging.getLogger("xiaomi")


class XiaomiLight(Light):
    """Luz cujo estado é sempre o lido da lâmpada, nunca o pedido."""

    def __init__(self, device_id: str, lamp: Device):
        super().__init__(device_id)
        self.lamp = lamp
        self.state = {}  # desconhecido até à primeira leitura
        self.online = False
        self._miot: bool | None = None  # protocolo descoberto na primeira leitura

    def _read(self) -> dict:
        if not self._miot:
            try:
                state = self._parse(self.lamp.send("get_prop", PROPS))
                self._miot = False
                return state
            except (DeviceException, IndexError, TypeError, ValueError) as e:
                # há modelos que ignoram em silêncio o protocolo que não conhecem: só desistir se já era este
                if self._miot is False:
                    raise DeviceException(f"a lâmpada não devolveu o estado: {e}") from e
        prop = self.lamp.send("get_properties", [SWITCH])[0]
        if not isinstance(prop, dict) or prop.get("code") != 0 or not isinstance(prop.get("value"), bool):
            raise DeviceException(f"estado inesperado: {prop!r}")
        self._miot = True
        # shortcut: em lâmpadas MIoT só o interruptor; acrescentar brilho e cor se o grupo tiver uma.
        return {"on": prop["value"]}

    @staticmethod
    def _parse(values: list) -> dict:
        power, bright, ct, rgb, hue, sat, mode = values
        if power not in ("on", "off"):
            raise ValueError(f"estado inesperado: {power!r}")
        state = {"on": power == "on", "brightness": int(bright)}
        if str(mode) == "1":
            state["color"] = f"#{int(rgb):06X}"
        elif str(mode) == "3":  # cor escolhida por matiz/saturação noutra app
            state["color"] = "#" + "".join(f"{round(c * 255):02X}" for c in hsv_to_rgb(int(hue) / 360, int(sat) / 100, 1))
        else:
            state["colorTemperature"] = int(ct)
        return state

    def refresh(self) -> bool:
        for attempt in range(2):  # a lâmpada recusa uma leitura de vez em quando logo a seguir a um comando
            try:
                self.state = self._read()
                self.online = True
                return True
            except DeviceError:
                if attempt == 0:
                    time.sleep(0.3)
                    continue
                log.warning("a lâmpada recusou a leitura do estado")
            except (DeviceException, OSError) as e:
                log.warning("sem resposta da lâmpada (ligada à corrente? IP e token certos?): %s", e)
                break
        self.online = False
        return False

    def write(self, desired: dict) -> bool:
        if self._miot is None and not self.refresh():
            return False
        if self._miot and set(desired) != {"on"}:
            return False
        try:
            if self._miot:
                self.lamp.send("set_properties", [{**SWITCH, "value": desired["on"]}])
            else:
                # primeiro ligar: desligada, a lâmpada responde ok à cor e ao brilho mas ignora-os
                self.lamp.send("set_power", ["on" if desired["on"] else "off"])
                if "color" in desired:
                    self.lamp.send("set_rgb", [int(desired["color"][1:], 16), "smooth", FADE_MS])
                if "colorTemperature" in desired:
                    self.lamp.send("set_ct_abx", [desired["colorTemperature"], "smooth", FADE_MS])
                if "brightness" in desired:
                    self.lamp.send("set_bright", [desired["brightness"], "smooth", FADE_MS])
        except (DeviceException, OSError) as e:
            log.warning("comando falhou: %s", e)
            self.refresh()
            return False
        return self.refresh()


def blink(light: XiaomiLight, times: int, seconds: float = 1.0) -> bool:
    """Pisca a lâmpada sem passar pelo MQTT e deixa-a como estava, mesmo com Ctrl+C."""
    if not light.refresh():
        return False
    original = light.state["on"]
    try:
        for _ in range(times):
            for on in (not original, original):
                if not light.write({"on": on}):
                    return False
                log.info("lâmpada %s", "ligada" if light.state["on"] else "desligada")
                time.sleep(seconds)
    except KeyboardInterrupt:
        pass
    finally:
        light.write({"on": original})
    return True


def run(host: str, port: int, light: XiaomiLight) -> None:
    import paho.mqtt.client as mqtt

    status_topic = f"{PREFIX}/status/{light.device_id}"
    offline = json.dumps({"online": False})
    commands: queue.Queue[dict] = queue.Queue()
    client = mqtt.Client(mqtt.CallbackAPIVersion.VERSION2, client_id="museu-xiaomi-light")
    client.will_set(status_topic, offline, qos=1, retain=True)

    def on_connect(c, _userdata, _flags, reason, _props):
        log.info("ligado ao broker %s:%s (%s)", host, port, reason)
        c.subscribe(f"{PREFIX}/commands/{light.device_id}", qos=1)

    def on_message(_c, _userdata, msg):
        try:
            payload = json.loads(msg.payload)
        except ValueError:
            payload = None
        if isinstance(payload, dict):
            commands.put(payload)  # a lâmpada pode demorar; não bloquear a thread do paho
        else:
            log.warning("payload inválido em %s", msg.topic)

    def publish_status() -> None:
        body = {"online": True, "observedState": light.state, "ts": now_iso()} if light.online else {"online": False}
        client.publish(status_topic, json.dumps(body), qos=1, retain=True)

    client.on_connect = on_connect
    client.on_message = on_message
    client.reconnect_delay_set(min_delay=1, max_delay=30)
    client.connect(host, port, keepalive=30)
    client.loop_start()
    try:
        light.refresh()
        publish_status()
        while True:
            try:
                payload = commands.get(timeout=POLL_SECONDS)
            except queue.Empty:
                light.refresh()  # apanha mudanças feitas na app Mi Home ou no interruptor
            else:
                try:
                    ack = light.handle(payload)
                except (TypeError, ValueError):
                    log.warning("comando mal formado: %s", payload)
                    continue
                log.info("comando %s -> %s %s", ack["commandId"], ack["result"], ack["observedState"])
                client.publish(f"{PREFIX}/ack/{light.device_id}", json.dumps(ack), qos=1)
            publish_status()
    except KeyboardInterrupt:
        pass
    finally:
        client.publish(status_topic, offline, qos=1, retain=True).wait_for_publish(timeout=2)
        client.loop_stop()
        client.disconnect()


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("--host", default="localhost")
    ap.add_argument("--port", type=int, default=1883)
    ap.add_argument("--light-id", default=LIGHT_ID)
    ap.add_argument("--blink", type=int, metavar="N", help="piscar N vezes e sair (teste, sem MQTT)")
    a = ap.parse_args()
    ip, token = os.environ.get("XIAOMI_IP"), os.environ.get("XIAOMI_TOKEN")
    if not ip or not token:
        ap.error("definir XIAOMI_IP e XIAOMI_TOKEN no ambiente")
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(message)s")
    light = XiaomiLight(a.light_id, Device(ip, token, timeout=2))
    if a.blink:
        raise SystemExit(0 if blink(light, a.blink) else 1)
    run(a.host, a.port, light)
