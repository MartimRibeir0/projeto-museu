from datetime import datetime, timedelta, timezone

from simulator import Actuator, Sensor


def iso(dt):
    return dt.isoformat().replace("+00:00", "Z")


def test_apply_and_dedup():
    a = Actuator("light")
    future = iso(datetime.now(timezone.utc) + timedelta(seconds=30))
    ack = a.handle({"commandId": "c1", "desiredState": {"on": True}, "expiresAt": future})
    assert ack["result"] == "applied" and a.state == {"on": True}
    a.state = {"on": False}  # estado mudou por outro comando
    assert a.handle({"commandId": "c1", "desiredState": {"on": True}}) == ack  # repetido não atua
    assert a.state == {"on": False}


def test_expired_and_invalid():
    a = Actuator("fan")
    past = iso(datetime.now(timezone.utc) - timedelta(seconds=1))
    assert a.handle({"commandId": "c1", "desiredState": {"on": True}, "expiresAt": past})["result"] == "expired"
    assert a.handle({"commandId": "c2", "desiredState": {"on": "yes"}})["result"] == "rejected"
    assert a.handle({"desiredState": {"on": True}})["result"] == "rejected"
    assert a.handle({"commandId": "c3", "desiredState": {"readingIntervalSeconds": 10}})["result"] == "rejected"
    assert a.state == {"on": False}


def test_seen_is_bounded():
    a = Actuator("light", max_seen=2)
    for i in range(3):
        a.handle({"commandId": f"c{i}", "desiredState": {"on": bool(i % 2)}})
    assert list(a._seen) == ["c1", "c2"]


def test_sensor_interval_config_and_dedup():
    s = Sensor("sensor-1", interval_seconds=5)
    assert s.interval_seconds == 5 and s.state == {"readingIntervalSeconds": 5}

    future = iso(datetime.now(timezone.utc) + timedelta(seconds=30))
    ack = s.handle({"commandId": "cfg-1", "desiredState": {"readingIntervalSeconds": 15}, "expiresAt": future})
    assert ack["result"] == "applied" and ack["observedState"] == {"readingIntervalSeconds": 15}
    assert s.interval_seconds == 15

    # Comando repetido devolve o mesmo ack sem sobrescrever alterações posteriores
    s.state = {"readingIntervalSeconds": 30}
    assert s.handle({"commandId": "cfg-1", "desiredState": {"readingIntervalSeconds": 15}}) == ack
    assert s.interval_seconds == 30


def test_sensor_interval_bounds_and_invalid_rejected():
    s = Sensor("sensor-1", interval_seconds=5)
    past = iso(datetime.now(timezone.utc) - timedelta(seconds=1))

    assert s.handle({"commandId": "e1", "desiredState": {"readingIntervalSeconds": 10}, "expiresAt": past})["result"] == "expired"
    assert s.handle({"commandId": "b1", "desiredState": {"readingIntervalSeconds": 1}})["result"] == "rejected"
    assert s.handle({"commandId": "b2", "desiredState": {"readingIntervalSeconds": 3601}})["result"] == "rejected"
    assert s.handle({"commandId": "b3", "desiredState": {"readingIntervalSeconds": True}})["result"] == "rejected"
    assert s.handle({"commandId": "b4", "desiredState": {"readingIntervalSeconds": "10"}})["result"] == "rejected"
    assert s.handle({"commandId": "b5", "desiredState": {"on": True}})["result"] == "rejected"
    assert s.handle({"desiredState": {"readingIntervalSeconds": 10}})["result"] == "rejected"
    assert s.interval_seconds == 5
