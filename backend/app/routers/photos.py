import uuid

from fastapi import BackgroundTasks, APIRouter, Depends, HTTPException, Query, UploadFile
from fastapi.responses import FileResponse
from sqlalchemy import func, select
from sqlalchemy.orm import Session

from .. import analysis, config, ml, storage
from ..db import get_db
from ..deps import current_user
from ..models import ExhibitionPhoto, Label, Photo, User
from ..schemas import PhotoOrderIn, PhotoOut, PhotoUpdate

router = APIRouter(prefix="/photos", tags=["photos"])


def to_out(p: Photo) -> PhotoOut:
    base = f"{config.API_PREFIX}/photos/{p.id}"
    return PhotoOut.model_validate(
        {
            **{c: getattr(p, c) for c in (
                "id", "title", "description", "memory", "taken_at", "location", "width", "height",
                "mime_type", "position", "version", "created_at", "updated_at",
            )},
            "labels": p.labels,
            "exhibition_ids": [link.exhibition_id for link in p.exhibition_links],
            "file_url": f"{base}/file",
            "thumbnail_url": f"{base}/thumbnail",
        }
    )


def get_owned(db: Session, photo_id: uuid.UUID, user: User, lock: bool = False) -> Photo:
    photo = db.get(Photo, photo_id, with_for_update=lock or None)
    if photo is None:
        raise HTTPException(404, "Fotografia não encontrada")
    if photo.owner_id != user.id:
        raise HTTPException(403, "Sem permissão para aceder a esta fotografia")
    return photo


@router.post("", status_code=201, response_model=PhotoOut)
async def upload(
    file: UploadFile,
    background: BackgroundTasks,
    db: Session = Depends(get_db),
    user: User = Depends(current_user),
):
    data = await file.read(config.MAX_UPLOAD_BYTES + 1)
    saved = storage.save_image(data)
    min_pos = db.scalar(select(func.min(Photo.position)).where(Photo.owner_id == user.id))
    next_pos = 0 if min_pos is None else (min_pos - 1 if min_pos > 0 else 0)
    if min_pos == 0:
        for existing in db.scalars(select(Photo).where(Photo.owner_id == user.id)):
            existing.position += 1
    photo = Photo(owner_id=user.id, position=next_pos, **saved)
    db.add(photo)
    db.commit()
    if ml.enabled():  # sugestões automáticas em segundo plano; se a IA falhar o upload continua válido
        task, _ = analysis.request(db, photo.id)
        background.add_task(analysis.run, task.id)
    return to_out(photo)


@router.get("", response_model=list[PhotoOut])
def list_photos(
    exhibition_id: uuid.UUID | None = Query(default=None, alias="exhibitionId"),  # nome do contrato v1
    label: str | None = None,
    q: str | None = None,
    db: Session = Depends(get_db),
    user: User = Depends(current_user),
):
    stmt = select(Photo).where(Photo.owner_id == user.id)
    if exhibition_id:
        stmt = stmt.join(ExhibitionPhoto).where(ExhibitionPhoto.exhibition_id == exhibition_id).order_by(ExhibitionPhoto.position.asc(), Photo.created_at.desc())
    else:
        stmt = stmt.order_by(Photo.position.asc(), Photo.created_at.desc())
    if label:
        stmt = stmt.where(Photo.labels.any((Label.name == label) & Label.confirmed))
    if q and q.strip():
        stmt = stmt.where(Photo.title.ilike(f"%{q.strip()}%"))
    return [to_out(p) for p in db.scalars(stmt)]


@router.put("/order", response_model=list[PhotoOut])
def reorder_photos(body: PhotoOrderIn, db: Session = Depends(get_db), user: User = Depends(current_user)):
    owned = list(db.scalars(select(Photo).where(Photo.owner_id == user.id).order_by(Photo.position.asc(), Photo.created_at.desc())))
    by_id = {p.id: p for p in owned}
    ordered: list[Photo] = []
    seen: set[uuid.UUID] = set()
    for pid in body.photo_ids:
        if pid not in by_id:
            raise HTTPException(404, f"Fotografia não encontrada: {pid}")
        if pid not in seen:
            seen.add(pid)
            ordered.append(by_id[pid])
    for remaining in owned:
        if remaining.id not in seen:
            ordered.append(remaining)
    for idx, p in enumerate(ordered):
        p.position = idx
    db.commit()
    return [to_out(p) for p in ordered]


@router.get("/{photo_id}", response_model=PhotoOut)
def get_photo(photo_id: uuid.UUID, db: Session = Depends(get_db), user: User = Depends(current_user)):
    return to_out(get_owned(db, photo_id, user))


@router.patch("/{photo_id}", response_model=PhotoOut)
def update_photo(
    photo_id: uuid.UUID, body: PhotoUpdate, db: Session = Depends(get_db), user: User = Depends(current_user)
):
    photo = get_owned(db, photo_id, user, lock=True)  # não se cruza com o fim de uma análise
    fields = body.model_dump(exclude_unset=True)
    labels = fields.pop("labels", None)
    for k, v in fields.items():
        setattr(photo, k, v)
    if labels is not None:
        photo.labels = [Label(**lbl) for lbl in labels]
    photo.version += 1
    db.commit()
    db.refresh(photo)
    return to_out(photo)


@router.delete("/{photo_id}", status_code=204)
def delete_photo(photo_id: uuid.UUID, db: Session = Depends(get_db), user: User = Depends(current_user)):
    photo = get_owned(db, photo_id, user)
    files = (photo.file_name, photo.thumb_name)
    db.delete(photo)
    db.commit()
    storage.delete_files(*files)  # depois do commit: se a BD falhar, os ficheiros ficam


def _image(kind: str, name: str, media_type: str) -> FileResponse:
    path = storage.path_of(kind, name)
    if not path.is_file():
        raise HTTPException(404, "Imagem não encontrada")
    # Conteúdo pessoal: nenhuma cache partilhada o guarda e a do cliente volta a pedir autorização.
    return FileResponse(path, media_type=media_type, headers={"Cache-Control": "private, no-cache"})


@router.get("/{photo_id}/file")
def get_file(photo_id: uuid.UUID, db: Session = Depends(get_db), user: User = Depends(current_user)):
    photo = get_owned(db, photo_id, user)
    return _image("originals", photo.file_name, photo.mime_type)


@router.get("/{photo_id}/thumbnail")
def get_thumbnail(photo_id: uuid.UUID, db: Session = Depends(get_db), user: User = Depends(current_user)):
    photo = get_owned(db, photo_id, user)
    return _image("thumbs", photo.thumb_name, "image/jpeg")
