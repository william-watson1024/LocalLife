from __future__ import annotations

import json
import logging
import math
from abc import ABC, abstractmethod
from dataclasses import dataclass, field
from typing import Any

from ..backend import BackendError

logger = logging.getLogger(__name__)


@dataclass(frozen=True)
class ToolContext:
    user_id: int
    conversation_id: int
    trace_id: str
    token: str = field(repr=False)
    deadline: float | None = None


@dataclass(frozen=True)
class ToolResult:
    model_text: str
    summary: str
    ui: dict[str, Any] | None = None
    ok: bool = True
    # 需要用户点击确认的动作；ChatService 只根据它生成 action_required SSE，
    # 模型无法自由编造确认事件。
    action: dict[str, Any] | None = None


class ToolArgumentError(Exception):
    """工具入参不合法；由 execute 统一转成结构化错误。"""


class AgentTool(ABC):
    """工具契约。

    execute 不抛业务异常：参数错误、后端失败都返回 ``{"error": ...}`` 的 ToolResult，
    工具循环据此继续让模型纠正，而不是把整轮 SSE 打断。
    """

    name: str
    description: str

    @abstractmethod
    def parameters(self) -> dict[str, Any]:
        """JSON Schema for function.parameters."""

    @abstractmethod
    async def _execute(
        self, arguments: dict[str, Any], context: ToolContext
    ) -> ToolResult:
        """Subclass implementation; arguments already checked as a dict."""

    async def execute(
        self, arguments: dict[str, Any], context: ToolContext
    ) -> ToolResult:
        try:
            if not isinstance(arguments, dict):
                raise ToolArgumentError("参数必须是对象")
            if "userId" in arguments or "user_id" in arguments:
                raise ToolArgumentError("不允许传入 userId")
            return await self._execute(arguments, context)
        except ToolArgumentError as exc:
            return failure("invalid_argument", str(exc), "参数错误")
        except BackendError as exc:
            return failure("backend_error", exc.message, "查询失败")
        except Exception as exc:  # noqa: BLE001 - 工具不能把异常抛给 SSE 循环
            # 只记类型，不记入参/响应体，避免订单号、券信息等进入日志
            logger.warning("Tool failed name=%s type=%s", self.name, type(exc).__name__)
            return failure("tool_failed", "查询失败，请稍后再试", "查询失败")


def json_text(value: Any) -> str:
    return json.dumps(value, ensure_ascii=False, separators=(",", ":"))


def failure(code: str, message: str, summary: str = "查询失败") -> ToolResult:
    return ToolResult(
        model_text=json_text({"error": code, "message": message}),
        summary=summary,
        ui=None,
        ok=False,
    )


def success(
    payload: dict[str, Any],
    summary: str,
    ui: dict[str, Any] | None = None,
    *,
    action: dict[str, Any] | None = None,
) -> ToolResult:
    return ToolResult(
        model_text=json_text(payload),
        summary=summary,
        ui=ui,
        action=action,
    )


def optional_str(
    arguments: dict[str, Any], name: str, *, max_length: int = 100
) -> str | None:
    value = arguments.get(name)
    if value is None:
        return None
    if not isinstance(value, str):
        raise ToolArgumentError(f"{name} 必须是字符串")
    text = value.strip()
    if not text:
        return None
    if len(text) > max_length:
        raise ToolArgumentError(f"{name} 最多 {max_length} 个字符")
    return text


def required_str(
    arguments: dict[str, Any], name: str, *, max_length: int = 100
) -> str:
    value = optional_str(arguments, name, max_length=max_length)
    if value is None:
        raise ToolArgumentError(f"缺少 {name}")
    return value


def optional_int(
    arguments: dict[str, Any],
    name: str,
    *,
    minimum: int | None = None,
    maximum: int | None = None,
) -> int | None:
    value = arguments.get(name)
    if value is None:
        return None
    if isinstance(value, bool):
        raise ToolArgumentError(f"{name} 必须是整数")
    if isinstance(value, float) and value.is_integer():
        value = int(value)
    if not isinstance(value, int):
        raise ToolArgumentError(f"{name} 必须是整数")
    if minimum is not None and value < minimum:
        raise ToolArgumentError(f"{name} 不能小于 {minimum}")
    if maximum is not None and value > maximum:
        raise ToolArgumentError(f"{name} 不能大于 {maximum}")
    return value


def required_int(
    arguments: dict[str, Any],
    name: str,
    *,
    minimum: int | None = None,
    maximum: int | None = None,
) -> int:
    value = optional_int(arguments, name, minimum=minimum, maximum=maximum)
    if value is None:
        raise ToolArgumentError(f"缺少 {name}")
    return value


def optional_number(
    arguments: dict[str, Any],
    name: str,
    *,
    minimum: float | None = None,
) -> float | None:
    value = arguments.get(name)
    if value is None:
        return None
    if isinstance(value, bool):
        raise ToolArgumentError(f"{name} 必须是数字")
    if not isinstance(value, (int, float)):
        raise ToolArgumentError(f"{name} 必须是数字")
    number = float(value)
    if not math.isfinite(number):
        raise ToolArgumentError(f"{name} 必须是有效数字")
    if minimum is not None and number < minimum:
        raise ToolArgumentError(f"{name} 不能小于 {minimum}")
    return number


def optional_bool(arguments: dict[str, Any], name: str) -> bool | None:
    value = arguments.get(name)
    if value is None:
        return None
    if not isinstance(value, bool):
        raise ToolArgumentError(f"{name} 必须是布尔值")
    return value
