from __future__ import annotations

import logging
from typing import Any

import httpx

from .config import Settings

logger = logging.getLogger(__name__)


class BackendError(Exception):
    """Java 后端不可用或返回业务错误。

    message 只允许放对用户可见、且不含凭据的短文案；原始响应体不记录、不向上抛。
    """

    def __init__(
        self,
        message: str = "后端服务暂时不可用",
        *,
        code: int | None = None,
        status: int | None = None,
    ) -> None:
        super().__init__(message)
        self.message = message
        # Java 业务 code / HTTP 状态；调用方需要区分 404（确实没有）时使用
        self.code = code
        self.status = status


class BackendClient:
    """带用户 Bearer token 的 Java 后端读客户端。"""

    def __init__(self, settings: Settings) -> None:
        self._settings = settings
        timeout = settings.backend_timeout_seconds
        self._client = httpx.AsyncClient(
            base_url=settings.backend_base_url,
            timeout=httpx.Timeout(
                timeout,
                connect=min(2.0, timeout),
                read=timeout,
                write=min(2.0, timeout),
                pool=min(2.0, timeout),
            ),
        )

    async def get(
        self,
        path: str,
        token: str,
        params: dict[str, Any] | None = None,
        *,
        quiet: bool = False,
    ) -> Any:
        return await self._request(
            "GET", path, token, params=params, quiet=quiet
        )

    async def post(
        self,
        path: str,
        token: str,
        body: dict[str, Any] | None = None,
    ) -> Any:
        return await self._request("POST", path, token, json=body)

    async def _request(
        self,
        method: str,
        path: str,
        token: str,
        params: dict[str, Any] | None = None,
        json: dict[str, Any] | None = None,
        *,
        quiet: bool = False,
    ) -> Any:
        headers = {"Authorization": f"Bearer {token}", "Accept": "application/json"}
        try:
            response = await self._client.request(
                method,
                path,
                params=_clean_params(params),
                json=json,
                headers=headers,
            )
        except httpx.TimeoutException:
            logger.warning("Backend timeout method=%s", method)
            raise BackendError("后端服务响应超时") from None
        except httpx.HTTPError as exc:
            # 只记类型：httpx 的异常文本可能带 URL，不需要进日志
            logger.warning("Backend request failed type=%s", type(exc).__name__)
            raise BackendError("后端服务暂时不可用") from None

        if response.status_code != 200:
            logger.warning(
                "Backend non-200 method=%s status=%s", method, response.status_code
            )
            raise BackendError(
                "后端服务暂时不可用", status=response.status_code
            )

        try:
            payload = response.json()
        except ValueError:
            logger.warning("Backend response is not valid JSON method=%s", method)
            raise BackendError("后端服务返回异常") from None
        if not isinstance(payload, dict):
            logger.warning("Backend response root is not an object method=%s", method)
            raise BackendError("后端服务返回异常")

        code = payload.get("code")
        if code != 0:
            message = payload.get("message")
            # 业务文案是 Java 明确给用户看的；长度兜底，不把整个响应体带出去
            safe = message.strip()[:120] if isinstance(message, str) and message.strip() else "请求失败"
            if not quiet:
                logger.warning("Backend business error method=%s code=%s", method, code)
            raise BackendError(
                safe,
                code=code if isinstance(code, int) else None,
                status=response.status_code,
            )
        return payload.get("data")

    async def close(self) -> None:
        await self._client.aclose()


def _clean_params(params: dict[str, Any] | None) -> dict[str, Any] | None:
    if not params:
        return None
    return {key: value for key, value in params.items() if value is not None}
