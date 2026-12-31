import uuid

from fastapi import APIRouter, BackgroundTasks, Depends, HTTPException
from sqlalchemy.orm import Session

from .. import analysis, ml
from ..db import get_db
from ..deps import current_user
from ..models import AnalysisTask, User
from ..schemas import AnalysisOut
from .photos import get_owned as get_owned_photo

router = APIRouter(tags=["analysis"])


@router.post("/photos/{photo_id}/analyze", status_code=202, response_model=AnalysisOut)
def analyze(
    photo_id: uuid.UUID,
    background: BackgroundTasks,
    db: Session = Depends(get_db),
    user: User = Depends(current_user),
):
    """Pede sugestões à rede neuronal. Repetir com uma análise em curso devolve a mesma tarefa."""
    get_owned_photo(db, photo_id, user)
    if not ml.enabled():
        raise HTTPException(503, "Serviço de IA não configurado")
    task, created = analysis.request(db, photo_id)
    if created:
        background.add_task(analysis.run, task.id)
    return task


@router.get("/analysis/{task_id}", response_model=AnalysisOut)
def get_analysis(task_id: uuid.UUID, db: Session = Depends(get_db), user: User = Depends(current_user)):
    task = db.get(AnalysisTask, task_id)
    if task is None:
        raise HTTPException(404, "Análise não encontrada")
    get_owned_photo(db, task.photo_id, user)
    return analysis.expire_if_stale(db, task)
