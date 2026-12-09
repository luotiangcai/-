"""单用户 Bearer Token 鉴权（HTTP + WebSocket）。"""
from __future__ import annotations

import hmac

from fastapi import Header, HTTPException, Request, WebSocket

from .config import Settings


def _matches(provided: str | None, expected: str) -> bool:
    if not provided or not expected:
        return False
    return hmac.compare_digest(provided.strip(), expected)


async def require_auth(
    request: Request,
    authorization: str | None = Header(default=None),
) -> None:
    settings: Settings = request.app.state.settings
    token = ""
    if authorization:
        scheme, _, value = authorization.partition(" ")
        if scheme.lower() == "bearer":
            token = value
        else:
            token = authorization
    if not _matches(token, settings.server_token):
        raise HTTPException(status_code=401, detail="invalid token")


def check_ws_token(websocket: WebSocket, settings: Settings) -> bool:
    token = websocket.query_params.get("token")
    return _matches(token, settings.server_token)
