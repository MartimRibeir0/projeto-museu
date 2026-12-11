import uuid

from fastapi import APIRouter, Depends, HTTPException, Query, UploadFile
from fastapi.responses import FileResponse
from sqlalchemy import func, select
from sqlalchemy.orm import Session

from .. import config, ml, storage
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


def get_owned(db: Session, photo_id: uuid.UUID, user: User) -> Photo:
    photo = db.get(Photo, photo_id)
    if photo is None or photo.owner_id != user.id:
        raise HTTPException(404, "Fotografia não encontrada")
    return photo


@router.post("", status_code=201, response_model=PhotoOut)
async def upload(file: UploadFile, db: Session = Depends(get_db), user: User = Depends(current_user)):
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
    if ml.enabled():  # sugestões automáticas; se a IA falhar o upload continua válido
        try:
            apply_ai_labels(photo)
            db.commit()
            db.refresh(photo)
        except ml.MLUnavailable:
            db.rollback()
    return to_out(photo)


def apply_ai_labels(photo: Photo) -> None:
    """Substitui as sugestões IA ainda não confirmadas; etiquetas humanas e confirmadas ficam."""
    data = storage.path_of("originals", photo.file_name).read_bytes()
    model_version, suggestions = ml.classify(data, photo.mime_type)
    kept = [l for l in photo.labels if l.source == "human" or l.confirmed]
    names = {l.name.lower() for l in kept}
    photo.labels = kept + [
        Label(name=s["name"][:50], score=s["score"], source="ai", model_version=model_version, confirmed=False)
        for s in suggestions
        if s["name"].lower() not in names
    ]


@router.post("/{photo_id}/analyze", response_model=PhotoOut)
def analyze(photo_id: uuid.UUID, db: Session = Depends(get_db), user: User = Depends(current_user)):
    """Pede sugestões à rede neuronal (síncrono) e devolve a ficha com as etiquetas `source: "ai"`."""
    photo = get_owned(db, photo_id, user)
    try:
        apply_ai_labels(photo)
    except ml.MLUnavailable as e:
        raise HTTPException(503, str(e))
    photo.version += 1
    db.commit()
    db.refresh(photo)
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
    photo = get_owned(db, photo_id, user)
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


@router.get("/{photo_id}/file")
def get_file(photo_id: uuid.UUID, db: Session = Depends(get_db), user: User = Depends(current_user)):
    photo = get_owned(db, photo_id, user)
    return FileResponse(storage.path_of("originals", photo.file_name), media_type=photo.mime_type)


@router.get("/{photo_id}/thumbnail")
def get_thumbnail(photo_id: uuid.UUID, db: Session = Depends(get_db), user: User = Depends(current_user)):
    photo = get_owned(db, photo_id, user)
    return FileResponse(storage.path_of("thumbs", photo.thumb_name), media_type="image/jpeg")
