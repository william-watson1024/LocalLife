from __future__ import annotations

from typing import Any

from fastapi import Request


class AgentError(Exception):
    """Agent 路由专用异常：自带 HTTP 状态和业务 code。"""

    def __init__(self, status: int, code: int, message: str) -> None:
        super().__init__(message)
        self.status = status
        self.code = code
        self.message = message

    @classmethod
    def bad_request(cls, message: str) -> "AgentError":
        return cls(400, 400, message)

    @classmethod
    def unauthorized(cls, message: str) -> "AgentError":
        return cls(401, 401, message)

    @classmethod
    def not_found(cls, message: str) -> "AgentError":
        return cls(404, 404, message)

    @classmethod
    def too_many_requests(cls, message: str) -> "AgentError":
        return cls(429, 429, message)

    @classmethod
    def conflict(cls, message: str) -> "AgentError":
        # 同一会话已有一轮在生成中；在开 SSE 之前返回冲突
        return cls(409, 409, message)

    @classmethod
    def gone(cls, message: str) -> "AgentError":
        # 待确认动作已过期：资源曾经存在，但不能再执行
        return cls(410, 410, message)

    @classmethod
    def unavailable(cls, message: str) -> "AgentError":
        # 未启用 / 缺 key：HTTP 200，body code=1000
        return cls(200, 1000, message)

    @classmethod
    def upstream(cls, message: str) -> "AgentError":
        # 模型上游超时 / 5xx：HTTP 502，body code=1000
        return cls(502, 1000, message)

    @classmethod
    def system(cls, message: str) -> "AgentError":
        return cls(500, 500, message)


class ClientDisconnected(Exception):
    """客户端在模型调用期间断开；用于取消上游请求。"""


def error_body(request: Request, code: int, message: str) -> dict[str, Any]:
    trace_id = getattr(request.state, "trace_id", None)
    return {
        "code": code,
        "message": message,
        "data": None,
        "traceId": trace_id,
    }
