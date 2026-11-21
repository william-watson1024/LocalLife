from __future__ import annotations

import json
import logging
from dataclasses import dataclass
from typing import Any

from pymysql.err import OperationalError

from .config import Settings
from .db import Database
from .errors import AgentError
from .llm.models import LlmMessage, ToolCall
from .message_cards import clean_message_cards, order_references

logger = logging.getLogger(__name__)


@dataclass(frozen=True)
class StartedTurn:
    conversation_id: int
    user_message_id: int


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
        """Full transcript for the detail API."""
        with self._database.connection() as conn:
            with conn.cursor() as cursor:
                cursor.execute(
                    "SELECT m.*, ui.cards_json FROM agent_message m "
                    "LEFT JOIN agent_message_ui ui ON ui.message_id = m.id "
                    "WHERE m.conversation_id = %s ORDER BY m.id ASC",
                    (conversation_id,),
                )
                return list(cursor.fetchall())

    def history(
        self, conversation_id: int, limit: int = 20, max_chars: int = 6000
    ) -> list[LlmMessage]:
        """Last N stored messages, returned oldest-first for the model.

        条数和字符双限制：先取最近 N 条，再从最旧开始丢到总字符数以内，
        至少保留最近一组 user/assistant。This must not use the detail query:
        feeding the whole transcript grows the input cost every turn and can
        eventually exceed the model context window.
        """
        safe_limit = max(1, min(int(limit), 50))
        with self._database.connection() as conn:
            with conn.cursor() as cursor:
                cursor.execute(
                    "SELECT m.*, ui.cards_json FROM agent_message m "
                    "LEFT JOIN agent_message_ui ui ON ui.message_id = m.id "
                    "WHERE m.conversation_id = %s "
                    f"ORDER BY m.id DESC LIMIT {safe_limit}",
                    (conversation_id,),
                )
                rows = list(cursor.fetchall())
        rows.reverse()
        rows = self._trim_history(rows, max(1, int(max_chars)))
        logger.info(
            "Agent history conversation_id=%s messages=%s chars=%s max_chars=%s",
            conversation_id,
            len(rows),
            sum(len(row["content"] or "") for row in rows),
            max_chars,
        )
        return self._to_history(rows)

    @staticmethod
    def _trim_history(
        rows: list[dict[str, Any]], max_chars: int
    ) -> list[dict[str, Any]]:
        """保留最近完整问答，再按剩余额度回放较新的未答消息和更早上下文。

        连续失败的回合会留下多条没有 assistant 的 user 消息；旧实现把它们和
        最近一组 user/assistant 一起当成“必须保留”，总字符数会超过上限。
        """
        if not rows:
            return rows

        def size(row: dict[str, Any]) -> int:
            return len(row["content"] or "")

        last_assistant = next(
            (
                index
                for index in range(len(rows) - 1, -1, -1)
                if rows[index]["role"] == "assistant"
            ),
            None,
        )

        if last_assistant is None:
            # 没有完整问答：只保留最近的未答消息，至少保留最后一条
            start = len(rows)
            total = 0
            for index in range(len(rows) - 1, -1, -1):
                length = size(rows[index])
                if start < len(rows) and total + length > max_chars:
                    break
                total += length
                start = index
            return _from_user(rows[start:])

        # 最近一组 user/assistant 是必须保留的核心
        core_start = last_assistant
        for index in range(last_assistant - 1, -1, -1):
            if rows[index]["role"] == "user":
                core_start = index
                break
        core = rows[core_start : last_assistant + 1]
        total = sum(size(row) for row in core)

        # 1) 核心之后是未答 user 消息：从新到旧保留一个连续后缀
        tail_start = len(rows)
        for index in range(len(rows) - 1, last_assistant, -1):
            length = size(rows[index])
            if total + length > max_chars:
                break
            total += length
            tail_start = index

        # 2) 更早的上下文：从新到旧继续加，直到额度用完
        head_start = core_start
        for index in range(core_start - 1, -1, -1):
            length = size(rows[index])
            if total + length > max_chars:
                break
            total += length
            head_start = index

        selected = rows[head_start:core_start] + core + rows[tail_start:]
        return _from_user(selected)

    def latest_assistant_id(self, conversation_id: int) -> int | None:
        """当前最新 assistant 消息 id；推荐引用只能和它对齐。"""
        with self._database.connection() as conn:
            with conn.cursor() as cursor:
                cursor.execute(
                    "SELECT id FROM agent_message "
                    "WHERE conversation_id = %s AND role = 'assistant' "
                    "ORDER BY id DESC LIMIT 1",
                    (conversation_id,),
                )
                row = cursor.fetchone()
        return int(row["id"]) if row is not None else None

    def claim_turn(self, conversation_id: int, token: str, ttl_seconds: int) -> bool:
        """Atomically claim an idle/expired conversation.

        Do not split this into DELETE-expired + INSERT: under REPEATABLE READ the
        DELETE gap locks and the following INSERT can deadlock when two requests
        race for the same idle conversation. A single upsert serializes on the
        primary key, and the token read decides who actually won.
        """
        with self._database.connection() as conn:
            try:
                with conn.cursor() as cursor:
                    cursor.execute(
                        "INSERT INTO agent_conversation_lock "
                        "(conversation_id, token, expires_at) "
                        "VALUES (%s, %s, DATE_ADD(NOW(), INTERVAL %s SECOND)) "
                        "ON DUPLICATE KEY UPDATE "
                        # Token first: the expires_at assignment below must still
                        # see the old expiry when deciding whether to take over.
                        "token = IF(expires_at < NOW(), %s, token), "
                        "expires_at = IF(expires_at < NOW(), "
                        "DATE_ADD(NOW(), INTERVAL %s SECOND), expires_at)",
                        (
                            conversation_id,
                            token,
                            ttl_seconds,
                            token,
                            ttl_seconds,
                        ),
                    )
                    cursor.execute(
                        "SELECT token FROM agent_conversation_lock "
                        "WHERE conversation_id = %s",
                        (conversation_id,),
                    )
                    row = cursor.fetchone()
                conn.commit()
                return row is not None and row["token"] == token
            except OperationalError as exc:
                conn.rollback()
                # 1213 deadlock / 1205 lock wait timeout: a concurrent claim won.
                # Map it to the normal 409 path instead of a global 500.
                if exc.args and exc.args[0] in (1205, 1213):
                    return False
                raise
            except Exception:
                conn.rollback()
                raise

    def start_new_turn(
        self,
        user_id: int,
        title: str,
        user_content: str,
        token: str,
        ttl_seconds: int,
    ) -> StartedTurn:
        """Create conversation + lock + user message in one transaction.

        The conversation is not visible to the list/detail APIs until this commits,
        and the lock row is committed in the same transaction. A second request
        therefore cannot observe the new conversation without also seeing the lock.
        """
        with self._database.connection() as conn:
            try:
                with conn.cursor() as cursor:
                    cursor.execute(
                        "INSERT INTO agent_conversation (user_id, title) VALUES (%s, %s)",
                        (user_id, title or "新会话"),
                    )
                    conversation_id = int(cursor.lastrowid)
                    self._insert_lock(cursor, conversation_id, token, ttl_seconds)
                    cursor.execute(
                        "INSERT INTO agent_message "
                        "(conversation_id, role, content, tool_calls, tool_call_id, "
                        " prompt_tokens, completion_tokens) "
                        "VALUES (%s, 'user', %s, NULL, NULL, 0, 0)",
                        (conversation_id, user_content),
                    )
                    user_message_id = int(cursor.lastrowid)
                    cursor.execute(
                        "UPDATE agent_conversation SET updated_at = NOW() WHERE id = %s",
                        (conversation_id,),
                    )
                conn.commit()
                return StartedTurn(
                    conversation_id=conversation_id,
                    user_message_id=user_message_id,
                )
            except Exception:
                conn.rollback()
                raise

    def start_existing_turn(
        self,
        user_id: int,
        conversation_id: int,
        user_content: str,
        token: str,
    ) -> StartedTurn:
        """Persist the user message while holding the already-claimed turn lock."""
        with self._database.connection() as conn:
            try:
                with conn.cursor() as cursor:
                    cursor.execute(
                        "SELECT user_id FROM agent_conversation WHERE id = %s FOR UPDATE",
                        (conversation_id,),
                    )
                    row = cursor.fetchone()
                    if row is None or int(row["user_id"]) != user_id:
                        raise AgentError.not_found("会话不存在")
                    self._require_lock(cursor, conversation_id, token)

                    cursor.execute(
                        "INSERT INTO agent_message "
                        "(conversation_id, role, content, tool_calls, tool_call_id, "
                        " prompt_tokens, completion_tokens) "
                        "VALUES (%s, 'user', %s, NULL, NULL, 0, 0)",
                        (conversation_id, user_content),
                    )
                    user_message_id = int(cursor.lastrowid)
                    cursor.execute(
                        "UPDATE agent_conversation SET updated_at = NOW() WHERE id = %s",
                        (conversation_id,),
                    )
                conn.commit()
                return StartedTurn(
                    conversation_id=conversation_id,
                    user_message_id=user_message_id,
                )
            except Exception:
                conn.rollback()
                raise

    def finish_turn(
        self,
        user_id: int,
        conversation_id: int,
        assistant_content: str,
        tool_calls: list[ToolCall],
        prompt_tokens: int,
        completion_tokens: int,
        token: str,
        release_lock: bool = True,
        cards: list[dict[str, Any]] | None = None,
    ) -> int:
        """Persist the assistant message; optionally release the turn lock.

        ``release_lock=False`` keeps the lock after the assistant commit so the
        stream can write Redis references before another turn is admitted.
        """
        tool_calls_json = (
            json.dumps([call.to_payload() for call in tool_calls], ensure_ascii=False)
            if tool_calls
            else None
        )

        with self._database.connection() as conn:
            try:
                with conn.cursor() as cursor:
                    cursor.execute(
                        "SELECT user_id FROM agent_conversation WHERE id = %s FOR UPDATE",
                        (conversation_id,),
                    )
                    row = cursor.fetchone()
                    if row is None or int(row["user_id"]) != user_id:
                        raise AgentError.not_found("会话不存在")
                    self._require_lock(cursor, conversation_id, token)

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
                    assistant_message_id = int(cursor.lastrowid)
                    safe_cards = clean_message_cards(cards)
                    if safe_cards:
                        cursor.execute(
                            "INSERT INTO agent_message_ui (message_id, cards_json) VALUES (%s, %s)",
                            (assistant_message_id, json.dumps(safe_cards, ensure_ascii=False)),
                        )
                    cursor.execute(
                        "UPDATE agent_conversation SET updated_at = NOW() WHERE id = %s",
                        (conversation_id,),
                    )
                    if release_lock:
                        self._delete_lock(cursor, conversation_id, token)
                conn.commit()
                return assistant_message_id
            except Exception:
                conn.rollback()
                raise

    def release_turn(self, conversation_id: int, token: str) -> None:
        if not token:
            return
        try:
            with self._database.connection() as conn:
                try:
                    with conn.cursor() as cursor:
                        self._delete_lock(cursor, conversation_id, token)
                    conn.commit()
                except Exception:
                    conn.rollback()
                    raise
        except Exception:
            logger.warning(
                "Failed to release agent turn lock conversation_id=%s",
                conversation_id,
                exc_info=True,
            )

    def _insert_lock(
        self,
        cursor: Any,
        conversation_id: int,
        token: str,
        ttl_seconds: int,
    ) -> None:
        cursor.execute(
            "INSERT INTO agent_conversation_lock (conversation_id, token, expires_at) "
            "VALUES (%s, %s, DATE_ADD(NOW(), INTERVAL %s SECOND))",
            (conversation_id, token, ttl_seconds),
        )

    def _require_lock(self, cursor: Any, conversation_id: int, token: str) -> None:
        cursor.execute(
            "SELECT token FROM agent_conversation_lock "
            "WHERE conversation_id = %s FOR UPDATE",
            (conversation_id,),
        )
        row = cursor.fetchone()
        if row is None or row["token"] != token:
            raise AgentError.conflict("会话正在生成回复，请稍后再试")

    @staticmethod
    def _delete_lock(cursor: Any, conversation_id: int, token: str) -> None:
        cursor.execute(
            "DELETE FROM agent_conversation_lock "
            "WHERE conversation_id = %s AND token = %s",
            (conversation_id, token),
        )

    def _to_history(self, rows: list[dict[str, Any]]) -> list[LlmMessage]:
        messages: list[LlmMessage] = []
        for row in rows:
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
        # 只回放最新 assistant 对应的可见订单序号；不让更旧的列表冒充本轮候选。
        latest = next((row for row in reversed(rows) if row["role"] == "assistant"), None)
        refs = order_references(latest.get("cards_json")) if latest else []
        if refs:
            messages.append(LlmMessage.user(json.dumps(
                {"order_reference_data": refs}, ensure_ascii=False, separators=(",", ":")
            )))
        return messages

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


def _from_user(rows: list[dict[str, Any]]) -> list[dict[str, Any]]:
    """回放必须从 user 开始；丢掉截断后落单的 assistant / tool。"""
    start = 0
    while start < len(rows) and rows[start]["role"] != "user":
        start += 1
    return rows[start:]
