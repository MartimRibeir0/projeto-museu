from fastapi import Depends, HTTPException
from fastapi.security import HTTPAuthorizationCredentials, HTTPBearer
from sqlalchemy.orm import Session

from . import auth
from .db import get_db
from .models import User

_bearer = HTTPBearer(auto_error=False, description="Token devolvido por /auth/login ou /auth/register")


def bearer_token(credentials: HTTPAuthorizationCredentials | None = Depends(_bearer)) -> str:
    if credentials is None:
        raise HTTPException(401, "Autenticação necessária", headers={"WWW-Authenticate": "Bearer"})
    return credentials.credentials


def current_user(token: str = Depends(bearer_token), db: Session = Depends(get_db)) -> User:
    user = auth.user_for_token(db, token)
    if user is None:
        raise HTTPException(401, "Sessão inválida ou expirada", headers={"WWW-Authenticate": "Bearer"})
    return user


def device_operator(user: User = Depends(current_user)) -> User:
    """Ler dispositivos basta ter sessão; atuar sobre eles exige esta permissão (T076)."""
    if not user.can_control_devices:
        raise HTTPException(403, "Sem permissão para controlar dispositivos")
    return user
