"""Análise de IA com estado (T074): pending -> running -> done | failed, guardado na base de dados."""

import logging
import uuid
from datetime import timedelta

from sqlalchemy import select, update
from sqlalchemy.exc import IntegrityError
from sqlalchemy.orm import Session

from . import config, ml, storage
from .db import SessionLocal
from .models import ACTIVE_STATUSES, AnalysisTask, Label, Photo, as_utc, utcnow

log = logging.getLogger("museu.analysis")


def expire_if_stale(db: Session, task: AnalysisTask) -> AnalysisTask:
    """Uma tarefa interrompida (ex.: reinício do servidor) não pode ficar ativa para sempre. Avaliado ao ler."""
    limit = utcnow() - timedelta(seconds=config.ANALYSIS_STALE_SECONDS)
    if task.status in ACTIVE_STATUSES and as_utc(task.updated_at) < limit:
        db.execute(
            update(AnalysisTask)
            .where(AnalysisTask.id == task.id, AnalysisTask.status.in_(ACTIVE_STATUSES))
            .values(status="failed", detail="A análise foi interrompida. Tenta novamente.")
            .execution_options(synchronize_session=False)
        )
        db.commit()
        db.refresh(task)
    return task


def _active(db: Session, photo_id: uuid.UUID) -> AnalysisTask | None:
    task = db.scalar(
        select(AnalysisTask).where(AnalysisTask.photo_id == photo_id, AnalysisTask.status.in_(ACTIVE_STATUSES))
    )
    if task is not None and expire_if_stale(db, task).status in ACTIVE_STATUSES:
        return task
    return None


def request(db: Session, photo_id: uuid.UUID) -> tuple[AnalysisTask, bool]:
    """Devolve (tarefa, nova?). Com uma análise ativa da mesma fotografia devolve essa, sem criar outra."""
    for _ in range(3):
        if task := _active(db, photo_id):
            return task, False
        task = AnalysisTask(photo_id=photo_id)
        db.add(task)
        try:
            db.commit()
            return task, True
        except IntegrityError:  # outro pedido criou-a ao mesmo tempo: o índice único só deixa passar uma
            db.rollback()
    raise RuntimeError(f"não foi possível criar a análise de {photo_id}")


def run(task_id: uuid.UUID) -> None:
    """Executa a tarefa (depois da resposta HTTP). Só avança quem conseguir passar pending -> running."""
    with SessionLocal() as db:
        claimed = db.execute(
            update(AnalysisTask)
            .where(AnalysisTask.id == task_id, AnalysisTask.status == "pending")
            .values(status="running")
        ).rowcount
        db.commit()
        if not claimed:
            return
        try:
            _classify(db, task_id)
        except ml.MLUnavailable as e:
            _fail(db, task_id, str(e))
        except Exception:
            log.exception("análise %s falhou", task_id)
            _fail(db, task_id, "Erro interno na análise da fotografia.")


def _classify(db: Session, task_id: uuid.UUID) -> None:
    task = db.get(AnalysisTask, task_id)
    photo = db.get(Photo, task.photo_id) if task else None
    if photo is None:
        return  # fotografia apagada entretanto
    photo_id, file_name, mime_type = photo.id, photo.file_name, photo.mime_type
    db.rollback()  # não prender uma ligação à base de dados enquanto a rede neuronal trabalha

    model_version, suggestions = ml.classify(storage.path_of("originals", file_name).read_bytes(), mime_type)

    # Bloqueia a ficha: uma edição simultânea (PATCH) não se perde nem é lida a meio.
    photo = db.get(Photo, photo_id, with_for_update=True, populate_existing=True)
    if photo is None:
        return
    labels = [
        {"name": s["name"][:50], "score": s["score"], "source": "ai", "model_version": model_version, "confirmed": False}
        for s in suggestions
    ]
    finished = db.execute(
        update(AnalysisTask)
        .where(AnalysisTask.id == task_id, AnalysisTask.status == "running")
        .values(status="done", labels=labels, model_version=model_version)
        .execution_options(synchronize_session=False)
    ).rowcount
    if not finished:  # expirou entretanto: o resultado já não conta
        db.rollback()
        return
    # Substitui só as sugestões por confirmar; etiquetas humanas e confirmadas ficam.
    kept = [l for l in photo.labels if l.source == "human" or l.confirmed]
    names = {l.name.lower() for l in kept}
    photo.labels = kept + [Label(**l) for l in labels if l["name"].lower() not in names]
    photo.version += 1
    db.commit()


def _fail(db: Session, task_id: uuid.UUID, detail: str) -> None:
    db.rollback()
    db.execute(
        update(AnalysisTask)
        .where(AnalysisTask.id == task_id, AnalysisTask.status == "running")
        .values(status="failed", detail=detail)
        .execution_options(synchronize_session=False)
    )
    db.commit()
