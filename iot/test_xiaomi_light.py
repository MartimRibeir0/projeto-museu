import pytest

pytest.importorskip("miio")

from miio import DeviceError, DeviceException

from xiaomi_light import XiaomiLight, blink


class FakeLamp:
    """Imita a yeelink.light.color5: desligada, aceita cor e brilho mas ignora-os."""

    def __init__(self, miot, on=False, stuck=False, silent=False):
        self.miot, self.on, self.stuck, self.silent, self.down = miot, on, stuck, silent, False
        self.bright, self.ct, self.rgb, self.mode = 100, 4000, 0xFF0000, 2

    def send(self, method, params):
        if self.down:
            raise DeviceException("sem resposta")
        if method.endswith("_properties") != self.miot:
            if self.silent:
                raise DeviceException("sem resposta")  # yeelink.light.color5 faz isto
            raise DeviceError({"code": -32601, "message": "Method not found."})
        if method == "get_properties":
            return [{"code": 0, "value": self.on}]
        if method == "get_prop":
            return ["on" if self.on else "off", str(self.bright), str(self.ct), str(self.rgb), "0", "0", str(self.mode)]
        if self.stuck:
            pass
        elif method == "set_properties":
            self.on = params[0]["value"]
        elif method == "set_power":
            self.on = params[0] == "on"
        elif self.on and method == "set_bright":
            self.bright = params[0]
        elif self.on and method == "set_rgb":
            self.rgb, self.mode = params[0], 1
        elif self.on and method == "set_ct_abx":
            self.ct, self.mode = params[0], 2
        return ["ok"]


def cmd(cid, on, **look):
    return {"commandId": cid, "desiredState": {"on": on, **look}}


@pytest.mark.parametrize("silent", [True, False])
@pytest.mark.parametrize("miot", [True, False])
def test_command_and_external_change(miot, silent):
    lamp = FakeLamp(miot, silent=silent)
    light = XiaomiLight("light", lamp)
    ack = light.handle(cmd("c1", True))
    assert lamp.on and ack["result"] == "applied" and ack["observedState"]["on"] is True
    lamp.on = False  # desligada na app Mi Home
    assert light.refresh() and light.state["on"] is False
    assert light.handle(cmd("c1", True)) == ack and not lamp.on  # repetido não atua


def test_ack_reports_observed_state_not_desired():
    ack = XiaomiLight("light", FakeLamp(True, stuck=True)).handle(cmd("c1", True))
    assert ack["observedState"] == {"on": False}


def test_unreachable_lamp_is_offline_and_never_applied():
    lamp = FakeLamp(True)
    light = XiaomiLight("light", lamp)
    lamp.down = True
    assert light.handle(cmd("c1", True))["result"] == "rejected"
    assert not light.online and light.state == {}
    lamp.down = False
    assert light.handle(cmd("c2", True))["result"] == "applied" and light.online


@pytest.mark.parametrize("start", [True, False])
def test_blink_restores_original_state(start):
    lamp, sent = FakeLamp(True, on=start), []
    send = lamp.send
    lamp.send = lambda m, p: (sent.append(p[0]["value"]) if m == "set_properties" else None) or send(m, p)
    assert blink(XiaomiLight("light", lamp), 2, seconds=0)
    assert sent[:4] == [not start, start, not start, start] and lamp.on is start


def test_color_white_and_brightness_from_off():
    lamp = FakeLamp(False)
    light = XiaomiLight("light", lamp)
    ack = light.handle(cmd("c1", True, color="#3366CC", brightness=40))
    assert ack["result"] == "applied" and ack["observedState"] == {"on": True, "brightness": 40, "color": "#3366CC"}
    ack = light.handle(cmd("c2", True, colorTemperature=2700))
    assert ack["observedState"] == {"on": True, "brightness": 40, "colorTemperature": 2700}


def test_hsv_mode_is_reported_as_color():
    assert XiaomiLight._parse(["on", "50", "4000", "0", "120", "100", "3"])["color"] == "#00FF00"


def test_color_on_switch_only_lamp_is_rejected():
    lamp = FakeLamp(True)
    assert XiaomiLight("light", lamp).handle(cmd("c1", True, color="#FF0000"))["result"] == "rejected" and not lamp.on
