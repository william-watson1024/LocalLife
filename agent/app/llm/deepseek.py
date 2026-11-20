from __future__ import annotations

import asyncio
import logging
from typing import Any

import httpx

from ..config import Settings
from ..errors import AgentError
from ..tools.base import AgentTool
from .models import LlmMessage, LlmResponse, ToolCall, Usage

logger = logging.getLogger(__name__)


class DeepSeekClient:
    """DeepSeek Chat Completions client.

    The contract is intentionally the same as the Java skeleton:
    stream=false, thinking disabled, and no "tools" key when the registry is empty.
    """

    def __init__(self, settings: Settings) -> None:
        self._settings = settings
        self._total_timeout = settings.llm_timeout_seconds
        self._client = httpx.AsyncClient(
            base_url=settings.llm_base_url,
            # Per-phase timeouts; the hard total deadline is applied with wait_for below.
            timeout=httpx.Timeout(
                self._total_timeout,
                connect=min(5.0, self._total_timeout),
                read=self._total_timeout,
                write=min(10.0, self._total_timeout),
                pool=min(5.0, self._total_timeout),
            ),
        )

    async def chat(
        self,
        messages: list[LlmMessage],
        tools: list[AgentTool],
        timeout: float | None = None,
    ) -> LlmResponse:
        if not self._settings.has_api_key:
            raise AgentError.unavailable("Agent 未配置模型密钥")

        # 整轮截止可能比单次模型上限更早到：谁小用谁
        effective_timeout = (
            self._total_timeout
            if timeout is None
            else max(0.1, min(self._total_timeout, timeout))
        )
        body = self._build_body(messages, tools)
        logger.debug(
            "DeepSeek request model=%s stream=false thinking=disabled tools=%s messages=%d",
            self._settings.llm_model,
            "none" if not tools else len(tools),
            len(messages),
        )

        try:
            # httpx read timeout only measures gaps between bytes; DeepSeek can
            # keep the connection alive while queued, so enforce a wall-clock deadline.
            response = await asyncio.wait_for(
                self._client.post(
                    "/chat/completions",
                    headers={"Authorization": f"Bearer {self._settings.llm_api_key}"},
                    json=body,
                ),
                timeout=effective_timeout,
            )
            response.raise_for_status()
        except asyncio.TimeoutError:
            logger.warning("DeepSeek total timeout seconds=%s", effective_timeout)
            raise AgentError.upstream("模型服务暂时不可用，请稍后再试") from None
        except httpx.HTTPStatusError as exc:
            # Do not print the upstream body: it can echo request fragments.
            logger.warning("DeepSeek non-2xx status=%s", exc.response.status_code)
            raise AgentError.upstream("模型服务暂时不可用，请稍后再试") from None
        except httpx.HTTPError as exc:
            # Timeout / connect errors: type only, no URL or request payload.
            logger.warning("DeepSeek request failed type=%s", type(exc).__name__)
            raise AgentError.upstream("模型服务暂时不可用，请稍后再试") from None

        try:
            data = response.json()
        except ValueError:
            logger.warning("DeepSeek response is not valid JSON")
            raise AgentError.upstream("模型服务暂时不可用，请稍后再试") from None

        return self._parse_response(data)

    def _build_body(
        self, messages: list[LlmMessage], tools: list[AgentTool]
    ) -> dict[str, Any]:
        body: dict[str, Any] = {
            "model": self._settings.llm_model,
            "stream": False,
            "max_tokens": self._settings.llm_max_tokens,
            # Current DeepSeek docs use this shape to turn thinking off.
            "thinking": {"type": "disabled"},
            "messages": [message.to_payload() for message in messages],
        }
        if tools:
            body["tools"] = [
                {
                    "type": "function",
                    "function": {
                        "name": tool.name,
                        "description": tool.description,
                        "parameters": tool.parameters(),
                    },
                }
                for tool in tools
            ]
        return body

    def _parse_response(self, data: Any) -> LlmResponse:
        if not isinstance(data, dict):
            logger.warning("DeepSeek response root is not an object")
            raise AgentError.upstream("模型服务返回异常，请稍后再试")

        choices = data.get("choices")
        if not isinstance(choices, list) or not choices:
            logger.warning("DeepSeek response has no choices")
            raise AgentError.upstream("模型服务返回异常，请稍后再试")

        choice = choices[0] if isinstance(choices[0], dict) else {}
        message = choice.get("message")
        if not isinstance(message, dict):
            logger.warning("DeepSeek response has no message")
            raise AgentError.upstream("模型服务返回异常，请稍后再试")

        content = message.get("content")
        if content is not None and not isinstance(content, str):
            content = str(content)

        raw_calls = message.get("tool_calls")
        tool_calls = (
            [ToolCall.from_payload(item) for item in raw_calls if isinstance(item, dict)]
            if isinstance(raw_calls, list)
            else []
        )
        usage = self._parse_usage(data.get("usage"))

        logger.debug(
            "DeepSeek response finishReason=%s contentLength=%d toolCalls=%d usage=%d/%d/%d",
            choice.get("finish_reason") or "",
            len(content or ""),
            len(tool_calls),
            usage.prompt_tokens,
            usage.completion_tokens,
            usage.total_tokens,
        )
        return LlmResponse(content=content, tool_calls=tool_calls, usage=usage)

    @staticmethod
    def _parse_usage(node: Any) -> Usage:
        if not isinstance(node, dict):
            return Usage.empty()
        prompt = _as_int(node.get("prompt_tokens"))
        completion = _as_int(node.get("completion_tokens"))
        total = _as_int(node.get("total_tokens"))
        return Usage(prompt, completion, total or prompt + completion)

    async def close(self) -> None:
        await self._client.aclose()


def _as_int(value: Any) -> int:
    try:
        return int(value)
    except (TypeError, ValueError):
        return 0
