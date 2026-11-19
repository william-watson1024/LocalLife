from __future__ import annotations

import json
import logging
from dataclasses import dataclass
from typing import Any

from .config import Settings
from .db import Database
from .errors import AgentError
from .llm.models import LlmMessage, ToolCall

logger = logging.getLogger(__name__)


@dataclass(frozen=True)
class SavedTurn:
    conversation_id: int
    message_id: int


class ConversationService:
    """会话与消息的读写；所有权只在服务层判断。"""

    def __init__(self, settings: Settings, database: Database) -> None:
        self._settings = settings
        self._database = database

    def require_owned(self, user_id: int, conversation_id: int) -> dict[str, Any]:
        with self._database.connection() as conn:
            with conn.cursor() as cursor:
                cursor.execute(
                    "SELECT id, user_id, title, created_at, updated_at "
                    "FROM agent_conversation WHERE id = %s",
                    (conversation_id,),
                )
                row = cursor.fetchone()
        if row is None or int(row["user_id"]) != user_id:
            raise AgentError.not_found("会话不存在")
        return row

    def recent(self, user_id: int, limit: int = 20) -> list[dict[str, Any]]:
        safe_limit = max(1, min(int(limit), 50))
        with self._database.connection() as conn:
            with conn.cursor() as cursor:
                cursor.execute(
                    "SELECT id, user_id, title, created_at, updated_at "
                    "FROM agent_conversation WHERE user_id = %s "
                    f"ORDER BY updated_at DESC, id DESC LIMIT {safe_limit}",
                    (user_id,),
                )
                return list(cursor.fetchall())

    def messages(self, conversation_id: int) -> list[dict[str, Any]]:
        with self._database.connection() as conn:
            with conn.cursor() as cursor:
                cursor.execute(
                    "SELECT id, conversation_id, role, content, tool_calls, tool_call_id, "
                    "prompt_tokens, completion_tokens, created_at "
                    "FROM agent_message WHERE conversation_id = %s ORDER BY id ASC",
                    (conversation_id,),
                )
                return list(cursor.fetchall())

    def history(self, conversation_id: int) -> list[LlmMessage]:
        messages: list[LlmMessage] = []
        for row in self.messages(conversation_id):
            role = row["role"]
            content = row["content"]
            if role == "user":
                messages.append(LlmMessage.user(content or ""))
            elif role == "assistant":
                tool_calls = self._parse_tool_calls(row["tool_calls"], row["id"])
                if content is None and not tool_calls:
                    continue
                messages.append(LlmMessage.assistant(content, tool_calls))
            elif role == "tool" and row["tool_call_id"]:
                messages.append(LlmMessage.tool(row["tool_call_id"], content or ""))
        return messages

    def save_turn(
        self,
        user_id: int,
        conversation: dict[str, Any] | None,
        title: str,
        user_content: str,
        assistant_content: str,
        tool_calls: list[ToolCall],
        prompt_tokens: int,
        completion_tokens: int,
    ) -> SavedTurn:
        tool_calls_json = (
            json.dumps([call.to_payload() for call in tool_calls], ensure_ascii=False)
            if tool_calls
            else None
        )

        with self._database.connection() as conn:
            try:
                with conn.cursor() as cursor:
                    if conversation is None:
                        cursor.execute(
                            "INSERT INTO agent_conversation (user_id, title) VALUES (%s, %s)",
                            (user_id, title or "新会话"),
                        )
                        conversation_id = int(cursor.lastrowid)
                    else:
                        conversation_id = int(conversation["id"])
                        # 模型调用期间会话可能被删除，落库前锁行再确认归属
                        cursor.execute(
                            "SELECT user_id FROM agent_conversation WHERE id = %s FOR UPDATE",
                            (conversation_id,),
                        )
                        row = cursor.fetchone()
                        if row is None or int(row["user_id"]) != user_id:
                            raise AgentError.not_found("会话不存在")

                    cursor.execute(
                        "INSERT INTO agent_message "
                        "(conversation_id, role, content, tool_calls, tool_call_id, "
                        " prompt_tokens, completion_tokens) "
                        "VALUES (%s, 'user', %s, NULL, NULL, 0, 0)",
                        (conversation_id, user_content),
                    )
                    cursor.execute(
                        "INSERT INTO agent_message "
                        "(conversation_id, role, content, tool_calls, tool_call_id, "
                        " prompt_tokens, completion_tokens) "
                        "VALUES (%s, 'assistant', %s, %s, NULL, %s, %s)",
                        (
                            conversation_id,
                            assistant_content,
                            tool_calls_json,
                            prompt_tokens,
                            completion_tokens,
                        ),
                    )
                    message_id = int(cursor.lastrowid)
                    cursor.execute(
                        "UPDATE agent_conversation SET updated_at = NOW() WHERE id = %s",
                        (conversation_id,),
                    )
                conn.commit()
                return SavedTurn(conversation_id=conversation_id, message_id=message_id)
            except Exception:
                conn.rollback()
                raise

    def _parse_tool_calls(self, raw: str | None, message_id: int) -> list[ToolCall]:
        if not raw:
            return []
        try:
            data = json.loads(raw)
        except (TypeError, ValueError):
            logger.warning("Invalid stored tool_calls message_id=%s", message_id)
            return []
        if not isinstance(data, list):
            return []
        return [ToolCall.from_payload(item) for item in data if isinstance(item, dict)]
