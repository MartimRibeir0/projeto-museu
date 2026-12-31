"""Contas e sessões (T076): palavras-passe com scrypt e tokens opacos, guardados só em hash e revogáveis."""

import base64
import hashlib
import hmac
import logging
import secrets
import uuid
from datetime import timedelta

from sqlalchemy import delete, select
from sqlalchemy.exc import IntegrityError
from sqlalchemy.orm import Session

from . import config
from .models import AuthSession, User, as_utc, utcnow

log = logging.getLogger("museu.auth")

DEMO_USER_ID = uuid.UUID("00000000-0000-4000-8000-000000000001")
_N, _R, _P = 2**14, 8, 5  # parâmetros scrypt recomendados pela OWASP (~16 MB por hash)


def hash_password(password: str) -> str:
    salt = secrets.token_bytes(16)
    digest = hashlib.scrypt(password.encode(), salt=salt, n=_N, r=_R, p=_P)
    return "$".join(["scrypt", str(_N), str(_R), str(_P), base64.b64encode(salt).decode(), base64.b64encode(digest).decode()])


def verify_password(password: str, stored: str) -> bool:
    _, n, r, p, salt, digest = stored.split("$")
    got = hashlib.scrypt(password.encode(), salt=base64.b64decode(salt), n=int(n), r=int(r), p=int(p))
    return hmac.compare_digest(got, base64.b64decode(digest))


# Comparado quando o email não existe: a resposta demora o mesmo e não revela que contas existem.
_DUMMY_HASH = hash_password(secrets.token_urlsafe(16))


def authenticate(db: Session, email: str, password: str) -> User | None:
    user = db.scalar(select(User).where(User.email == email))
    stored = user.password_hash if user and user.password_hash else None
    ok = verify_password(password, stored or _DUMMY_HASH)
    return user if ok and stored else None


def _token_hash(token: str) -> str:
    return hashlib.sha256(token.encode()).hexdigest()


def create_session(db: Session, user: User) -> tuple[str, AuthSession]:
    """Devolve o token em claro (só existe nesta resposta) e a sessão guardada."""
    db.execute(delete(AuthSession).where(AuthSession.user_id == user.id, AuthSession.expires_at < utcnow()))
    token = secrets.token_urlsafe(32)
    session = AuthSession(
        token_hash=_token_hash(token), user_id=user.id, expires_at=utcnow() + timedelta(days=config.SESSION_TTL_DAYS)
    )
    db.add(session)
    db.commit()
    return token, session


def user_for_token(db: Session, token: str) -> User | None:
    session = db.get(AuthSession, _token_hash(token))
    if session is None or as_utc(session.expires_at) <= utcnow():
        return None
    return db.get(User, session.user_id)


def revoke(db: Session, token: str) -> None:
    db.execute(delete(AuthSession).where(AuthSession.token_hash == _token_hash(token)))
    db.commit()


def seed_demo_user(db: Session) -> None:
    """Conta de demonstração (dona dos dados anteriores a T076), com permissão para controlar os dispositivos."""
    user = db.get(User, DEMO_USER_ID)
    if user is None:
        user = User(id=DEMO_USER_ID, name="Demo")
        db.add(user)
    user.email = config.DEMO_EMAIL
    user.can_control_devices = True
    try:
        db.flush()
        if not config.DEMO_PASSWORD:
            user.password_hash = None
        elif not user.password_hash or not verify_password(config.DEMO_PASSWORD, user.password_hash):
            user.password_hash = hash_password(config.DEMO_PASSWORD)
            db.execute(delete(AuthSession).where(AuthSession.user_id == DEMO_USER_ID))  # mudou a palavra-passe
        db.commit()
    except IntegrityError:
        db.rollback()
        log.error("DEMO_EMAIL já pertence a outra conta; conta de demonstração não atualizada")
