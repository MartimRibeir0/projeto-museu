from fastapi import APIRouter, Depends, HTTPException
from sqlalchemy.exc import IntegrityError
from sqlalchemy.orm import Session

from .. import auth
from ..db import get_db
from ..deps import bearer_token, current_user
from ..models import User
from ..schemas import LoginIn, RegisterIn, SessionOut, UserOut

router = APIRouter(prefix="/auth", tags=["auth"])


def _session_out(db: Session, user: User) -> SessionOut:
    token, session = auth.create_session(db, user)
    return SessionOut(token=token, expires_at=session.expires_at, user=UserOut.model_validate(user))


@router.post("/register", status_code=201, response_model=SessionOut)
def register(body: RegisterIn, db: Session = Depends(get_db)):
    """Cria a conta e devolve logo uma sessão."""
    user = User(name=body.name, email=body.email, password_hash=auth.hash_password(body.password))
    db.add(user)
    try:
        db.commit()
    except IntegrityError:
        db.rollback()
        raise HTTPException(409, "Já existe uma conta com este email")
    return _session_out(db, user)


@router.post("/login", response_model=SessionOut)
def login(body: LoginIn, db: Session = Depends(get_db)):
    user = auth.authenticate(db, body.email, body.password)
    if user is None:
        raise HTTPException(401, "Email ou palavra-passe incorretos", headers={"WWW-Authenticate": "Bearer"})
    return _session_out(db, user)


@router.post("/logout", status_code=204, dependencies=[Depends(current_user)])
def logout(token: str = Depends(bearer_token), db: Session = Depends(get_db)):
    auth.revoke(db, token)


@router.get("/me", response_model=UserOut)
def me(user: User = Depends(current_user)):
    return user
