from __future__ import annotations

import asyncio
import json
import re
import sqlite3
import sys
import types
import unittest
from collections import defaultdict, deque
from contextlib import contextmanager
from datetime import datetime, timedelta
from pathlib import Path
from typing import Any

# 允许从仓库根目录或 agent 目录运行 unittest
_AGENT_ROOT = Path(__file__).resolve().parents[1]
if str(_AGENT_ROOT) not in sys.path:
    sys.path.insert(0, str(_AGENT_ROOT))

import app.tools.order as order_tools  # noqa: E402
from app.actions import (  # noqa: E402
    ACTION_APPLY_REFUND,
    ActionService,
    PrepareRejected,
    action_event,
)
from app.backend import BackendError  # noqa: E402
from app.chat_service import (  # noqa: E402
    ChatService,
    PreparedTurn,
    build_system_prompt,
    ensure_action_notice,
)
from app.errors import AgentError  # noqa: E402
from app.llm.models import (  # noqa: E402
    LlmMessage,
    LlmResponse,
    ToolCall,
    ToolFunction,
    Usage,
)
from app.tools.base import ToolContext  # noqa: E402
from app.tools.order import PrepareOrder  # noqa: E402
from app.tools.registry import ToolRegistry  # noqa: E402

ORDER_NO = "ORD202611020001"
REFUND_ORDER_NO = "ORD202611020009"
USER_ID = 42
CONVERSATION_ID = 7
TRACE_ID = "trace-refund"
TOKEN = "test-token"
ACTION_TTL_SECONDS = 900
REFUND_REASONS = ("NOT_WANT", "PLAN_CHANGED", "WRONG_PURCHASE", "OTHER")

PREVIEW_PATH = f"/api/orders/{ORDER_NO}/refund-preview"
REFUND_PATH = f"/api/orders/{ORDER_NO}/refund"
AFTER_SALE_PATH = f"/api/orders/{ORDER_NO}/after-sale"


def preview_payload(**overrides: Any) -> dict[str, Any]:
    data = {
        "orderNo": ORDER_NO,
        "eligible": True,
        "amount": 88.5,
        "reason": None,
        "id": 987654,
        "userId": 123456,
        "lastError": "SECRET_PREVIEW_ERROR",
    }
    data.update(overrides)
    return data


def refund_snapshot(**overrides: Any) -> dict[str, Any]:
    data = {
        "id": 987654,
        "orderNo": ORDER_NO,
        "status": 0,
        "reason": "用户取消",
        "amount": 88.5,
        "createdAt": "2026-11-02T10:30:00",
        "refundedAt": None,
        "lastError": "SECRET_REFUND_ERROR",
    }
    data.update(overrides)
    return data


def after_sale_payload(**overrides: Any) -> dict[str, Any]:
    data = {
        "orderNo": ORDER_NO,
        "orderStatus": 70,
        "refund": {
            "id": 987654,
            "status": 3,
            "reason": "用户取消",
            "amount": 88.5,
            "createdAt": "2026-11-02T10:30:00",
            "refundedAt": None,
            "lastError": "SECRET_AFTER_SALE_ERROR",
        },
        "userReason": {"code": "OTHER", "text": "SECRET_USER_TEXT"},
        "timeline": [
            {"key": "REFUND_PROCESSING", "text": "退款处理中", "time": None}
        ],
    }
    data.update(overrides)
    return data


_DATETIME_COLUMNS = {"expires_at", "created_at", "updated_at", "executed_at"}


def _translate_sql(sql: str) -> str:
    sql = re.sub(
        r"DATE_SUB\(\s*NOW\(\)\s*,\s*INTERVAL\s+(\d+)\s+SECOND\s*\)",
        r"datetime(now(), '-\1 seconds')",
        sql,
        flags=re.IGNORECASE,
    )
    sql = re.sub(r"\bNOW\(\)", "now()", sql, flags=re.IGNORECASE)
    return sql.replace("%s", "?")


def _bind(value: Any) -> Any:
    if isinstance(value, datetime):
        return value.strftime("%Y-%m-%d %H:%M:%S")
    return value


def _row_dict(cursor: sqlite3.Cursor, row: tuple[Any, ...]) -> dict[str, Any]:
    columns = [item[0] for item in (cursor.description or [])]
    data = dict(zip(columns, row))
    for key in _DATETIME_COLUMNS.intersection(data):
        value = data[key]
        if isinstance(value, str):
            try:
                data[key] = datetime.fromisoformat(value.replace("Z", "+00:00"))
            except ValueError:
                pass
    return data


class _Cursor:
    def __init__(self, raw: sqlite3.Cursor) -> None:
        self._raw = raw

    def __enter__(self) -> _Cursor:
        return self

    def __exit__(self, exc_type: Any, exc: Any, tb: Any) -> None:
        self._raw.close()

    def execute(self, sql: str, params: tuple[Any, ...] = ()) -> None:
        self._raw.execute(_translate_sql(sql), tuple(_bind(item) for item in params))

    @property
    def rowcount(self) -> int:
        return self._raw.rowcount

    @property
    def lastrowid(self) -> int | None:
        return self._raw.lastrowid

    def fetchone(self) -> dict[str, Any] | None:
        row = self._raw.fetchone()
        return None if row is None else _row_dict(self._raw, row)

    def fetchall(self) -> list[dict[str, Any]]:
        return [_row_dict(self._raw, row) for row in self._raw.fetchall()]


class _Connection:
    def __init__(self, raw: sqlite3.Connection) -> None:
        self._raw = raw

    def cursor(self) -> _Cursor:
        return _Cursor(self._raw.cursor())

    def commit(self) -> None:
        self._raw.commit()

    def rollback(self) -> None:
        self._raw.rollback()

    def close(self) -> None:
        pass


class FakeDatabase:
    """只模拟 agent_pending_action 的数据库边界，不连接真实 MySQL。"""

    def __init__(self) -> None:
        self._raw = sqlite3.connect(":memory:", check_same_thread=False)
        self._raw.create_function(
            "now", 0, lambda: datetime.now().strftime("%Y-%m-%d %H:%M:%S")
        )
        self._raw.execute(
            """
            CREATE TABLE agent_pending_action (
                id TEXT PRIMARY KEY,
                conversation_id INTEGER NOT NULL,
                user_id INTEGER NOT NULL,
                action_type TEXT NOT NULL,
                payload_json TEXT NOT NULL,
                quote_json TEXT NOT NULL,
                summary_json TEXT NOT NULL,
                status TEXT NOT NULL,
                expires_at TEXT NOT NULL,
                result_json TEXT,
                error_message TEXT,
                trace_id TEXT NOT NULL DEFAULT '',
                created_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP,
                updated_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP,
                executed_at TEXT
            )
            """
        )
        self._raw.commit()

    @contextmanager
    def connection(self):
        yield _Connection(self._raw)

    def rows(self) -> list[dict[str, Any]]:
        cursor = self._raw.cursor()
        cursor.execute("SELECT * FROM agent_pending_action ORDER BY id")
        return [_row_dict(cursor, row) for row in cursor.fetchall()]

    def row(self, action_id: str) -> dict[str, Any] | None:
        cursor = self._raw.cursor()
        cursor.execute(
            "SELECT * FROM agent_pending_action WHERE id = ?", (action_id,)
        )
        row = cursor.fetchone()
        return None if row is None else _row_dict(cursor, row)

    def count_actions(self) -> int:
        return len(self.rows())

    def expire(self, action_id: str) -> None:
        with self.connection() as conn:
            cursor = conn.cursor()
            cursor.execute(
                "UPDATE agent_pending_action SET expires_at = %s WHERE id = %s",
                (datetime.now() - timedelta(seconds=5), action_id),
            )
            conn.commit()


class FakeLimiter:
    def __init__(self) -> None:
        self.calls: list[int] = []

    async def acquire(self, user_id: int) -> None:
        self.calls.append(user_id)


class FakeBackend:
    """可配置 GET/POST 的假 Java 后端；未配置的路径直接报错。"""

    def __init__(self) -> None:
        self.calls: list[dict[str, Any]] = []
        self._defaults: dict[str, Any] = {}
        self._queues: dict[str, deque[Any]] = defaultdict(deque)

    def respond(self, path: str, data: Any) -> None:
        self._defaults[path] = data

    def queue(self, path: str, data: Any) -> None:
        self._queues[path].append(data)

    def fail(
        self,
        path: str,
        message: str = "后端服务暂时不可用",
        *,
        code: int | None = None,
        status: int | None = None,
    ) -> None:
        self._defaults[path] = BackendError(message, code=code, status=status)

    def _resolve(self, path: str, method: str) -> Any:
        if self._queues[path]:
            value = self._queues[path].popleft()
        elif path in self._defaults:
            value = self._defaults[path]
        else:
            raise AssertionError(f"unexpected backend {method} {path}")
        if isinstance(value, Exception):
            raise value
        return value

    async def get(
        self,
        path: str,
        token: str,
        params: dict[str, Any] | None = None,
        *,
        quiet: bool = False,
    ) -> Any:
        self.calls.append(
            {"method": "GET", "path": path, "token": token, "params": params}
        )
        return self._resolve(path, "GET")

    async def post(
        self, path: str, token: str, body: dict[str, Any] | None = None
    ) -> Any:
        self.calls.append(
            {"method": "POST", "path": path, "token": token, "body": body}
        )
        return self._resolve(path, "POST")

    def paths(self, method: str | None = None) -> list[str]:
        return [
            call["path"]
            for call in self.calls
            if method is None or call["method"] == method
        ]

    def post_bodies(self, path: str) -> list[dict[str, Any] | None]:
        return [
            call["body"]
            for call in self.calls
            if call["method"] == "POST" and call["path"] == path
        ]


class _FakeRequest:
    async def is_disconnected(self) -> bool:
        return False


class _FakeBudget:
    async def remaining(self, user_id: int) -> None:
        return None

    async def add(self, user_id: int, tokens: int) -> None:
        return None


class _FakeReferences:
    async def write(self, *args: Any) -> bool:
        return False


class _FakeConversations:
    def __init__(self) -> None:
        self.finished: list[tuple[tuple[Any, ...], dict[str, Any]]] = []

    def finish_turn(self, *args: Any, **kwargs: Any) -> int:
        self.finished.append((args, kwargs))
        return 321

    def release_turn(self, *args: Any) -> None:
        pass


class _FakeLLM:
    def __init__(self, responses: list[LlmResponse]) -> None:
        self._responses = iter(responses)

    async def chat(self, messages: Any, tools: Any, timeout: float | None = None) -> LlmResponse:
        return next(self._responses)


class RefundActionTestCase(unittest.IsolatedAsyncioTestCase):
    def setUp(self) -> None:
        self.db = FakeDatabase()
        self.backend = FakeBackend()
        self.limiter = FakeLimiter()
        self.settings = types.SimpleNamespace(
            action_ttl_seconds=ACTION_TTL_SECONDS
        )
        self.actions = self._service(self.db, self.backend, self.limiter)
        self.context = ToolContext(
            user_id=USER_ID,
            conversation_id=CONVERSATION_ID,
            trace_id=TRACE_ID,
            token=TOKEN,
        )

    def _service(
        self, db: FakeDatabase, backend: FakeBackend, limiter: FakeLimiter
    ) -> ActionService:
        return ActionService(self.settings, db, backend, limiter)

    def refund_tool(self):
        cls = getattr(order_tools, "PrepareRefund", None)
        self.assertIsNotNone(
            cls, "PrepareRefund tool must be implemented and exported"
        )
        return cls(self.actions)

    async def prepare_refund(
        self,
        *,
        order_no: str = ORDER_NO,
        reason_code: str = "OTHER",
        conversation_id: int = CONVERSATION_ID,
        user_id: int = USER_ID,
    ) -> dict[str, Any]:
        method = getattr(self.actions, "prepare_refund", None)
        self.assertIsNotNone(
            method, "ActionService.prepare_refund must be implemented"
        )
        return await method(
            user_id=user_id,
            conversation_id=conversation_id,
            trace_id=TRACE_ID,
            token=TOKEN,
            order_no=order_no,
            reason_code=reason_code,
        )

    async def confirm_outcome(self, action_id: str) -> tuple[Any, str]:
        try:
            result = await self.actions.confirm(USER_ID, action_id, TOKEN)
        except (AgentError, BackendError, PrepareRejected) as exc:
            message = getattr(exc, "message", str(exc))
            return None, message
        return result, json.dumps(result, ensure_ascii=False)

    def result_json(self, action_id: str) -> dict[str, Any]:
        row = self.db.row(action_id)
        self.assertIsNotNone(row)
        return json.loads(row["result_json"] or "{}")

    # ---------- prepare_refund / tool ----------

    async def test_prepare_refund_persists_server_amount_summary(self) -> None:
        self.backend.respond(PREVIEW_PATH, preview_payload())

        view = await self.prepare_refund(reason_code="NOT_WANT")

        self.assertEqual("APPLY_REFUND", view["type"])
        self.assertEqual("PENDING", view["status"])
        summary = view["summary"]
        self.assertEqual(ORDER_NO, summary["orderNo"])
        self.assertEqual(88.5, summary["amount"])
        self.assertEqual("NOT_WANT", summary["reasonCode"])
        self.assertNotIn("payUrl", summary)
        self.assertEqual([PREVIEW_PATH], self.backend.paths())
        self.assertEqual(TOKEN, self.backend.calls[0]["token"])
        row = self.db.row(view["actionId"])
        self.assertEqual("APPLY_REFUND", row["action_type"])
        self.assertEqual("PENDING", row["status"])
        payload = json.loads(row["payload_json"])
        self.assertEqual(
            {"orderNo": ORDER_NO, "reasonCode": "NOT_WANT"},
            {key: payload.get(key) for key in ("orderNo", "reasonCode")},
        )
        self.assertNotIn("amount", payload)
        self.assertNotIn("userId", payload)
        self.assertNotIn("SECRET", json.dumps(summary, ensure_ascii=False))

    async def test_prepare_refund_tool_registration_schema_and_default(self) -> None:
        tool = self.refund_tool()
        self.assertEqual("prepare_refund", tool.name)
        schema = tool.parameters()
        props = schema["properties"]
        self.assertEqual({"orderNo", "reasonCode"}, set(props))
        self.assertEqual("string", props["orderNo"]["type"])
        self.assertEqual("string", props["reasonCode"]["type"])
        self.assertEqual(list(REFUND_REASONS), props["reasonCode"]["enum"])
        self.assertEqual(["orderNo"], schema.get("required", []))

        main_source = (_AGENT_ROOT / "app" / "main.py").read_text(encoding="utf-8")
        self.assertRegex(main_source, r"PrepareRefund\s*\(")
        self.assertRegex(main_source, r"PrepareOrder\s*\(")

        self.backend.respond(PREVIEW_PATH, preview_payload())
        result = await tool.execute({"orderNo": ORDER_NO}, self.context)
        self.assertTrue(result.ok)
        payload = json.loads(result.model_text)
        self.assertEqual("OTHER", payload["summary"]["reasonCode"])
        self.assertEqual(ORDER_NO, payload["summary"]["orderNo"])
        self.assertEqual(88.5, payload["summary"]["amount"])
        self.assertIn("确认", payload["note"])
        self.assertRegex(payload["note"], r"未提交|尚未提交")
        self.assertNotIn("已退款", result.model_text)
        self.assertEqual("action", result.ui["type"])
        action = result.action
        self.assertEqual("APPLY_REFUND", action["type"])
        self.assertEqual(ORDER_NO, action["summary"]["orderNo"])
        self.assertIn("confirmPath", action)
        self.assertIn("cancelPath", action)
        self.assertNotIn("payUrl", action)
        self.assertNotIn("payUrl", result.ui)

    async def test_prepare_refund_tool_rejects_extra_arguments_and_bad_reason(self) -> None:
        bad_arguments = [
            {"orderNo": ORDER_NO, "amount": 1},
            {"orderNo": ORDER_NO, "payAmount": 1},
            {"orderNo": ORDER_NO, "userId": 1},
            {"orderNo": ORDER_NO, "user_id": 1},
            {"orderNo": ORDER_NO, "reasonText": "额外说明"},
            {"orderNo": ORDER_NO, "orderId": 1},
            {"orderNo": ORDER_NO, "confirm": True},
            {"orderNo": ORDER_NO, "reasonCode": "BAD"},
            {"orderNo": ORDER_NO, "reasonCode": 1},
            {"orderNo": ORDER_NO, "reasonCode": ["OTHER"]},
        ]
        for arguments in bad_arguments:
            with self.subTest(arguments=arguments):
                self.backend.calls.clear()
                result = await self.refund_tool().execute(arguments, self.context)
                self.assertFalse(result.ok)
                self.assertEqual("invalid_argument", json.loads(result.model_text)["error"])
                self.assertEqual([], self.backend.calls)
                self.assertEqual(0, self.db.count_actions())

    async def test_prepare_refund_tool_accepts_all_whitelisted_reasons(self) -> None:
        for index, reason in enumerate(REFUND_REASONS):
            with self.subTest(reason=reason):
                order_no = f"ORD2026110201{index:02d}"
                path = f"/api/orders/{order_no}/refund-preview"
                self.backend.respond(
                    path, preview_payload(orderNo=order_no, amount=10.0 + index)
                )
                result = await self.refund_tool().execute(
                    {"orderNo": order_no, "reasonCode": reason}, self.context
                )
                self.assertTrue(result.ok)
                payload = json.loads(result.model_text)
                self.assertEqual(reason, payload["summary"]["reasonCode"])
                self.assertEqual(order_no, payload["summary"]["orderNo"])

    async def test_prepare_refund_rejects_bad_preview_without_persisting(self) -> None:
        bad_previews = [
            preview_payload(orderNo="OTHER-ORDER"),
            preview_payload(eligible=False, amount=None, reason="订单已核销"),
            preview_payload(eligible="true"),
            preview_payload(eligible=1),
            preview_payload(amount=None),
            preview_payload(amount=0),
            preview_payload(amount=-1),
            preview_payload(amount="88.5"),
            preview_payload(amount=True),
        ]
        for index, raw in enumerate(bad_previews):
            with self.subTest(case=index):
                db = FakeDatabase()
                backend = FakeBackend()
                backend.respond(PREVIEW_PATH, raw)
                service = self._service(db, backend, FakeLimiter())
                with self.assertRaises((PrepareRejected, BackendError)):
                    await service.prepare_refund(
                        user_id=USER_ID,
                        conversation_id=CONVERSATION_ID,
                        trace_id=TRACE_ID,
                        token=TOKEN,
                        order_no=ORDER_NO,
                        reason_code="OTHER",
                    )
                self.assertEqual(0, db.count_actions())
                self.assertEqual([PREVIEW_PATH], backend.paths())
                self.assertEqual([], backend.paths("POST"))

    async def test_prepare_refund_dedupes_same_user_and_conversation(self) -> None:
        self.backend.respond(PREVIEW_PATH, preview_payload())
        first = await self.prepare_refund(reason_code="NOT_WANT")
        second = await self.prepare_refund(reason_code="NOT_WANT")

        self.assertEqual(first["actionId"], second["actionId"])
        self.assertEqual(1, self.db.count_actions())
        self.assertEqual([PREVIEW_PATH], self.backend.paths())

        third = await self.prepare_refund(
            reason_code="NOT_WANT", conversation_id=CONVERSATION_ID + 1
        )
        self.assertNotEqual(first["actionId"], third["actionId"])
        self.assertEqual(2, self.db.count_actions())
        self.assertEqual([PREVIEW_PATH, PREVIEW_PATH], self.backend.paths())

    # ---------- confirm / recovery / replay ----------

    async def test_confirm_refund_rechecks_preview_and_posts_only_reason_code(self) -> None:
        self.backend.respond(PREVIEW_PATH, preview_payload())
        self.backend.respond(REFUND_PATH, refund_snapshot(status=0))
        prepared = await self.prepare_refund(reason_code="NOT_WANT")
        self.backend.calls.clear()

        result = await self.actions.confirm(
            USER_ID, prepared["actionId"], TOKEN
        )

        self.assertEqual("EXECUTED", result["status"])
        self.assertEqual(ORDER_NO, result["orderNo"])
        self.assertEqual(88.5, result["amount"])
        self.assertEqual(0, result["refundStatus"])
        self.assertFalse(result.get("payUrl"))
        self.assertEqual(
            [PREVIEW_PATH, REFUND_PATH],
            self.backend.paths(),
        )
        self.assertEqual(
            [{"reasonCode": "NOT_WANT"}],
            self.backend.post_bodies(REFUND_PATH),
        )
        stored = self.result_json(prepared["actionId"])
        self.assertEqual(
            {"orderNo": ORDER_NO, "amount": 88.5, "refundStatus": 0}, stored
        )
        self.assertNotIn("payUrl", stored)
        self.assertNotIn("SECRET", stored)

        view = await self.actions.get(USER_ID, prepared["actionId"])
        self.assertFalse(view.get("payUrl"))

        calls_after_execute = list(self.backend.calls)
        replay = await self.actions.confirm(
            USER_ID, prepared["actionId"], TOKEN
        )
        self.assertEqual(result["orderNo"], replay["orderNo"])
        self.assertEqual(result["refundStatus"], replay["refundStatus"])
        self.assertFalse(replay.get("payUrl"))
        self.assertEqual(calls_after_execute, self.backend.calls)

        event = action_event(prepared)
        self.assertEqual("APPLY_REFUND", event["type"])
        self.assertEqual(ORDER_NO, event["summary"]["orderNo"])
        self.assertNotIn("payUrl", event)

    async def test_confirm_refund_rejects_changed_preview_before_post(self) -> None:
        for changed in (
            preview_payload(amount=66.0),
            preview_payload(eligible=False, amount=None, reason="订单已核销"),
            preview_payload(orderNo="OTHER-ORDER"),
        ):
            with self.subTest(changed=changed):
                db = FakeDatabase()
                backend = FakeBackend()
                backend.respond(PREVIEW_PATH, preview_payload())
                service = self._service(db, backend, FakeLimiter())
                prepared = await service.prepare_refund(
                    user_id=USER_ID,
                    conversation_id=CONVERSATION_ID,
                    trace_id=TRACE_ID,
                    token=TOKEN,
                    order_no=ORDER_NO,
                    reason_code="OTHER",
                )
                backend.queue(PREVIEW_PATH, changed)
                backend.calls.clear()
                with self.assertRaises(AgentError):
                    await service.confirm(
                        USER_ID, prepared["actionId"], TOKEN
                    )
                self.assertEqual([PREVIEW_PATH], backend.paths())
                self.assertEqual([], backend.post_bodies(REFUND_PATH))
                self.assertFalse(
                    any("by-request" in path for path in backend.paths())
                )

    async def test_confirm_refund_accepts_every_refund_status_0_to_5(self) -> None:
        for status in range(6):
            with self.subTest(status=status):
                db = FakeDatabase()
                backend = FakeBackend()
                backend.respond(PREVIEW_PATH, preview_payload())
                backend.respond(REFUND_PATH, refund_snapshot(status=status))
                service = self._service(db, backend, FakeLimiter())
                prepared = await service.prepare_refund(
                    user_id=USER_ID,
                    conversation_id=CONVERSATION_ID,
                    trace_id=TRACE_ID,
                    token=TOKEN,
                    order_no=ORDER_NO,
                    reason_code="OTHER",
                )
                result = await service.confirm(
                    USER_ID, prepared["actionId"], TOKEN
                )
                self.assertEqual("EXECUTED", result["status"])
                self.assertEqual(status, result["refundStatus"])
                self.assertFalse(result.get("payUrl"))
                stored = json.loads(db.row(prepared["actionId"])["result_json"])
                self.assertEqual(
                    {"orderNo", "amount", "refundStatus"}, set(stored)
                )

    async def test_confirm_refund_timeout_recovers_from_after_sale(self) -> None:
        self.backend.respond(PREVIEW_PATH, preview_payload())
        self.backend.fail(REFUND_PATH, "后端服务响应超时")
        self.backend.respond(AFTER_SALE_PATH, after_sale_payload())
        prepared = await self.prepare_refund(reason_code="PLAN_CHANGED")
        self.backend.calls.clear()

        result = await self.actions.confirm(
            USER_ID, prepared["actionId"], TOKEN
        )

        self.assertEqual("EXECUTED", result["status"])
        self.assertEqual(ORDER_NO, result["orderNo"])
        self.assertEqual(3, result["refundStatus"])
        self.assertEqual(88.5, result["amount"])
        self.assertFalse(result.get("payUrl"))
        self.assertEqual(
            [PREVIEW_PATH, REFUND_PATH, AFTER_SALE_PATH],
            self.backend.paths(),
        )
        self.assertEqual(1, len(self.backend.post_bodies(REFUND_PATH)))
        self.assertFalse(any("by-request" in path for path in self.backend.paths()))
        self.assertEqual(
            {"orderNo": ORDER_NO, "amount": 88.5, "refundStatus": 3},
            self.result_json(prepared["actionId"]),
        )

    async def test_confirm_refund_abnormal_snapshot_uses_after_sale_not_repost(self) -> None:
        self.backend.respond(PREVIEW_PATH, preview_payload())
        self.backend.respond(
            REFUND_PATH,
            refund_snapshot(status=9, orderNo="OTHER-ORDER", amount=1.0),
        )
        self.backend.respond(
            AFTER_SALE_PATH,
            after_sale_payload(
                refund={
                    "id": 987654,
                    "status": 1,
                    "reason": "用户取消",
                    "amount": 88.5,
                    "createdAt": "2026-11-02T10:30:00",
                    "refundedAt": "2026-11-02T11:00:00",
                    "lastError": None,
                }
            ),
        )
        prepared = await self.prepare_refund(reason_code="OTHER")
        self.backend.calls.clear()

        result = await self.actions.confirm(
            USER_ID, prepared["actionId"], TOKEN
        )

        self.assertEqual("EXECUTED", result["status"])
        self.assertEqual(1, result["refundStatus"])
        self.assertEqual(88.5, result["amount"])
        self.assertEqual(1, len(self.backend.post_bodies(REFUND_PATH)))
        self.assertIn(AFTER_SALE_PATH, self.backend.paths("GET"))
        self.assertFalse(any("by-request" in path for path in self.backend.paths()))

    async def test_confirm_refund_without_evidence_is_unknown_and_never_reposts(self) -> None:
        for label, after_sale in (
            (
                "no-refund",
                after_sale_payload(refund=None, orderStatus=20),
            ),
            ("after-sale-error", BackendError("售后查询不可用")),
        ):
            with self.subTest(case=label):
                db = FakeDatabase()
                backend = FakeBackend()
                backend.respond(PREVIEW_PATH, preview_payload())
                backend.fail(REFUND_PATH, "后端服务响应超时")
                backend.respond(AFTER_SALE_PATH, after_sale)
                service = self._service(db, backend, FakeLimiter())
                prepared = await service.prepare_refund(
                    user_id=USER_ID,
                    conversation_id=CONVERSATION_ID,
                    trace_id=TRACE_ID,
                    token=TOKEN,
                    order_no=ORDER_NO,
                    reason_code="OTHER",
                )
                action_id = prepared["actionId"]
                backend.calls.clear()

                _, text = await self.confirm_outcome_for(
                    service, action_id
                )
                self.assertIn("未知", text)
                self.assertNotIn("成功", text)
                self.assertNotIn("已退款", text)
                self.assertNotIn("到账", text)
                self.assertEqual(1, len(backend.post_bodies(REFUND_PATH)))
                self.assertIn(AFTER_SALE_PATH, backend.paths("GET"))
                self.assertFalse(
                    any("by-request" in path for path in backend.paths())
                )
                self.assertNotEqual("EXECUTED", db.row(action_id)["status"])

                _, second_text = await self.confirm_outcome_for(
                    service, action_id
                )
                self.assertNotIn("成功", second_text)
                self.assertEqual(
                    1,
                    len(backend.post_bodies(REFUND_PATH)),
                    "unknown refund result must not be reclaimed and re-POSTed",
                )
                self.assertFalse(
                    any("by-request" in path for path in backend.paths())
                )

    async def confirm_outcome_for(
        self, service: ActionService, action_id: str
    ) -> tuple[Any, str]:
        try:
            result = await service.confirm(USER_ID, action_id, TOKEN)
        except (AgentError, BackendError, PrepareRejected) as exc:
            message = getattr(exc, "message", str(exc))
            return None, message
        return result, json.dumps(result, ensure_ascii=False)

    # ---------- cancel / expire ----------

    async def test_refund_action_cancel_and_expire_never_post_refund(self) -> None:
        self.backend.respond(PREVIEW_PATH, preview_payload())
        cancelled = await self.prepare_refund(reason_code="OTHER")
        cancel_result = await self.actions.cancel(
            USER_ID, cancelled["actionId"]
        )
        self.assertEqual("CANCELLED", cancel_result["status"])
        with self.assertRaises(AgentError):
            await self.actions.confirm(USER_ID, cancelled["actionId"], TOKEN)
        self.assertEqual([], self.backend.post_bodies(REFUND_PATH))

        expired = await self.prepare_refund(
            reason_code="OTHER", conversation_id=CONVERSATION_ID + 1
        )
        self.db.expire(expired["actionId"])
        view = await self.actions.get(USER_ID, expired["actionId"])
        self.assertEqual("EXPIRED", view["status"])
        with self.assertRaises(AgentError) as gone:
            await self.actions.confirm(USER_ID, expired["actionId"], TOKEN)
        self.assertEqual(410, gone.exception.status)
        self.assertEqual([], self.backend.post_bodies(REFUND_PATH))
        self.assertFalse(any("by-request" in path for path in self.backend.paths()))

    async def test_failed_refund_cancel_rejected_and_stays_failed(self) -> None:
        self.backend.respond(PREVIEW_PATH, preview_payload())
        prepared = await self.prepare_refund(reason_code="OTHER")
        action_id = prepared["actionId"]
        unknown = "退款结果未知，请到订单页查看售后进度"
        with self.db.connection() as conn:
            cursor = conn.cursor()
            cursor.execute(
                "UPDATE agent_pending_action SET status = 'FAILED', "
                "error_message = %s WHERE id = %s",
                (unknown, action_id),
            )
            conn.commit()

        with self.assertRaises(AgentError) as rejected:
            await self.actions.cancel(USER_ID, action_id)
        self.assertEqual(409, rejected.exception.status)
        self.assertEqual(unknown, rejected.exception.message)
        self.assertEqual("FAILED", self.db.row(action_id)["status"])
        self.assertFalse(self.actions._cancel_pending(USER_ID, action_id))
        self.assertEqual("FAILED", self.db.row(action_id)["status"])
        self.assertEqual([], self.backend.post_bodies(REFUND_PATH))

    # ---------- original order flow regression ----------

    async def test_order_placement_still_creates_order_with_pay_url(self) -> None:
        quote = {
            "productId": 11,
            "productTitle": "双人套餐",
            "merchantId": 3,
            "merchantName": "老王饭店",
            "quantity": 1,
            "originalAmount": 128.0,
            "discountAmount": 28.0,
            "payAmount": 100.0,
            "inStock": True,
            "availableStock": 5,
            "userCouponId": None,
            "couponApplied": False,
            "couponReason": None,
            "estimated": True,
        }
        self.backend.respond("/api/orders/quote", quote)
        self.backend.respond("/api/orders", {"orderNo": "ORD202611020002"})

        prepared = await self.actions.prepare(
            user_id=USER_ID,
            conversation_id=CONVERSATION_ID,
            trace_id=TRACE_ID,
            token=TOKEN,
            product_id=11,
            quantity=1,
            user_coupon_id=None,
        )
        self.assertEqual("CREATE_ORDER", prepared["type"])
        result = await self.actions.confirm(
            USER_ID, prepared["actionId"], TOKEN
        )

        self.assertEqual("EXECUTED", result["status"])
        self.assertEqual("ORD202611020002", result["orderNo"])
        self.assertEqual("/pay/ORD202611020002", result["payUrl"])
        create_bodies = self.backend.post_bodies("/api/orders")
        self.assertEqual(1, len(create_bodies))
        self.assertEqual(prepared["actionId"], create_bodies[0]["requestId"])
        self.assertEqual(11, create_bodies[0]["productId"])
        self.assertEqual(100.0, create_bodies[0]["expectedPayAmount"])

    # ---------- prompt / SSE / final wording ----------

    def test_system_prompt_allows_preparing_refund_action(self) -> None:
        prompt = build_system_prompt(types.SimpleNamespace(city="北京"))
        self.assertIn("prepare_refund", prompt)
        self.assertIn("get_after_sale", prompt)
        self.assertNotIn("不支持 Agent 支付、申请或撤回退款", prompt)
        self.assertNotIn("Agent 不能申请、撤回或修改退款", prompt)

    async def test_refund_stream_emits_action_and_blocks_false_success(self) -> None:
        self.backend.respond(PREVIEW_PATH, preview_payload())
        tool = self.refund_tool()
        events = await self._run_stream(
            tool,
            "prepare_refund",
            {"orderNo": ORDER_NO},
            final_text="已为您退款成功，款项已到账。",
        )
        names = [name for name, _ in events]
        self.assertNotIn("error", names)
        self.assertIn("action_required", names)
        self.assertLess(
            names.index("action_required"), names.index("message"),
            "action_required must be emitted before final message",
        )
        action = dict(events)["action_required"]
        self.assertEqual("APPLY_REFUND", action["type"])
        self.assertEqual(ORDER_NO, action["summary"]["orderNo"])
        self.assertEqual(88.5, action["summary"]["amount"])
        self.assertEqual("OTHER", action["summary"]["reasonCode"])
        self.assertNotIn("payUrl", action)
        content = dict(events)["message"]["content"]
        self.assertIn("点击确认", content)
        self.assertNotIn("退款成功", content)
        self.assertNotIn("已到账", content)
        self.assertNotIn("已为您退款成功", content)

    def test_action_notice_rejects_claimed_refund_submitted(self) -> None:
        notice = ensure_action_notice(
            "退款申请已提交，正在处理",
            True,
            {ACTION_APPLY_REFUND},
        )
        self.assertNotIn("已提交", notice)
        self.assertIn("尚未提交", notice)

    async def test_order_stream_still_uses_order_notice_not_refund_notice(self) -> None:
        quote = {
            "productId": 11,
            "productTitle": "双人套餐",
            "merchantId": 3,
            "merchantName": "老王饭店",
            "quantity": 1,
            "originalAmount": 128.0,
            "discountAmount": 28.0,
            "payAmount": 100.0,
            "inStock": True,
            "availableStock": 5,
            "userCouponId": None,
            "couponApplied": False,
            "couponReason": None,
            "estimated": True,
        }
        self.backend.respond("/api/orders/quote", quote)
        events = await self._run_stream(
            PrepareOrder(self.actions),
            "prepare_order",
            {"productId": 11},
            final_text="已下单成功，请去支付。",
        )
        action = dict(events)["action_required"]
        self.assertEqual("CREATE_ORDER", action["type"])
        content = dict(events)["message"]["content"]
        self.assertIn("订单尚未创建", content)
        self.assertIn("点击确认", content)
        self.assertNotIn("已下单成功", content)
        self.assertNotIn("退款尚未提交", content)

    async def test_stream_emits_eval_trace_only_when_enabled(self) -> None:
        self.backend.respond(PREVIEW_PATH, preview_payload())
        events = await self._run_stream(
            self.refund_tool(),
            "prepare_refund",
            {"orderNo": ORDER_NO},
            final_text="请点击确认。",
            eval_trace_enabled=True,
        )
        traces = [data for name, data in events if name == "trace"]
        self.assertEqual(2, len(traces))
        self.assertEqual(1, traces[0]["step"])
        self.assertFalse(traces[0]["final"])
        self.assertEqual("prepare_refund", traces[0]["toolCalls"][0]["name"])
        self.assertIn(ORDER_NO, traces[0]["toolCalls"][0]["arguments"])
        self.assertTrue(traces[1]["final"])
        self.assertEqual([], traces[1]["toolCalls"])

        disabled = await self._run_stream(
            self.refund_tool(),
            "prepare_refund",
            {"orderNo": ORDER_NO},
            final_text="请点击确认。",
            eval_trace_enabled=False,
        )
        self.assertNotIn("trace", [name for name, _ in disabled])

    async def _run_stream(
        self,
        tool: Any,
        tool_name: str,
        arguments: dict[str, Any],
        final_text: str,
        eval_trace_enabled: bool = False,
    ) -> list[tuple[str, dict[str, Any]]]:
        tool_call = ToolCall(
            id="call_1",
            type="function",
            function=ToolFunction(
                name=tool_name,
                arguments=json.dumps(arguments, ensure_ascii=False),
            ),
        )
        llm = _FakeLLM(
            [
                LlmResponse(
                    content=None,
                    tool_calls=[tool_call],
                    usage=Usage.empty(),
                ),
                LlmResponse(
                    content=final_text,
                    tool_calls=[],
                    usage=Usage.empty(),
                ),
            ]
        )
        settings = types.SimpleNamespace(
            tool_max_steps=4,
            tool_max_calls=8,
            tool_timeout_seconds=2.0,
            llm_timeout_seconds=25.0,
            reference_max=5,
            prompt_version="test",
            eval_trace_enabled=eval_trace_enabled,
        )
        service = ChatService(
            settings,
            llm,
            ToolRegistry([tool]),
            _FakeConversations(),
            self.limiter,
            _FakeBudget(),
            _FakeReferences(),
        )
        prepared = PreparedTurn(
            conversation_id=CONVERSATION_ID,
            user_message_id=1,
            user_id=USER_ID,
            trace_id=TRACE_ID,
            lock_token="lock-token",
            auth_token=TOKEN,
            messages=[LlmMessage.user("帮我处理订单退款")],
            deadline=asyncio.get_running_loop().time() + 5.0,
            user_text="帮我处理订单退款",
        )
        return [item async for item in service.stream_turn(_FakeRequest(), prepared)]


if __name__ == "__main__":
    unittest.main()
