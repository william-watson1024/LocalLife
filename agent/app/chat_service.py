from __future__ import annotations

import asyncio
import contextlib
import logging
import uuid
from dataclasses import dataclass
from typing import Any, Coroutine

from fastapi import Request

from .config import Settings
from .conversations import ConversationService, StartedTurn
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

# 本轮 user 也计入上限：最多回放 19 条历史 + 1 条本轮 user = 20 条。
CONTEXT_MESSAGE_LIMIT = 20
HISTORY_MESSAGE_LIMIT = CONTEXT_MESSAGE_LIMIT - 1


@dataclass(frozen=True)
class PreparedChat:
    conversation_id: int
    user_message_id: int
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

        conversation: dict[str, Any] | None = None
        if conversation_id is not None:
            conversation = await asyncio.to_thread(
                self._conversations.require_owned, user_id, conversation_id
            )

        # 未启用 / 缺 key 不占用限流额度
        if not self._settings.enabled:
            raise AgentError.unavailable("Agent 未启用")
        if not self._settings.has_api_key:
            raise AgentError.unavailable("Agent 未配置模型密钥")

        # 数据库行锁：同一会话只允许一轮生成。
        # 新会话的 conversation + lock + user 在同一个事务里提交，提交前列表查不到，
        # 提交后锁已经在，所以不会出现「会话可见但第一轮没上锁」的窗口。
        token = uuid.uuid4().hex
        lock_ttl = max(60, int(self._settings.llm_timeout_seconds) + 30)
        existing_id = int(conversation["id"]) if conversation is not None else None

        if existing_id is not None:
            claimed = await asyncio.to_thread(
                self._conversations.claim_turn, existing_id, token, lock_ttl
            )
            if not claimed:
                raise AgentError.conflict("会话正在生成回复，请稍后再试")

        started: StartedTurn | None = None
        try:
            await self._limiter.acquire(user_id)

            history: list[LlmMessage] = []
            if existing_id is not None:
                history = await asyncio.to_thread(
                    self._conversations.history,
                    existing_id,
                    HISTORY_MESSAGE_LIMIT,
                )
                started = await asyncio.to_thread(
                    self._conversations.start_existing_turn,
                    user_id,
                    existing_id,
                    message,
                    token,
                )
            else:
                started = await asyncio.to_thread(
                    self._conversations.start_new_turn,
                    user_id,
                    self._title(message),
                    message,
                    token,
                    lock_ttl,
                )

            messages: list[LlmMessage] = [LlmMessage.system(SYSTEM_PROMPT)]
            messages.extend(history)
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

            assistant_id = await asyncio.to_thread(
                self._conversations.finish_turn,
                user_id,
                started.conversation_id,
                content,
                response.tool_calls,
                response.usage.prompt_tokens,
                response.usage.completion_tokens,
                token,
            )

            logger.info(
                "Chat completed user_id=%s conversation_id=%s user_message_id=%s "
                "assistant_message_id=%s prompt_tokens=%s completion_tokens=%s",
                user_id,
                started.conversation_id,
                started.user_message_id,
                assistant_id,
                response.usage.prompt_tokens,
                response.usage.completion_tokens,
            )
            return PreparedChat(
                conversation_id=started.conversation_id,
                user_message_id=started.user_message_id,
                content=content,
                usage=response.usage,
            )
        finally:
            # finish_turn 正常路径已删除锁；这里兜住模型失败、断线、落库失败。
            release_id = started.conversation_id if started is not None else existing_id
            if release_id is not None:
                await asyncio.to_thread(
                    self._conversations.release_turn, release_id, token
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
