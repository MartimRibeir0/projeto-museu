"""Ciclo de vida da análise de IA (T074)."""

import uuid
from datetime import timedelta

import pytest
from sqlalchemy import update
from test_api import API, client, fresh_db, upload  # noqa: F401

from app import analysis, config, ml
from app.db import SessionLocal
from app.models import AnalysisTask, utcnow


@pytest.fixture
def photo_id(monkeypatch):
    pid = upload().json()["id"]  # ainda sem IA: não cria tarefa
    monkeypatch.setattr(config, "ML_URL", "http://ml")
    return pid


def status(task_id):
    return client.get(f"{API}/analysis/{task_id}").json()


def new_task(photo_id):
    with SessionLocal() as db:
        return analysis.request(db, uuid.UUID(photo_id))


def test_lifecycle_pending_running_done(photo_id, monkeypatch):
    seen = []

    def classify(*_):
        seen.append(status(task.id)["status"])
        return "m1", [{"name": "cat", "score": 0.8}]

    monkeypatch.setattr(ml, "classify", classify)
    task, created = new_task(photo_id)
    assert created and status(task.id)["status"] == "pending"
    analysis.run(task.id)
    out = status(task.id)
    assert seen == ["running"]
    assert (out["taskId"], out["photoId"], out["status"], out["modelVersion"]) == (str(task.id), photo_id, "done", "m1")
    assert out["labels"] == [{"name": "cat", "score": 0.8, "source": "ai", "modelVersion": "m1", "confirmed": False}]
    assert client.get(f"{API}/photos/{photo_id}").json()["labels"] == out["labels"]


def test_duplicates_share_the_task_and_run_once(photo_id, monkeypatch):
    calls = []
    monkeypatch.setattr(ml, "classify", lambda *_: calls.append(1) or ("m1", []))
    task, _ = new_task(photo_id)
    r = client.post(f"{API}/photos/{photo_id}/analyze")
    assert r.status_code == 202 and r.json()["taskId"] == str(task.id) and calls == []
    analysis.run(task.id)
    analysis.run(task.id)
    assert calls == [1]
    # depois de terminar, um novo pedido é uma análise nova
    assert client.post(f"{API}/photos/{photo_id}/analyze").json()["taskId"] != str(task.id)
    assert calls == [1, 1]


@pytest.mark.parametrize("error,detail", [
    (ml.MLUnavailable("Serviço de IA indisponível"), "Serviço de IA indisponível"),
    (RuntimeError("/data/segredo"), "Erro interno na análise da fotografia."),
])
def test_failure_is_visible_and_can_be_retried(photo_id, monkeypatch, error, detail):
    def boom(*_):
        raise error

    monkeypatch.setattr(ml, "classify", boom)
    first = client.post(f"{API}/photos/{photo_id}/analyze").json()
    out = status(first["taskId"])
    assert (out["status"], out["detail"], out["labels"]) == ("failed", detail, None)
    monkeypatch.setattr(ml, "classify", lambda *_: ("m1", []))
    again = client.post(f"{API}/photos/{photo_id}/analyze").json()
    assert again["taskId"] != first["taskId"] and status(again["taskId"])["status"] == "done"


def test_interrupted_task_expires(photo_id):
    task, _ = new_task(photo_id)
    with SessionLocal() as db:
        db.execute(update(AnalysisTask).values(
            status="running", updated_at=utcnow() - timedelta(seconds=config.ANALYSIS_STALE_SECONDS + 1)))
        db.commit()
    assert status(task.id)["status"] == "failed"
    assert new_task(photo_id)[1]


def test_unknown_task_is_404():
    assert client.get(f"{API}/analysis/{uuid.uuid4()}").status_code == 404
