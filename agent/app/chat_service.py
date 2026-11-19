from __future__ import annotations

import asyncio
import contextlib
import logging
from dataclasses import dataclass
from typing import Any, Coroutine

from fastapi import Request

from .config import Settings
from .conversations import ConversationService, SavedTurn
from .errors import AgentError, ClientDisconnected
from .limiter import RateLimiter
from .llm.deepseek import DeepSeekClient
from .llm.models import LlmMessage, LlmResponse, Usage
from .tools.registry import ToolRegistry

logger = logging.getLogger(__name__)

SYSTEM_PROMPT = (
    "你是本地生活消费平台的智能助手。用简洁、准确的中文回答用户关于商家、套餐、优惠券和订单的问题；"
    "不确定的信息不要编造。"
)


@dataclass(frozen=True)
class PreparedChat:
    conversation_id: int
    message_id: int
    content: str
    usage: Usage


class ChatService:
    def __init__(
        self,
        settings: Settings,
        llm: DeepSeekClient,
        tools: ToolRegistry,
        conversations: ConversationService,
        limiter: RateLimiter,
    ) -> None:
        self._settings = settings
        self._llm = llm
        self._tools = tools
        self._conversations = conversations
        self._limiter = limiter

    async def prepare(
        self,
        request: Request,
        user_id: int,
        conversation_id: int | None,
        raw_message: object,
    ) -> PreparedChat:
        message = self._normalize(raw_message)

        conversation: dict | None = None
        if conversation_id is not None:
            conversation = await asyncio.to_thread(
                self._conversations.require_owned, user_id, conversation_id
            )

        # 限流在 enabled/key 之前，和任务单的校验顺序一致
        await self._limiter.acquire(user_id)

        if not self._settings.enabled:
            raise AgentError.unavailable("Agent 未启用")
        if not self._settings.has_api_key:
            raise AgentError.unavailable("Agent 未配置模型密钥")

        messages: list[LlmMessage] = [LlmMessage.system(SYSTEM_PROMPT)]
        if conversation is not None:
            messages.extend(
                await asyncio.to_thread(
                    self._conversations.history, int(conversation["id"])
                )
            )
        messages.append(LlmMessage.user(message))

        response = await self._await_with_disconnect(
            request, self._llm.chat(messages, self._tools.all())
        )
        content = response.content
        if content is None or not content.strip():
            if response.has_tool_calls:
                raise AgentError.upstream("模型请求了暂不支持的工具")
            raise AgentError.upstream("模型没有返回内容")

        if await request.is_disconnected():
            raise ClientDisconnected()

        saved: SavedTurn = await asyncio.to_thread(
            self._conversations.save_turn,
            user_id,
            conversation,
            self._title(message),
            message,
            content,
            response.tool_calls,
            response.usage.prompt_tokens,
            response.usage.completion_tokens,
        )

        logger.info(
            "Chat completed user_id=%s conversation_id=%s message_id=%s prompt_tokens=%s completion_tokens=%s",
            user_id,
            saved.conversation_id,
            saved.message_id,
            response.usage.prompt_tokens,
            response.usage.completion_tokens,
        )
        return PreparedChat(
            conversation_id=saved.conversation_id,
            message_id=saved.message_id,
            content=content,
            usage=response.usage,
        )

    def _normalize(self, raw: object) -> str:
        if not isinstance(raw, str) or not raw.strip():
            raise AgentError.bad_request("消息不能为空")
        text = raw.strip()
        if len(text) > self._settings.max_input_chars:
            raise AgentError.bad_request(
                f"消息最多 {self._settings.max_input_chars} 字"
            )
        return text

    @staticmethod
    def _title(message: str) -> str:
        return message if len(message) <= 30 else message[:30] + "…"

    async def _await_with_disconnect(
        self, request: Request, coroutine: Coroutine[Any, Any, LlmResponse]
    ) -> LlmResponse:
        """Wait for the model, but cancel it as soon as the client goes away."""
        task = asyncio.create_task(coroutine)
        try:
            while True:
                if task.done():
                    return task.result()
                done, _ = await asyncio.wait({task}, timeout=0.2)
                if task in done:
                    return task.result()
                if await request.is_disconnected():
                    task.cancel()
                    with contextlib.suppress(asyncio.CancelledError):
                        await task
                    raise ClientDisconnected()
        except asyncio.CancelledError:
            task.cancel()
            with contextlib.suppress(asyncio.CancelledError):
                await task
            raise
