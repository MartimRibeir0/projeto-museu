"""Contas, sessões e permissões (T075, T076)."""

import uuid
from datetime import timedelta

import pytest
from sqlalchemy import update
from test_api import API, app, client, fresh_db, png, upload  # noqa: F401

from app import auth, config, manage
from app.db import SessionLocal
from app.models import AuthSession, Device, utcnow
from fastapi.testclient import TestClient

anon = TestClient(app)


def register(email="ana@example.com", password="palavra-passe"):
    return anon.post(f"{API}/auth/register", json={"name": "Ana", "email": email, "password": password})


def bearer(r):
    return {"Authorization": f"Bearer {r.json()['token']}"}


def test_register_login_me_logout():
    r = register(" Ana@Example.com ")
    assert r.status_code == 201, r.text
    assert r.json()["user"]["email"] == "ana@example.com" and r.json()["user"]["canControlDevices"] is False
    assert "password" not in r.text.lower()
    assert register("ANA@example.com").status_code == 409

    login = anon.post(f"{API}/auth/login", json={"email": "ana@example.com", "password": "palavra-passe"})
    assert login.status_code == 200
    h = bearer(login)
    assert anon.get(f"{API}/auth/me", headers=h).json()["name"] == "Ana"
    assert anon.post(f"{API}/auth/logout", headers=h).status_code == 204
    assert anon.get(f"{API}/auth/me", headers=h).status_code == 401
    assert anon.get(f"{API}/auth/me", headers=bearer(r)).status_code == 200  # a outra sessão continua


@pytest.mark.parametrize("email,password", [("ana@example.com", "errada"), ("ninguem@example.com", "palavra-passe")])
def test_bad_login_is_401(email, password):
    register()
    assert anon.post(f"{API}/auth/login", json={"email": email, "password": password}).status_code == 401


def test_every_route_except_public_ones_needs_a_session():
    public = {"/health", "/auth/login", "/auth/register"}
    checked = 0
    for path, methods in app.openapi()["paths"].items():
        if path.removeprefix(API) in public:
            continue
        url = path
        for name in ("photo_id", "exhibition_id", "device_id", "command_id", "task_id"):
            url = url.replace("{%s}" % name, str(uuid.uuid4()))
        for method in methods:
            for headers in ({}, {"Authorization": "Bearer inventado"}, {"Authorization": "Basic YTpi"}):
                r = anon.request(method, url, headers=headers)
                assert r.status_code == 401, (method, path, r.status_code)
                assert r.headers["www-authenticate"] == "Bearer"
            checked += 1
    assert checked > 20


def test_expired_session_is_401():
    h = bearer(register())
    with SessionLocal() as db:
        db.execute(update(AuthSession).values(expires_at=utcnow() - timedelta(seconds=1)))
        db.commit()
    assert anon.get(f"{API}/photos", headers=h).status_code == 401


def test_other_user_cannot_reach_photos_images_or_exhibitions():
    photo = upload().json()
    ex = client.post(f"{API}/exhibitions", json={"name": "Privada"}).json()
    h = bearer(register())
    url = f"{API}/photos/{photo['id']}"
    for path in (url, photo["fileUrl"], photo["thumbnailUrl"], f"{API}/exhibitions/{ex['id']}"):
        assert anon.get(path, headers=h).status_code == 403, path
    assert anon.patch(url, json={"title": "x"}, headers=h).status_code == 403
    assert anon.post(f"{url}/analyze", headers=h).status_code == 403
    assert anon.delete(url, headers=h).status_code == 403
    assert anon.get(f"{API}/photos", headers=h).json() == []
    assert client.get(url).status_code == 200


def test_images_are_private_and_do_not_leak_server_paths():
    r = upload(name="segredo.png")
    photo = r.json()
    img = client.get(photo["fileUrl"])
    assert img.headers["cache-control"] == "private, no-cache"
    for text in (r.text, str(img.headers)):
        assert "segredo" not in text and "originals" not in text and str(config.STORAGE_DIR) not in text
    for f in (config.STORAGE_DIR / "originals").iterdir():
        f.unlink()
    gone = client.get(photo["fileUrl"])
    assert gone.status_code == 404 and gone.json() == {"detail": "Imagem não encontrada"}


def test_iot_reading_and_control_are_separate_permissions():
    with SessionLocal() as db:
        light = Device(kind="light", name="Luz")
        db.add(light)
        db.commit()
        url = f"{API}/devices/{light.id}"
    h = bearer(register())
    body = {"desiredState": {"on": True}}
    assert len(anon.get(f"{API}/devices", headers=h).json()) == 1
    assert anon.get(f"{url}/commands", headers=h).status_code == 200
    assert anon.post(f"{url}/commands", json=body, headers=h).status_code == 403
    assert anon.put(f"{url}/config", json={"readingIntervalSeconds": 10}, headers=h).status_code == 403

    assert manage.main(["iot-grant", "ana@example.com"]) == 0
    assert anon.post(f"{url}/commands", json=body, headers=h).status_code == 202
    assert manage.main(["iot-revoke", "ana@example.com"]) == 0
    assert anon.post(f"{url}/commands", json=body, headers=h).status_code == 403


def test_demo_account_follows_configured_password(monkeypatch):
    def seed(password):
        monkeypatch.setattr(config, "DEMO_PASSWORD", password)
        with SessionLocal() as db:
            auth.seed_demo_user(db)

    def login(password):
        return anon.post(f"{API}/auth/login", json={"email": config.DEMO_EMAIL, "password": password})

    seed("")
    assert login("x").status_code == 401  # sem palavra-passe configurada não há entrada
    seed("primeira")
    first = login("primeira")
    assert first.status_code == 200 and first.json()["user"]["canControlDevices"] is True
    seed("primeira")
    assert anon.get(f"{API}/auth/me", headers=bearer(first)).status_code == 200  # reiniciar não termina sessões
    seed("segunda")
    assert anon.get(f"{API}/auth/me", headers=bearer(first)).status_code == 401
    assert login("primeira").status_code == 401 and login("segunda").status_code == 200


def test_demo_seed_survives_email_taken_by_another_account(monkeypatch):
    register("outra@example.com")
    monkeypatch.setattr(config, "DEMO_EMAIL", "outra@example.com")
    monkeypatch.setattr(config, "DEMO_PASSWORD", "qualquer")
    with SessionLocal() as db:
        auth.seed_demo_user(db)  # não impede o arranque
