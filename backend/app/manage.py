"""Administração: dar ou retirar a uma conta a permissão de controlar os dispositivos IoT.

Uso: python -m app.manage iot-grant EMAIL
     python -m app.manage iot-revoke EMAIL
"""

import sys

from sqlalchemy import select

from .db import SessionLocal
from .models import User


def main(argv: list[str]) -> int:
    if len(argv) != 2 or argv[0] not in ("iot-grant", "iot-revoke"):
        print(__doc__)
        return 2
    with SessionLocal() as db:
        user = db.scalar(select(User).where(User.email == argv[1].strip().lower()))
        if user is None:
            print("Conta não encontrada")
            return 1
        user.can_control_devices = argv[0] == "iot-grant"
        db.commit()
        print(f"Controlo IoT: {'sim' if user.can_control_devices else 'não'}")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
