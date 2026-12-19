from __future__ import annotations

import asyncio
import json
import sys
import types
import unittest
from pathlib import Path
from typing import Any

# 允许从仓库根目录或 agent 目录运行 unittest
_AGENT_ROOT = Path(__file__).resolve().parents[1]
if str(_AGENT_ROOT) not in sys.path:
    sys.path.insert(0, str(_AGENT_ROOT))

from app.backend import BackendError  # noqa: E402
from app.tools.base import ToolContext, ToolResult  # noqa: E402
from app.tools.readonly import build_readonly_tools  # noqa: E402
from app.tools.registry import ToolRegistry  # noqa: E402

ORDER_NO = "ORD202611020001"
USER_ID = 42
CONVERSATION_ID = 7
TRACE_ID = "trace-after-sale"
TOKEN = "test-token"

PREVIEW_KEYS = {"orderNo", "eligible", "amount", "reason"}
AFTER_SALE_KEYS = {
    "orderNo",
    "orderStatus",
    "orderStatusText",
    "refund",
    "userReason",
    "timeline",
}
REFUND_KEYS = {"status", "statusText", "amount", "createdAt", "refundedAt"}
TIMELINE_KEYS = {"key", "time"}

# 这些内容绝不能进入模型可见输出、摘要或 UI
SECRET_ID = 987654321
SECRET_LAST_ERROR = "INTERNAL_LAST_ERROR_77"
SECRET_TIMELINE_TEXT = "TIMELINE_INTERNAL_ERROR_88"
SECRET_USER_TEXT = "USER_FREE_TEXT_99"
SECRET_REFUND_REASON = "REFUND_REASON_FREE_TEXT_66"
SECRET_COUPON = "12345678"


class FakeBackend:
    """按路径配置响应的假 Backend，只允许 GET，不支持任何写操作。"""

    def __init__(self) -> None:
        self.calls: list[dict[str, Any]] = []
        self._responses: dict[str, Any] = {}

    def respond(self, path: str, data: Any) -> None:
        self._responses[path] = data

    def fail(self, path: str, message: str = "后端服务暂时不可用") -> None:
        self._responses[path] = BackendError(message)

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
        if path not in self._responses:
            raise AssertionError(f"unexpected backend GET {path}")
        value = self._responses[path]
        if isinstance(value, Exception):
            raise value
        return value

    async def post(
        self, path: str, token: str, body: dict[str, Any] | None = None
    ) -> Any:
        self.calls.append(
            {
                "method": "POST",
                "path": path,
                "token": token,
                "params": body,
            }
        )
        raise AssertionError(f"write operation is forbidden: POST {path}")


def order_payload(**overrides: Any) -> dict[str, Any]:
    data = {
        "orderNo": ORDER_NO,
        "status": 20,
        "productTitle": "双人套餐",
        "merchantName": "老王饭店",
        "quantity": 1,
        "originalAmount": 128.0,
        "discountAmount": 28.0,
        "payAmount": 100.0,
        "createdAt": "2026-11-02T10:00:00",
        "paidAt": "2026-11-02T10:01:00",
        "verifiedAt": None,
        "refundStatus": None,
        "refundReason": None,
        "voucherCode": SECRET_COUPON,
        "userId": 123456,
    }
    data.update(overrides)
    return data


def preview_payload(**overrides: Any) -> dict[str, Any]:
    data = {
        "orderNo": ORDER_NO,
        "eligible": True,
        "amount": 100.0,
        "reason": None,
        "id": SECRET_ID,
        "userId": 123456,
        "voucherCode": SECRET_COUPON,
        "lastError": SECRET_LAST_ERROR,
    }
    data.update(overrides)
    return data


def after_sale_payload(**overrides: Any) -> dict[str, Any]:
    data = {
        "orderNo": ORDER_NO,
        "orderStatus": 70,
        "refund": {
            "id": SECRET_ID,
            "status": 2,
            "reason": SECRET_REFUND_REASON,
            "amount": 100.0,
            "createdAt": [2026, 11, 2, 10, 30, 0],
            "refundedAt": None,
            "lastError": SECRET_LAST_ERROR,
        },
        "userReason": {"code": "QUALITY", "text": SECRET_USER_TEXT},
        "timeline": [
            {"key": "PAID", "text": "订单已支付", "time": "2026-11-02T10:01:00"},
            {
                "key": "REFUND_APPLIED",
                "text": "退款申请已提交",
                "time": "2026-11-02T10:30:00",
            },
            {
                "key": "REFUND_FAILED",
                "text": f"退款失败，系统将自动重试：{SECRET_TIMELINE_TEXT}",
                "time": None,
            },
        ],
        "voucherCode": SECRET_COUPON,
    }
    data.update(overrides)
    return data


class AfterSaleToolTestCase(unittest.IsolatedAsyncioTestCase):
    def setUp(self) -> None:
        self.backend = FakeBackend()
        self.registry = ToolRegistry(build_readonly_tools(self.backend))
        self.context = ToolContext(
            user_id=USER_ID,
            conversation_id=CONVERSATION_ID,
            trace_id=TRACE_ID,
            token=TOKEN,
        )

    def tool(self, name: str):
        tool = self.registry.find(name)
        self.assertIsNotNone(tool, f"tool {name} must be registered")
        return tool

    async def execute(self, name: str, arguments: dict[str, Any]) -> tuple[ToolResult, dict[str, Any]]:
        result = await self.tool(name).execute(arguments, self.context)
        try:
            payload = json.loads(result.model_text)
        except json.JSONDecodeError:
            payload = {}
        return result, payload

    def assert_all_gets_use_token(self) -> None:
        self.assertTrue(self.backend.calls, "expected at least one backend call")
        for call in self.backend.calls:
            self.assertEqual("GET", call["method"], f"write call forbidden: {call}")
            self.assertEqual(TOKEN, call["token"], "auth token must be forwarded")

    def assert_no_secret(self, result: ToolResult) -> None:
        blob = "\n".join(
            [
                result.model_text,
                result.summary,
                json.dumps(result.ui, ensure_ascii=False),
            ]
        )
        for secret in (
            str(SECRET_ID),
            SECRET_LAST_ERROR,
            SECRET_TIMELINE_TEXT,
            SECRET_USER_TEXT,
            SECRET_REFUND_REASON,
            SECRET_COUPON,
        ):
            self.assertNotIn(secret, blob)

    # ---------- get_order / refund-preview ----------

    async def test_get_order_default_does_not_call_refund_preview(self) -> None:
        self.backend.respond(f"/api/orders/{ORDER_NO}", order_payload())

        result, payload = await self.execute("get_order", {"orderNo": ORDER_NO})

        self.assertTrue(result.ok)
        self.assertEqual(ORDER_NO, payload["order"]["orderNo"])
        self.assertIsNone(payload.get("refundPreview"))
        self.assertEqual([f"/api/orders/{ORDER_NO}"], [c["path"] for c in self.backend.calls])
        self.assert_all_gets_use_token()

    async def test_get_order_explicit_false_does_not_call_refund_preview(self) -> None:
        self.backend.respond(f"/api/orders/{ORDER_NO}", order_payload())

        result, payload = await self.execute(
            "get_order",
            {"orderNo": ORDER_NO, "includeRefundPreview": False},
        )

        self.assertTrue(result.ok)
        self.assertEqual([f"/api/orders/{ORDER_NO}"], [c["path"] for c in self.backend.calls])
        self.assertIsNone(payload.get("refundPreview"))

    async def test_get_order_true_fetches_preview_after_order(self) -> None:
        self.backend.respond(f"/api/orders/{ORDER_NO}", order_payload())
        self.backend.respond(
            f"/api/orders/{ORDER_NO}/refund-preview", preview_payload()
        )

        result, payload = await self.execute(
            "get_order",
            {"orderNo": ORDER_NO, "includeRefundPreview": True},
        )

        self.assertTrue(result.ok)
        self.assertEqual(
            [
                f"/api/orders/{ORDER_NO}",
                f"/api/orders/{ORDER_NO}/refund-preview",
            ],
            [c["path"] for c in self.backend.calls],
        )
        preview = payload["refundPreview"]
        self.assertEqual(PREVIEW_KEYS, set(preview))
        self.assertEqual(ORDER_NO, preview["orderNo"])
        self.assertIs(True, preview["eligible"])
        self.assertEqual(100.0, preview["amount"])
        self.assertIsNone(preview["reason"])
        self.assertEqual(ORDER_NO, payload["order"]["orderNo"])
        self.assert_all_gets_use_token()

    async def test_get_order_preview_ineligible_keeps_reason(self) -> None:
        self.backend.respond(f"/api/orders/{ORDER_NO}", order_payload(status=60))
        self.backend.respond(
            f"/api/orders/{ORDER_NO}/refund-preview",
            preview_payload(
                eligible=False,
                amount=None,
                reason="订单已核销，不支持退款",
            ),
        )

        result, payload = await self.execute(
            "get_order",
            {"orderNo": ORDER_NO, "includeRefundPreview": True},
        )

        self.assertTrue(result.ok)
        preview = payload["refundPreview"]
        self.assertEqual(PREVIEW_KEYS, set(preview))
        self.assertIs(False, preview["eligible"])
        self.assertIsNone(preview["amount"])
        # reason 是 Java 给用户看的拒绝原因，允许保留
        self.assertEqual("订单已核销，不支持退款", preview["reason"])

    async def test_get_order_preview_backend_error_keeps_order_and_unknown(self) -> None:
        self.backend.respond(f"/api/orders/{ORDER_NO}", order_payload())
        self.backend.fail(
            f"/api/orders/{ORDER_NO}/refund-preview", "预览服务暂时不可用"
        )

        result, payload = await self.execute(
            "get_order",
            {"orderNo": ORDER_NO, "includeRefundPreview": True},
        )

        self.assertTrue(result.ok, "preview failure must not discard the order")
        self.assertEqual(ORDER_NO, payload["order"]["orderNo"])
        preview = payload["refundPreview"]
        self.assertIsNotNone(preview, "must expose unknown eligibility explicitly")
        self.assertTrue(set(preview) <= PREVIEW_KEYS)
        self.assertEqual(ORDER_NO, preview["orderNo"])
        self.assertIsNone(preview["eligible"], "eligibility must be unknown, not false")
        # 不能误报为不符合退款条件
        self.assertNotIn("不可退", result.summary)
        self.assertNotIn("不符合", result.summary)
        self.assert_no_secret(result)

    async def test_get_order_preview_missing_order_no_is_unknown_and_kept(self) -> None:
        self.backend.respond(f"/api/orders/{ORDER_NO}", order_payload())
        self.backend.respond(
            f"/api/orders/{ORDER_NO}/refund-preview",
            {"eligible": True, "amount": 50.0, "reason": None},
        )

        result, payload = await self.execute(
            "get_order",
            {"orderNo": ORDER_NO, "includeRefundPreview": True},
        )

        self.assertTrue(result.ok)
        self.assertEqual(ORDER_NO, payload["order"]["orderNo"])
        preview = payload["refundPreview"]
        self.assertIsNone(preview["eligible"])
        self.assertTrue(set(preview) <= PREVIEW_KEYS)

    async def test_get_order_preview_mismatched_order_no_does_not_leak(self) -> None:
        self.backend.respond(f"/api/orders/{ORDER_NO}", order_payload())
        self.backend.respond(
            f"/api/orders/{ORDER_NO}/refund-preview",
            preview_payload(orderNo="OTHER-ORDER"),
        )

        result, payload = await self.execute(
            "get_order",
            {"orderNo": ORDER_NO, "includeRefundPreview": True},
        )

        self.assertTrue(result.ok)
        self.assertEqual(ORDER_NO, payload["order"]["orderNo"])
        preview = payload["refundPreview"]
        self.assertIsNone(preview["eligible"])
        self.assertEqual(ORDER_NO, preview["orderNo"])
        self.assertNotIn("OTHER-ORDER", result.model_text)

    async def test_get_order_preview_non_bool_eligible_is_not_misreported(self) -> None:
        self.backend.respond(f"/api/orders/{ORDER_NO}", order_payload())
        self.backend.respond(
            f"/api/orders/{ORDER_NO}/refund-preview",
            preview_payload(eligible="true"),
        )

        result, payload = await self.execute(
            "get_order",
            {"orderNo": ORDER_NO, "includeRefundPreview": True},
        )

        self.assertTrue(result.ok)
        preview = payload["refundPreview"]
        self.assertIsNone(preview["eligible"])
        self.assertTrue(set(preview) <= PREVIEW_KEYS)

    async def test_get_order_preview_non_dict_payload_is_unknown(self) -> None:
        self.backend.respond(f"/api/orders/{ORDER_NO}", order_payload())
        self.backend.respond(
            f"/api/orders/{ORDER_NO}/refund-preview",
            ["not", "an", "object"],
        )

        result, payload = await self.execute(
            "get_order",
            {"orderNo": ORDER_NO, "includeRefundPreview": True},
        )

        self.assertTrue(result.ok)
        self.assertEqual(ORDER_NO, payload["order"]["orderNo"])
        preview = payload["refundPreview"]
        self.assertIsNone(preview["eligible"])
        self.assertTrue(set(preview) <= PREVIEW_KEYS)

    async def test_get_order_order_failure_does_not_call_preview(self) -> None:
        self.backend.fail(f"/api/orders/{ORDER_NO}", "订单不存在")

        result, payload = await self.execute(
            "get_order",
            {"orderNo": ORDER_NO, "includeRefundPreview": True},
        )

        self.assertFalse(result.ok)
        self.assertEqual("backend_error", payload["error"])
        self.assertEqual([f"/api/orders/{ORDER_NO}"], [c["path"] for c in self.backend.calls])

    async def test_get_order_order_no_mismatch_is_rejected(self) -> None:
        self.backend.respond(
            f"/api/orders/{ORDER_NO}", order_payload(orderNo="OTHER-ORDER")
        )

        result, payload = await self.execute(
            "get_order",
            {"orderNo": ORDER_NO, "includeRefundPreview": True},
        )

        self.assertFalse(result.ok)
        self.assertNotIn("order", payload)
        self.assertNotIn("OTHER-ORDER", result.model_text)
        self.assertEqual([f"/api/orders/{ORDER_NO}"], [c["path"] for c in self.backend.calls])

    async def test_get_order_include_refund_preview_must_be_strict_bool(self) -> None:
        self.backend.respond(f"/api/orders/{ORDER_NO}", order_payload())
        for bad in ("true", "false", 1, 0, [], {}, [True]):
            with self.subTest(value=bad):
                self.backend.calls.clear()
                result, payload = await self.execute(
                    "get_order",
                    {"orderNo": ORDER_NO, "includeRefundPreview": bad},
                )
                self.assertFalse(result.ok)
                self.assertEqual("invalid_argument", payload["error"])
                self.assertEqual([], self.backend.calls)

    def test_get_order_schema_has_optional_boolean_include_refund_preview(self) -> None:
        schema = self.tool("get_order").parameters()
        prop = schema["properties"]["includeRefundPreview"]
        self.assertEqual("boolean", prop["type"])
        self.assertNotIn("includeRefundPreview", schema.get("required", []))

    # ---------- get_after_sale ----------

    def test_get_after_sale_is_registered_with_required_order_no(self) -> None:
        schema = self.tool("get_after_sale").parameters()
        self.assertIn("orderNo", schema["properties"])
        self.assertEqual("string", schema["properties"]["orderNo"]["type"])
        self.assertEqual(["orderNo"], schema.get("required"))

    async def test_get_after_sale_normal_whitelists_fields(self) -> None:
        self.backend.respond(
            f"/api/orders/{ORDER_NO}/after-sale", after_sale_payload()
        )

        result, payload = await self.execute("get_after_sale", {"orderNo": ORDER_NO})

        self.assertTrue(result.ok)
        self.assertEqual([f"/api/orders/{ORDER_NO}/after-sale"], [c["path"] for c in self.backend.calls])
        self.assertEqual(TOKEN, self.backend.calls[0]["token"])
        self.assert_all_gets_use_token()

        after_sale = payload["afterSale"]
        self.assertTrue(set(after_sale) <= AFTER_SALE_KEYS)
        self.assertEqual(ORDER_NO, after_sale["orderNo"])
        self.assertEqual(70, after_sale["orderStatus"])

        refund = after_sale["refund"]
        self.assertIsInstance(refund, dict)
        self.assertTrue(set(refund) <= REFUND_KEYS)
        self.assertEqual(2, refund["status"])
        self.assertEqual("退款失败", refund["statusText"])
        self.assertEqual(100.0, refund["amount"])
        self.assertEqual("2026-11-02 10:30", refund["createdAt"])
        self.assertIsNone(refund["refundedAt"])

        # 用户原因只保留枚举 code，不保留自由文本
        user_reason = after_sale.get("userReason")
        if user_reason is not None:
            self.assertTrue(set(user_reason) <= {"code"})
            self.assertEqual("QUALITY", user_reason.get("code"))

        timeline = after_sale["timeline"]
        self.assertEqual(
            ["PAID", "REFUND_APPLIED", "REFUND_FAILED"],
            [item["key"] for item in timeline],
        )
        for item in timeline:
            self.assertTrue(set(item) <= TIMELINE_KEYS)
            self.assertNotIn("text", item)
        self.assertEqual("2026-11-02 10:01", timeline[0]["time"])
        self.assertEqual("2026-11-02 10:30", timeline[1]["time"])
        self.assertIsNone(timeline[2]["time"])

        self.assert_no_secret(result)

    async def test_get_after_sale_refund_null_is_allowed(self) -> None:
        raw = after_sale_payload(
            orderStatus=20,
            refund=None,
            userReason=None,
            timeline=[
                {
                    "key": "PAID",
                    "text": "订单已支付",
                    "time": "2026-11-02T10:01:00",
                }
            ],
        )
        self.backend.respond(f"/api/orders/{ORDER_NO}/after-sale", raw)

        result, payload = await self.execute("get_after_sale", {"orderNo": ORDER_NO})

        self.assertTrue(result.ok)
        after_sale = payload["afterSale"]
        self.assertIsNone(after_sale["refund"])
        self.assertEqual(20, after_sale["orderStatus"])
        self.assertEqual(["PAID"], [item["key"] for item in after_sale["timeline"]])
        self.assert_no_secret(result)

    async def test_get_after_sale_refund_done_keeps_refunded_time(self) -> None:
        raw = after_sale_payload(
            orderStatus=80,
            refund={
                "id": SECRET_ID,
                "status": 1,
                "reason": "用户原因",
                "amount": 66.5,
                "createdAt": "2026-11-02T10:30:00",
                "refundedAt": "2026-11-02T11:45:00",
                "lastError": SECRET_LAST_ERROR,
            },
        )
        self.backend.respond(f"/api/orders/{ORDER_NO}/after-sale", raw)

        result, payload = await self.execute("get_after_sale", {"orderNo": ORDER_NO})

        self.assertTrue(result.ok)
        refund = payload["afterSale"]["refund"]
        self.assertEqual("已退款", refund["statusText"])
        self.assertEqual(66.5, refund["amount"])
        self.assertEqual("2026-11-02 10:30", refund["createdAt"])
        self.assertEqual("2026-11-02 11:45", refund["refundedAt"])
        self.assert_no_secret(result)

    async def test_get_after_sale_all_refund_status_texts(self) -> None:
        expected = {
            0: "待退款",
            1: "已退款",
            2: "退款失败",
            3: "退款中",
            4: "需人工",
            5: "已人工处理",
        }
        for status, text in expected.items():
            with self.subTest(status=status):
                self.backend.calls.clear()
                raw = after_sale_payload(
                    refund={
                        "status": status,
                        "amount": 10.0,
                        "createdAt": "2026-11-02T10:30:00",
                        "refundedAt": None,
                    }
                )
                self.backend.respond(f"/api/orders/{ORDER_NO}/after-sale", raw)
                result, payload = await self.execute(
                    "get_after_sale", {"orderNo": ORDER_NO}
                )
                self.assertTrue(result.ok)
                refund = payload["afterSale"]["refund"]
                self.assertEqual(status, refund["status"])
                self.assertEqual(text, refund["statusText"])

    async def test_get_after_sale_unknown_or_missing_status_does_not_crash(self) -> None:
        raw = after_sale_payload(
            refund={
                "status": 99,
                "amount": None,
                "createdAt": None,
                "refundedAt": None,
            },
            timeline=[],
        )
        self.backend.respond(f"/api/orders/{ORDER_NO}/after-sale", raw)

        result, payload = await self.execute("get_after_sale", {"orderNo": ORDER_NO})

        self.assertTrue(result.ok)
        refund = payload["afterSale"]["refund"]
        self.assertEqual(99, refund["status"])
        self.assertTrue(refund["statusText"])
        self.assertIsNone(refund["amount"])
        self.assertEqual([], payload["afterSale"]["timeline"])

    async def test_get_after_sale_invalid_time_is_dropped_not_raw(self) -> None:
        raw = after_sale_payload(
            refund={
                "id": SECRET_ID,
                "status": 3,
                "amount": 10.0,
                "createdAt": "not-a-time",
                "refundedAt": "also-bad",
                "lastError": SECRET_LAST_ERROR,
            }
        )
        self.backend.respond(f"/api/orders/{ORDER_NO}/after-sale", raw)

        result, payload = await self.execute("get_after_sale", {"orderNo": ORDER_NO})

        self.assertTrue(result.ok)
        refund = payload["afterSale"]["refund"]
        self.assertIsNone(refund["createdAt"])
        self.assertIsNone(refund["refundedAt"])
        self.assertNotIn("not-a-time", result.model_text)
        self.assert_not_in_secret(result)

    async def test_get_after_sale_order_no_mismatch_is_rejected(self) -> None:
        self.backend.respond(
            f"/api/orders/{ORDER_NO}/after-sale",
            after_sale_payload(orderNo="OTHER-ORDER"),
        )

        result, payload = await self.execute("get_after_sale", {"orderNo": ORDER_NO})

        self.assertFalse(result.ok)
        self.assertNotIn("afterSale", payload)
        self.assertIn("error", payload)
        self.assertNotIn("OTHER-ORDER", result.model_text)
        self.assert_no_secret(result)

    async def test_get_after_sale_missing_order_no_in_response_is_rejected(self) -> None:
        raw = after_sale_payload()
        raw.pop("orderNo")
        self.backend.respond(f"/api/orders/{ORDER_NO}/after-sale", raw)

        result, payload = await self.execute("get_after_sale", {"orderNo": ORDER_NO})

        self.assertFalse(result.ok)
        self.assertNotIn("afterSale", payload)
        self.assertIn("error", payload)

    async def test_get_after_sale_backend_error_returns_failure(self) -> None:
        self.backend.fail(f"/api/orders/{ORDER_NO}/after-sale", "订单不存在")

        result, payload = await self.execute("get_after_sale", {"orderNo": ORDER_NO})

        self.assertFalse(result.ok)
        self.assertEqual("backend_error", payload["error"])
        self.assertEqual([f"/api/orders/{ORDER_NO}/after-sale"], [c["path"] for c in self.backend.calls])

    async def test_get_after_sale_non_dict_response_returns_failure(self) -> None:
        self.backend.respond(f"/api/orders/{ORDER_NO}/after-sale", ["bad"])

        result, payload = await self.execute("get_after_sale", {"orderNo": ORDER_NO})

        self.assertFalse(result.ok)
        self.assertIn("error", payload)

    async def test_get_after_sale_rejects_malformed_order_no_without_calling_backend(self) -> None:
        self.backend.respond(
            f"/api/orders/{ORDER_NO}/after-sale", after_sale_payload()
        )
        bad_values = [
            None,
            "",
            "   ",
            "../orders",
            "A/B",
            "A B",
            "订单123",
            "A" * 33,
            "ORD?x=1",
            "ORD#x",
            "ORD\n",
            123,
            ["ORD"],
        ]
        for bad in bad_values:
            with self.subTest(orderNo=bad):
                self.backend.calls.clear()
                args = {} if bad is None else {"orderNo": bad}
                result, payload = await self.execute("get_after_sale", args)
                self.assertFalse(result.ok)
                self.assertEqual("invalid_argument", payload["error"])
                self.assertEqual([], self.backend.calls)

    async def test_get_after_sale_accepts_boundary_valid_order_no(self) -> None:
        for order_no in ("A", "A" * 32, "ABC_123-xyz", "1234567890"):
            with self.subTest(orderNo=order_no):
                self.backend.calls.clear()
                self.backend.respond(
                    f"/api/orders/{order_no}/after-sale",
                    after_sale_payload(orderNo=order_no),
                )
                result, payload = await self.execute(
                    "get_after_sale", {"orderNo": order_no}
                )
                self.assertTrue(result.ok)
                self.assertEqual(
                    [f"/api/orders/{order_no}/after-sale"],
                    [c["path"] for c in self.backend.calls],
                )
                self.assertEqual(order_no, payload["afterSale"]["orderNo"])

    async def test_get_after_sale_rejects_user_id_and_never_writes(self) -> None:
        self.backend.respond(
            f"/api/orders/{ORDER_NO}/after-sale", after_sale_payload()
        )
        for extra in ({"userId": 1}, {"user_id": 1}):
            with self.subTest(extra=extra):
                result, payload = await self.execute(
                    "get_after_sale", {"orderNo": ORDER_NO, **extra}
                )
                self.assertFalse(result.ok)
                self.assertEqual("invalid_argument", payload["error"])
                self.assertEqual([], self.backend.calls)

        result, _ = await self.execute("get_after_sale", {"orderNo": ORDER_NO})
        self.assertTrue(result.ok)
        self.assertEqual(
            [f"/api/orders/{ORDER_NO}/after-sale"],
            [c["path"] for c in self.backend.calls],
        )
        self.assert_all_gets_use_token()

    def assert_not_in_secret(self, result: ToolResult) -> None:
        self.assertNotIn(SECRET_LAST_ERROR, result.model_text)
        self.assertNotIn(SECRET_TIMELINE_TEXT, result.model_text)
        self.assertNotIn(SECRET_USER_TEXT, result.model_text)
        self.assertNotIn(SECRET_REFUND_REASON, result.model_text)
        self.assertNotIn(SECRET_COUPON, result.model_text)
        self.assertNotIn(str(SECRET_ID), result.model_text)

    async def test_get_order_trims_leading_and_trailing_spaces(self) -> None:
        self.backend.respond(f"/api/orders/{ORDER_NO}", order_payload())

        result, payload = await self.execute(
            "get_order", {"orderNo": f"  {ORDER_NO}  "}
        )

        self.assertTrue(result.ok)
        self.assertEqual(ORDER_NO, payload["order"]["orderNo"])
        self.assertEqual(
            [f"/api/orders/{ORDER_NO}"],
            [c["path"] for c in self.backend.calls],
        )
        self.assert_all_gets_use_token()

    async def test_get_order_preview_hanging_respects_context_deadline(self) -> None:
        class SlowPreviewBackend(FakeBackend):
            async def get(
                self,
                path: str,
                token: str,
                params: dict[str, Any] | None = None,
                *,
                quiet: bool = False,
            ) -> Any:
                if path.endswith("/refund-preview"):
                    self.calls.append(
                        {
                            "method": "GET",
                            "path": path,
                            "token": token,
                            "params": params,
                        }
                    )
                    await asyncio.sleep(1)
                    return preview_payload()
                return await super().get(path, token, params, quiet=quiet)

        backend = SlowPreviewBackend()
        backend.respond(f"/api/orders/{ORDER_NO}", order_payload())
        registry = ToolRegistry(build_readonly_tools(backend))
        tool = registry.find("get_order")
        self.assertIsNotNone(tool)
        context = types.SimpleNamespace(
            user_id=USER_ID,
            conversation_id=CONVERSATION_ID,
            trace_id=TRACE_ID,
            token=TOKEN,
            deadline=asyncio.get_running_loop().time() + 0.2,
        )

        result = await asyncio.wait_for(
            tool.execute(
                {"orderNo": ORDER_NO, "includeRefundPreview": True},
                context,
            ),
            timeout=0.5,
        )
        payload = json.loads(result.model_text)

        self.assertTrue(result.ok, "preview timeout must not discard the order")
        self.assertEqual(ORDER_NO, payload["order"]["orderNo"])
        preview = payload["refundPreview"]
        self.assertIsNotNone(preview, "must expose unknown eligibility explicitly")
        self.assertIsNone(preview["eligible"], "timed-out preview must be unknown")
        self.assertEqual(ORDER_NO, preview["orderNo"])
        self.assertEqual(
            [
                f"/api/orders/{ORDER_NO}",
                f"/api/orders/{ORDER_NO}/refund-preview",
            ],
            [c["path"] for c in backend.calls],
        )


if __name__ == "__main__":
    unittest.main()
