import io
import os
import tempfile
import uuid

tmp = tempfile.mkdtemp()
os.environ["DATABASE_URL"] = f"sqlite:///{tmp}/test.db"
os.environ["STORAGE_DIR"] = f"{tmp}/storage"

import pytest  # noqa: E402
from fastapi.testclient import TestClient  # noqa: E402
from PIL import Image  # noqa: E402

from app import auth  # noqa: E402
from app.db import Base, SessionLocal, engine  # noqa: E402
from app.main import app  # noqa: E402
from app.models import Device, User  # noqa: E402

API = "/api/v1"
client = TestClient(app)


def demo_token() -> str:
    """Sessão da conta de demonstração, criada diretamente (o login tem testes próprios em test_auth.py)."""
    with SessionLocal() as db:
        user = db.get(User, auth.DEMO_USER_ID)
        if user is None:
            user = User(id=auth.DEMO_USER_ID, name="Demo", can_control_devices=True)
            db.add(user)
            db.commit()
        return auth.create_session(db, user)[0]


@pytest.fixture(autouse=True)
def fresh_db():
    Base.metadata.drop_all(engine)
    Base.metadata.create_all(engine)
    client.headers["Authorization"] = f"Bearer {demo_token()}"


def png(w=800, h=600) -> bytes:
    buf = io.BytesIO()
    Image.new("RGB", (w, h), "blue").save(buf, "PNG")
    return buf.getvalue()


def upload(data=None, name="a.png", ctype="image/png"):
    return client.post(f"{API}/photos", files={"file": (name, data or png(), ctype)})


def test_health():
    assert client.get(f"{API}/health").json() == {"status": "ok"}


def test_upload_and_files():
    r = upload()
    assert r.status_code == 201, r.text
    p = r.json()
    assert (p["width"], p["height"], p["mimeType"], p["version"]) == (800, 600, "image/png", 1)
    assert p["createdAt"].endswith("Z")
    thumb = client.get(p["thumbnailUrl"])
    assert thumb.status_code == 200
    assert max(Image.open(io.BytesIO(thumb.content)).size) == 400
    assert client.get(p["fileUrl"]).content == png()


def test_upload_rejects_non_image_even_with_image_content_type():
    assert upload(b"not an image", ctype="image/jpeg").status_code == 415


def test_upload_ignores_client_filename():
    p = upload(name="../../evil.png").json()
    assert client.get(p["fileUrl"]).status_code == 200
    assert not os.path.exists(os.path.join(tmp, "evil.png"))


def test_upload_too_big(monkeypatch):
    from app import config

    monkeypatch.setattr(config, "MAX_UPLOAD_BYTES", 10)
    assert upload().status_code == 413


def test_patch_labels_and_version():
    pid = upload().json()["id"]
    r = client.patch(
        f"{API}/photos/{pid}",
        json={
            "title": "Praia",
            "memory": "Férias",
            "labels": [
                {"name": "praia", "score": 0.9, "source": "ai", "modelVersion": "m1"},
                {"name": "familia", "source": "human", "confirmed": True},
            ],
        },
    )
    assert r.status_code == 200, r.text
    p = r.json()
    assert p["title"] == "Praia" and p["version"] == 2
    assert {lbl["name"]: lbl["confirmed"] for lbl in p["labels"]} == {"praia": False, "familia": True}
    # filtro por etiqueta só usa categorias confirmadas
    assert len(client.get(f"{API}/photos", params={"label": "familia"}).json()) == 1
    assert client.get(f"{API}/photos", params={"label": "praia"}).json() == []
    # pesquisa por título (?q=) insensível a maiúsculas
    assert len(client.get(f"{API}/photos", params={"q": "prai"}).json()) == 1
    assert client.get(f"{API}/photos", params={"q": "inexistente"}).json() == []


def test_delete_photo_removes_files():
    before = {d: set(os.listdir(f"{tmp}/storage/{d}")) for d in ("originals", "thumbs")}
    p = upload().json()
    assert client.delete(f"{API}/photos/{p['id']}").status_code == 204
    assert client.get(f"{API}/photos/{p['id']}").status_code == 404
    assert {d: set(os.listdir(f"{tmp}/storage/{d}")) for d in before} == before


def test_exhibition_flow():
    ex = client.post(f"{API}/exhibitions", json={"name": "Verão"}).json()
    a, b = upload().json()["id"], upload().json()["id"]
    client.put(f"{API}/exhibitions/{ex['id']}/photos/{a}", json={"position": 1})
    r = client.put(f"{API}/exhibitions/{ex['id']}/photos/{b}", json={"position": 0})
    assert [x["photoId"] for x in r.json()["photos"]] == [b, a]
    assert client.get(f"{API}/photos/{a}").json()["exhibitionIds"] == [ex["id"]]
    assert len(client.get(f"{API}/photos", params={"exhibitionId": ex["id"]}).json()) == 2

    assert client.patch(f"{API}/exhibitions/{ex['id']}", json={"name": "Verão 26"}).json()["name"] == "Verão 26"
    assert client.delete(f"{API}/exhibitions/{ex['id']}/photos/{a}").status_code == 204
    assert client.delete(f"{API}/exhibitions/{ex['id']}").status_code == 204
    assert client.get(f"{API}/photos/{b}").status_code == 200  # fotos ficam na coleção


def test_collection_reorder_persists():
    p1 = upload().json()["id"]
    p2 = upload().json()["id"]
    p3 = upload().json()["id"]

    # Ordem invertida gravada no backend via PUT /photos/order
    r = client.put(f"{API}/photos/order", json={"photoIds": [p1, p3, p2]})
    assert r.status_code == 200, r.text
    assert [p["id"] for p in r.json()] == [p1, p3, p2]
    assert [p["position"] for p in r.json()] == [0, 1, 2]

    # GET /photos seguinte mantém exatamente a ordem persistida
    listed = client.get(f"{API}/photos").json()
    assert [p["id"] for p in listed] == [p1, p3, p2]

    # ID inexistente devolve 404
    assert client.put(f"{API}/photos/order", json={"photoIds": [str(uuid.uuid4())]}).status_code == 404


def test_not_found_and_validation():
    missing = uuid.uuid4()
    assert client.get(f"{API}/photos/{missing}").status_code == 404
    assert client.get(f"{API}/exhibitions/not-a-uuid").status_code == 422
    assert client.post(f"{API}/exhibitions", json={"name": ""}).status_code == 422


def test_commands_idempotent():
    with SessionLocal() as db:
        light, sensor = Device(kind="light", name="Luz"), Device(kind="sensor", name="Temp")
        db.add_all([light, sensor])
        db.commit()
        light_id, sensor_id = str(light.id), str(sensor.id)

    assert len(client.get(f"{API}/devices").json()) == 2
    cid = str(uuid.uuid4())
    body = {"desiredState": {"on": True}, "commandId": cid}
    r1 = client.post(f"{API}/devices/{light_id}/commands", json=body)
    r2 = client.post(f"{API}/devices/{light_id}/commands", json=body)
    assert r1.status_code == r2.status_code == 202
    assert r1.json() == r2.json() and r1.json()["status"] == "requested"
    assert client.get(f"{API}/commands/{cid}").json()["id"] == cid
    assert client.post(f"{API}/devices/{sensor_id}/commands", json=body).status_code == 400
    assert client.get(f"{API}/devices/{sensor_id}/readings/latest").status_code == 404


def test_list_photos_by_exhibition_uses_contract_param():
    a, b = upload().json(), upload().json()
    ex = client.post(f"{API}/exhibitions", json={"name": "Férias"}).json()
    client.put(f"{API}/exhibitions/{ex['id']}/photos/{a['id']}", json={"position": 0})
    got = client.get(f"{API}/photos", params={"exhibitionId": ex["id"]}).json()
    assert [p["id"] for p in got] == [a["id"]]
    assert len(client.get(f"{API}/photos").json()) == 2


def test_analyze_without_ml_service_is_503():
    pid = upload().json()["id"]
    assert client.post(f"{API}/photos/{pid}/analyze").status_code == 503


def test_analyze_keeps_human_labels_and_replaces_ai_suggestions(monkeypatch):
    from app import config, ml

    monkeypatch.setattr(config, "ML_URL", "http://ml")
    results = iter([
        ("m1", [{"name": "cat", "score": 0.8}, {"name": "dog", "score": 0.1}]),
        ("m1", [{"name": "Cat", "score": 0.9}, {"name": "owl", "score": 0.2}]),
    ])
    monkeypatch.setattr(ml, "classify", lambda data, mime: next(results))

    photo = client.get(f"{API}/photos/{upload().json()['id']}").json()  # upload já pede sugestões
    assert {(l["name"], l["source"], l["confirmed"]) for l in photo["labels"]} == {
        ("cat", "ai", False), ("dog", "ai", False)}

    client.patch(f"{API}/photos/{photo['id']}", json={"labels": [{"name": "cat", "source": "human", "confirmed": True}]})
    assert client.post(f"{API}/photos/{photo['id']}/analyze").status_code == 202
    out = client.get(f"{API}/photos/{photo['id']}").json()
    assert [(l["name"], l["source"]) for l in out["labels"]] == [("cat", "human"), ("owl", "ai")]
    assert out["labels"][1]["modelVersion"] == "m1"


def test_upload_survives_ml_failure(monkeypatch):
    from app import config, ml

    monkeypatch.setattr(config, "ML_URL", "http://ml")

    def boom(*_):
        raise ml.MLUnavailable("down")

    monkeypatch.setattr(ml, "classify", boom)
    r = upload()
    assert r.status_code == 201 and r.json()["labels"] == []
