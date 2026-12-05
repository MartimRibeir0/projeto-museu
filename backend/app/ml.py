"""Cliente do serviço de IA (neural_network/serve.py): envia a imagem e recebe etiquetas sugeridas."""

import json
import logging
import urllib.error
import urllib.request
import uuid

from . import config

log = logging.getLogger(__name__)


class MLUnavailable(Exception):
    pass


def enabled() -> bool:
    return bool(config.ML_URL)


def classify(data: bytes, mime_type: str) -> tuple[str, list[dict]]:
    """Devolve (modelVersion, [{"name", "score"}]) com score >= ML_MIN_SCORE."""
    if not enabled():
        raise MLUnavailable("Serviço de IA não configurado (ML_URL)")
    boundary = uuid.uuid4().hex
    body = (
        f'--{boundary}\r\nContent-Disposition: form-data; name="file"; filename="image"\r\n'
        f"Content-Type: {mime_type}\r\n\r\n"
    ).encode() + data + f"\r\n--{boundary}--\r\n".encode()
    req = urllib.request.Request(
        f"{config.ML_URL}/predict?top={config.ML_TOP_K}",
        data=body,
        headers={"Content-Type": f"multipart/form-data; boundary={boundary}"},
        method="POST",
    )
    try:
        with urllib.request.urlopen(req, timeout=config.ML_TIMEOUT) as resp:
            out = json.load(resp)
    except (urllib.error.URLError, TimeoutError, ValueError) as e:
        log.warning("Serviço de IA falhou: %s", e)
        raise MLUnavailable(f"Serviço de IA indisponível: {e}") from e
    labels = [l for l in out.get("labels", []) if l.get("score", 0) >= config.ML_MIN_SCORE]
    return out.get("modelVersion"), labels
