from __future__ import annotations

import asyncio
from dataclasses import dataclass, field

import jwt
from fastapi import Request

from .config import Settings
from .db import Database
from .errors import AgentError


@dataclass(frozen=True)
class AuthContext:
    """已认证的用户身份。

    token 只交给 BackendClient 透传给 Java，不落库、不进日志、不返回给前端。
    """

    user_id: int
    token: str = field(repr=False)


class Authenticator:
    def __init__(self, settings: Settings, database: Database) -> None:
        self._settings = settings
        self._database = database

    async def authenticate(self, request: Request) -> AuthContext:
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
        return AuthContext(user_id=user_id, token=token)
