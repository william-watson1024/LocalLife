from __future__ import annotations

import asyncio
import logging

import jwt
from fastapi import Request

from .config import Settings
from .db import Database
from .errors import AgentError

logger = logging.getLogger(__name__)


class Authenticator:
    def __init__(self, settings: Settings, database: Database) -> None:
        self._settings = settings
        self._database = database

    async def user_id(self, request: Request) -> int:
        header = request.headers.get("Authorization")
        if not header or not header.startswith("Bearer "):
            raise AgentError.unauthorized("missing token")

        token = header[7:].strip()
        try:
            payload = jwt.decode(
                token,
                self._settings.jwt_secret,
                algorithms=list(self._settings.jwt_algorithms),
            )
        except jwt.PyJWTError:
            raise AgentError.unauthorized("invalid token") from None

        # 商户 token 和用户 token 共用签名密钥，靠 type 区分
        if payload.get("type") == "merchant":
            raise AgentError.unauthorized("invalid token")

        subject = payload.get("sub")
        try:
            user_id = int(subject)
        except (TypeError, ValueError):
            raise AgentError.unauthorized("invalid token") from None

        status = await asyncio.to_thread(self._database.user_status, user_id)
        if status != 0:
            raise AgentError.unauthorized("账号不可用，请重新登录")
        return user_id
