from __future__ import annotations

import asyncio
import json
import logging
import math
import re
import uuid
from datetime import datetime, timedelta
from decimal import Decimal, InvalidOperation
from typing import Any

from .backend import BackendClient, BackendError
from .config import Settings
from .db import Database
from .errors import AgentError
from .limiter import ActionConfirmLimiter
from .tools.cards import quote_card
from .trace import trace_id_var

logger = logging.getLogger(__name__)

ACTION_CREATE_ORDER = "CREATE_ORDER"
ACTION_APPLY_REFUND = "APPLY_REFUND"
ACTION_TYPES = (ACTION_CREATE_ORDER, ACTION_APPLY_REFUND)

REFUND_REASONS = ("NOT_WANT", "PLAN_CHANGED", "WRONG_PURCHASE", "OTHER")
REFUND_DEFAULT_REASON = "OTHER"
REFUND_STATUSES = frozenset(range(6))
UNKNOWN_REFUND_RESULT = "退款结果未知，请到订单页查看售后进度"

_ORDER_NO_PATTERN = re.compile(r"^[A-Za-z0-9_-]{1,32}$")

STATUS_PENDING = "PENDING"
STATUS_CONFIRMING = "CONFIRMING"
STATUS_EXECUTED = "EXECUTED"
STATUS_FAILED = "FAILED"
STATUS_EXPIRED = "EXPIRED"
STATUS_CANCELLED = "CANCELLED"

# 认领后超过这个时间还没有结果，视为上一次确认已经崩溃，允许重新认领。
CONFIRMING_STALE_SECONDS = 60

_ACTION_COLUMNS = (
    "id, conversation_id, user_id, action_type, payload_json, quote_json, "
    "summary_json, status, expires_at, result_json, error_message, trace_id, "
    "created_at, updated_at, executed_at, "
    "(expires_at <= NOW()) AS is_expired, "
    "(status = 'CONFIRMING' AND updated_at < DATE_SUB(NOW(), INTERVAL "
    f"{CONFIRMING_STALE_SECONDS} SECOND)) AS is_stale"
)


class PrepareRejected(Exception):
    """prepare 阶段的业务拒绝：库存不足、券不可用等，不创建动作。"""

    def __init__(self, message: str, code: str = "prepare_rejected") -> None:
        super().__init__(message)
        self.message = message
        self.code = code


class ActionService:
    """待确认动作的落库与状态机。

    HTTP 调用（quote / create）绝不能包在数据库事务里：每次状态迁移都是一条
    独立的条件 UPDATE，事务只包住单条语句，避免慢请求长期占着行锁。
    """

    def __init__(
        self,
        settings: Settings,
        database: Database,
        backend: BackendClient,
        limiter: ActionConfirmLimiter,
    ) -> None:
        self._settings = settings
        self._database = database
        self._backend = backend
        self._limiter = limiter

    # ---------- prepare ----------

    async def prepare(
        self,
        *,
        user_id: int,
        conversation_id: int,
        trace_id: str,
        token: str,
        product_id: int,
        quantity: int,
        user_coupon_id: int | None,
    ) -> dict[str, Any]:
        payload = {
            "productId": product_id,
            "quantity": quantity,
            "userCouponId": user_coupon_id,
        }
        # 同一会话 + 同一参数的未过期 PENDING 直接复用，避免模型重复调用生成多张确认卡。
        # 先查复用再报价：确认时反正会重新报价，这里不必为一张已有卡片再打一次 Java。
        existing = await asyncio.to_thread(
            self._find_pending,
            conversation_id,
            user_id,
            ACTION_CREATE_ORDER,
            payload,
        )
        if existing is not None:
            logger.info(
                "Agent action reused action_id=%s user_id=%s conversation_id=%s",
                existing["id"],
                user_id,
                conversation_id,
            )
            return self._view(existing)

        quote = await self._quote(token, product_id, quantity, user_coupon_id)
        if not quote["inStock"]:
            raise PrepareRejected("库存不足，暂时无法准备下单", "out_of_stock")
        if user_coupon_id is not None and not quote["couponApplied"]:
            # 不允许悄悄去券：用户选了券就必须明确告诉他这张券不能用
            raise PrepareRejected(
                "这张券不适用于该套餐，请换一张或不使用券", "coupon_not_applicable"
            )

        expires_at = (datetime.now() + timedelta(
            seconds=self._settings.action_ttl_seconds
        )).replace(microsecond=0)
        summary = {
            "merchantName": quote["merchantName"],
            "productTitle": quote["productTitle"],
            "quantity": quote["quantity"],
            "originalAmount": quote["originalAmount"],
            "discountAmount": quote["discountAmount"],
            "payAmount": quote["payAmount"],
            "expiresAt": _iso(expires_at),
        }
        action_id = str(uuid.uuid4())
        row = await asyncio.to_thread(
            self._insert,
            action_id,
            conversation_id,
            user_id,
            ACTION_CREATE_ORDER,
            payload,
            quote,
            summary,
            expires_at,
            trace_id,
        )
        logger.info(
            "Agent action prepared action_id=%s user_id=%s conversation_id=%s "
            "product_id=%s quantity=%s expires_at=%s",
            action_id,
            user_id,
            conversation_id,
            product_id,
            quantity,
            summary["expiresAt"],
        )
        return self._view(row)

    async def prepare_refund(
        self,
        *,
        user_id: int,
        conversation_id: int,
        trace_id: str,
        token: str,
        order_no: str,
        reason_code: str = REFUND_DEFAULT_REASON,
    ) -> dict[str, Any]:
        if not isinstance(order_no, str):
            raise PrepareRejected("订单号格式不正确", "invalid_order_no")
        order_no = order_no.strip()
        if not _ORDER_NO_PATTERN.fullmatch(order_no):
            raise PrepareRejected("订单号格式不正确", "invalid_order_no")
        if not isinstance(reason_code, str) or reason_code not in REFUND_REASONS:
            raise PrepareRejected("退款原因不正确", "invalid_reason")

        payload = {"orderNo": order_no, "reasonCode": reason_code}
        # 同一会话 + 同一退款参数直接复用待确认卡片，不再重复查询预览。
        existing = await asyncio.to_thread(
            self._find_pending,
            conversation_id,
            user_id,
            ACTION_APPLY_REFUND,
            payload,
        )
        if existing is not None:
            logger.info(
                "Agent refund action reused action_id=%s user_id=%s conversation_id=%s",
                existing["id"],
                user_id,
                conversation_id,
            )
            return self._view(existing)

        preview = await self._refund_preview(token, order_no)
        amount = preview["amount"]
        expires_at = (datetime.now() + timedelta(
            seconds=self._settings.action_ttl_seconds
        )).replace(microsecond=0)
        summary = {
            "orderNo": order_no,
            "amount": amount,
            "reasonCode": reason_code,
            "expiresAt": _iso(expires_at),
        }
        snapshot = {"orderNo": order_no, "amount": amount, "eligible": True}
        action_id = str(uuid.uuid4())
        row = await asyncio.to_thread(
            self._insert,
            action_id,
            conversation_id,
            user_id,
            ACTION_APPLY_REFUND,
            payload,
            snapshot,
            summary,
            expires_at,
            trace_id,
        )
        logger.info(
            "Agent refund action prepared action_id=%s user_id=%s conversation_id=%s "
            "order_no=%s reason_code=%s expires_at=%s",
            action_id,
            user_id,
            conversation_id,
            order_no,
            reason_code,
            summary["expiresAt"],
        )
        return self._view(row)

    # ---------- confirm ----------

    async def confirm(
        self, user_id: int, action_id: str, token: str
    ) -> dict[str, Any]:
        await self._limiter.acquire(user_id)
        started_at = asyncio.get_running_loop().time()
        row = await asyncio.to_thread(self._load_owned, user_id, action_id)
        if row is None:
            raise AgentError.not_found("操作不存在")

        status = row["status"]
        action_type = row["action_type"]
        if action_type not in ACTION_TYPES:
            raise AgentError.conflict("不支持的操作类型")
        if status == STATUS_EXECUTED:
            return self._executed_result(row)
        if status == STATUS_CANCELLED:
            raise AgentError.conflict("该操作已取消，请重新发起")
        if status == STATUS_EXPIRED:
            if action_type == ACTION_CREATE_ORDER:
                # 旧版本可能在 create 在途时把动作误标成 EXPIRED；先按 requestId 找回订单
                recovered = await self._recover_expired(row, token)
                if recovered is not None:
                    return recovered
            raise AgentError.gone("操作已过期，请重新发起")
        if status == STATUS_CONFIRMING:
            if not _is_stale(row):
                # 即使 TTL 已到，也不能在 create 可能已发出时把动作标成 EXPIRED；
                # 这里返回 409，让在途请求先把订单结果写回。
                raise AgentError.conflict("操作正在处理中，请稍后查看")
            if action_type == ACTION_APPLY_REFUND:
                # 退款 POST 可能已经发出：陈旧 CONFIRMING 绝不能重新认领再 POST。
                if _is_expired(row):
                    await asyncio.to_thread(
                        self._mark_expired_stale, action_id, user_id
                    )
                    raise AgentError.gone("操作已过期，请重新发起")
                payload = _json_object(row["payload_json"])
                snapshot = _json_object(row["quote_json"])
                order_no = payload.get("orderNo")
                expected_amount = _valid_amount(snapshot.get("amount"))
                if (
                    isinstance(order_no, str)
                    and _ORDER_NO_PATTERN.fullmatch(order_no)
                    and snapshot.get("orderNo") == order_no
                    and expected_amount is not None
                ):
                    recovered = await self._recover_refund_action(
                        row,
                        order_no,
                        expected_amount,
                        token,
                        "stale_confirming",
                    )
                    if recovered is not None:
                        return recovered
                await asyncio.to_thread(
                    self._fail_stale_refund_confirming, action_id, user_id
                )
                raise AgentError.conflict(UNKNOWN_REFUND_RESULT)
            if _is_expired(row):
                recovered = await self._recover_expired(row, token)
                if recovered is not None:
                    return recovered
                await asyncio.to_thread(
                    self._mark_expired_stale, action_id, user_id
                )
                raise AgentError.gone("操作已过期，请重新发起")
        elif action_type == ACTION_APPLY_REFUND and status == STATUS_FAILED:
            # 退款 FAILED 不再认领重试，避免结果未知时重复 POST。
            if _is_expired(row):
                await asyncio.to_thread(self._mark_expired, action_id, user_id)
                raise AgentError.gone("操作已过期，请重新发起")
            message = _safe_error(row.get("error_message"), UNKNOWN_REFUND_RESULT)
            raise AgentError.conflict(message)
        elif _is_expired(row):
            await asyncio.to_thread(self._mark_expired, action_id, user_id)
            raise AgentError.gone("操作已过期，请重新发起")

        claimed = await asyncio.to_thread(self._claim, user_id, action_id)
        if not claimed:
            # 认领失败说明状态在读取之后被并发改了，按当前状态重新给出结果
            resolved = await asyncio.to_thread(
                self._resolve_claim_conflict, user_id, action_id
            )
            if resolved is not None:
                return resolved
            raise AgentError.conflict("操作状态已变化，请刷新后重试")

        row = await asyncio.to_thread(self._load_owned, user_id, action_id)
        if row is None:
            raise AgentError.not_found("操作不存在")
        return await self._execute(row, token, started_at)

    async def _execute(
        self, row: dict[str, Any], token: str, started_at: float
    ) -> dict[str, Any]:
        action_type = row["action_type"]
        if action_type == ACTION_CREATE_ORDER:
            return await self._execute_order(row, token, started_at)
        if action_type == ACTION_APPLY_REFUND:
            return await self._execute_refund(row, token, started_at)
        await asyncio.to_thread(self._fail, row["id"], "不支持的操作类型")
        raise AgentError.conflict("不支持的操作类型")

    async def _execute_order(
        self, row: dict[str, Any], token: str, started_at: float
    ) -> dict[str, Any]:
        action_id = row["id"]
        payload = _json_object(row["payload_json"])
        snapshot = _json_object(row["quote_json"])
        product_id = _as_int(payload.get("productId"))
        quantity = _as_int(payload.get("quantity")) or 1
        coupon_id = _as_int(payload.get("userCouponId"))
        if product_id is None or product_id <= 0:
            await asyncio.to_thread(self._fail, action_id, "动作参数不完整，请重新发起")
            raise AgentError.conflict("动作参数不完整，请重新发起")

        # 1) 用当前 token 重新报价；快照只用于对比，不直接拿来下单
        try:
            quote = await self._quote(token, product_id, quantity, coupon_id)
        except BackendError:
            recovered = await self._recover_if_created(
                row, payload, snapshot, token, "reprice_failed"
            )
            if recovered is not None:
                return recovered
            await asyncio.to_thread(self._fail, action_id, "报价服务暂时不可用")
            logger.warning("Agent action reprice failed action_id=%s", action_id)
            raise AgentError.conflict("暂时无法确认，请稍后重试") from None

        changed = _snapshot_changed(payload, snapshot, quote)
        if changed is not None:
            # 上次 create 可能已落库但响应丢失；先按 requestId 找回，避免重复下单
            recovered = await self._recover_if_created(
                row, payload, snapshot, token, "snapshot_changed"
            )
            if recovered is not None:
                return recovered
            await asyncio.to_thread(self._fail, action_id, changed)
            logger.info(
                "Agent action snapshot changed action_id=%s reason=%s", action_id, changed
            )
            raise AgentError.conflict("价格/库存/券已变化，请重新确认")

        # 2) 下单：requestId 固定用 actionId，超时/重试都由 Java 幂等拿回同一张单
        body: dict[str, Any] = {
            "productId": product_id,
            "quantity": quantity,
            "requestId": action_id,
        }
        if coupon_id is not None:
            body["userCouponId"] = coupon_id
        # 把用户确认时看到的金额一并传给 Java：由它在扣库存的同一事务里校验，
        # 堵住“Agent 报价后、Java 重新计价前商品改价”的窗口。
        for field, api_name in (
            ("originalAmount", "expectedOriginalAmount"),
            ("discountAmount", "expectedDiscountAmount"),
            ("payAmount", "expectedPayAmount"),
        ):
            value = snapshot.get(field)
            if isinstance(value, (int, float)) and not isinstance(value, bool):
                body[api_name] = value
        try:
            order = await self._backend.post("/api/orders", token, body)
        except BackendError as exc:
            # 超时/连接断开时订单可能已经落库，先按 requestId 找回再决定 FAILED
            recovered = await self._recover_if_created(
                row, payload, snapshot, token, "create_error"
            )
            if recovered is not None:
                return recovered
            message = _safe_error(exc.message)
            await asyncio.to_thread(self._fail, action_id, message)
            logger.warning(
                "Agent action create failed action_id=%s user_id=%s message=%s",
                action_id,
                row["user_id"],
                message,
            )
            if "价格" in message or "优惠" in message:
                # Java 的 expected* 校验拒绝了改价；和快照对比保持同一句用户提示
                raise AgentError.conflict("价格/库存/券已变化，请重新确认") from None
            raise AgentError.conflict("下单暂时失败，请稍后再次确认重试") from None

        order_no = order.get("orderNo") if isinstance(order, dict) else None
        if not isinstance(order_no, str) or not order_no:
            await asyncio.to_thread(self._fail, action_id, "下单结果缺少订单号")
            logger.warning("Agent action create returned no order_no action_id=%s", action_id)
            raise AgentError.conflict("下单结果异常，请稍后再次确认重试")

        pay_url = f"/pay/{order_no}"
        result = {"orderNo": order_no, "payUrl": pay_url}
        await asyncio.to_thread(self._mark_executed, action_id, result)
        elapsed_ms = int(
            (asyncio.get_running_loop().time() - started_at) * 1000
        )
        logger.info(
            "Agent action executed action_id=%s user_id=%s order_no=%s elapsed_ms=%d",
            action_id,
            row["user_id"],
            order_no,
            elapsed_ms,
        )
        return {
            "actionId": action_id,
            "status": STATUS_EXECUTED,
            "orderNo": order_no,
            "payUrl": pay_url,
        }

    async def _execute_refund(
        self, row: dict[str, Any], token: str, started_at: float
    ) -> dict[str, Any]:
        action_id = row["id"]
        payload = _json_object(row["payload_json"])
        snapshot = _json_object(row["quote_json"])
        order_no = payload.get("orderNo")
        reason_code = payload.get("reasonCode")
        expected_amount = _valid_amount(snapshot.get("amount"))
        if (
            not isinstance(order_no, str)
            or not _ORDER_NO_PATTERN.fullmatch(order_no)
            or not isinstance(reason_code, str)
            or reason_code not in REFUND_REASONS
            or snapshot.get("orderNo") != order_no
            or expected_amount is None
        ):
            await asyncio.to_thread(
                self._fail, action_id, "退款动作参数不完整，请重新发起"
            )
            raise AgentError.conflict("退款动作参数不完整，请重新发起")

        # 1) 确认前必须重新查询预览：资格、订单号、金额任一变化都不允许 POST。
        try:
            preview = await self._refund_preview(token, order_no)
        except BackendError:
            await asyncio.to_thread(
                self._fail, action_id, "退款预览服务暂时不可用，请重新发起"
            )
            logger.warning("Agent refund preview failed action_id=%s", action_id)
            raise AgentError.conflict("暂时无法确认退款，请重新发起") from None
        except PrepareRejected as exc:
            await asyncio.to_thread(self._fail, action_id, exc.message)
            logger.info(
                "Agent refund preview changed action_id=%s reason=%s",
                action_id,
                exc.code,
            )
            raise AgentError.conflict("退款条件已变化，请重新发起") from None
        if (
            preview.get("orderNo") != order_no
            or preview.get("eligible") is not True
            or _money(preview.get("amount")) != _money(expected_amount)
        ):
            await asyncio.to_thread(
                self._fail, action_id, "退款条件或金额已变化，请重新发起"
            )
            logger.info("Agent refund preview mismatch action_id=%s", action_id)
            raise AgentError.conflict("退款条件或金额已变化，请重新发起")

        # 2) 只提交 reasonCode；金额与用户身份都由 Java 从 token/订单决定。
        try:
            raw_refund = await self._backend.post(
                f"/api/orders/{order_no}/refund",
                token,
                {"reasonCode": reason_code},
            )
        except BackendError as exc:
            recovered = await self._recover_refund_action(
                row, order_no, expected_amount, token, "refund_post_error"
            )
            if recovered is not None:
                return recovered
            await asyncio.to_thread(
                self._fail, action_id, UNKNOWN_REFUND_RESULT
            )
            logger.warning(
                "Agent refund result unknown action_id=%s user_id=%s reason=%s",
                action_id,
                row["user_id"],
                _safe_error(exc.message, "backend_error"),
            )
            raise AgentError.conflict(UNKNOWN_REFUND_RESULT) from None

        refund_status = _refund_snapshot_status(
            raw_refund, order_no, expected_amount
        )
        if refund_status is None:
            recovered = await self._recover_refund_action(
                row, order_no, expected_amount, token, "refund_snapshot_abnormal"
            )
            if recovered is not None:
                return recovered
            await asyncio.to_thread(
                self._fail, action_id, UNKNOWN_REFUND_RESULT
            )
            logger.warning("Agent refund snapshot invalid action_id=%s", action_id)
            raise AgentError.conflict(UNKNOWN_REFUND_RESULT)

        result = {
            "orderNo": order_no,
            "amount": expected_amount,
            "refundStatus": refund_status,
        }
        await asyncio.to_thread(self._mark_executed, action_id, result)
        elapsed_ms = int(
            (asyncio.get_running_loop().time() - started_at) * 1000
        )
        logger.info(
            "Agent refund action executed action_id=%s user_id=%s order_no=%s "
            "refund_status=%s elapsed_ms=%d",
            action_id,
            row["user_id"],
            order_no,
            refund_status,
            elapsed_ms,
        )
        return {
            "actionId": action_id,
            "status": STATUS_EXECUTED,
            "orderNo": order_no,
            "amount": expected_amount,
            "refundStatus": refund_status,
        }

    # ---------- cancel / get ----------

    async def cancel(self, user_id: int, action_id: str) -> dict[str, Any]:
        row = await asyncio.to_thread(self._load_owned, user_id, action_id)
        if row is None:
            raise AgentError.not_found("操作不存在")
        if row["action_type"] not in ACTION_TYPES:
            raise AgentError.conflict("不支持的操作类型")
        if row["status"] == STATUS_CANCELLED:
            return self._cancel_result(row)
        if row["status"] == STATUS_EXECUTED:
            raise AgentError.conflict(
                "退款申请已提交，不能取消"
                if row["action_type"] == ACTION_APPLY_REFUND
                else "订单已创建，不能取消"
            )
        if row["status"] == STATUS_CONFIRMING:
            # 可能已有 create 在途，不能取消，也不能标 EXPIRED
            raise AgentError.conflict("操作正在处理中，请稍后查看")
        if _is_expired(row):
            await asyncio.to_thread(self._mark_expired, action_id, user_id)
            raise AgentError.gone("操作已过期，请重新发起")
        if (
            row["action_type"] == ACTION_APPLY_REFUND
            and row["status"] == STATUS_FAILED
        ):
            raise AgentError.conflict(
                _safe_error(row.get("error_message"), UNKNOWN_REFUND_RESULT)
            )

        cancelled = await asyncio.to_thread(self._cancel_pending, user_id, action_id)
        if not cancelled:
            row = await asyncio.to_thread(self._load_owned, user_id, action_id)
            if row is None:
                raise AgentError.not_found("操作不存在")
            if row["status"] == STATUS_EXECUTED:
                raise AgentError.conflict(
                    "退款申请已提交，不能取消"
                    if row["action_type"] == ACTION_APPLY_REFUND
                    else "订单已创建，不能取消"
                )
            if row["status"] == STATUS_CONFIRMING:
                raise AgentError.conflict("操作正在处理中，请稍后查看")
            if _is_expired(row):
                await asyncio.to_thread(self._mark_expired, action_id, user_id)
                raise AgentError.gone("操作已过期，请重新发起")
            if (
                row["action_type"] == ACTION_APPLY_REFUND
                and row["status"] == STATUS_FAILED
            ):
                raise AgentError.conflict(
                    _safe_error(row.get("error_message"), UNKNOWN_REFUND_RESULT)
                )
            raise AgentError.conflict("操作状态已变化，请刷新后重试")

        logger.info(
            "Agent action cancelled action_id=%s user_id=%s", action_id, user_id
        )
        return {"actionId": action_id, "status": STATUS_CANCELLED}

    async def get(self, user_id: int, action_id: str) -> dict[str, Any]:
        row = await asyncio.to_thread(self._load_owned, user_id, action_id)
        if row is None:
            raise AgentError.not_found("操作不存在")
        if row["action_type"] not in ACTION_TYPES:
            raise AgentError.conflict("不支持的操作类型")
        if row["status"] in (STATUS_PENDING, STATUS_FAILED) and _is_expired(row):
            await asyncio.to_thread(self._mark_expired, action_id, user_id)
            row = await asyncio.to_thread(self._load_owned, user_id, action_id)
        if row is None:
            raise AgentError.not_found("操作不存在")
        return self._view(row)

    # ---------- DB writes ----------

    def _find_pending(
        self,
        conversation_id: int,
        user_id: int,
        action_type: str,
        payload: dict[str, Any],
    ) -> dict[str, Any] | None:
        with self._database.connection() as conn:
            with conn.cursor() as cursor:
                cursor.execute(
                    f"SELECT {_ACTION_COLUMNS} FROM agent_pending_action "
                    "WHERE conversation_id = %s AND user_id = %s AND action_type = %s "
                    "AND status = 'PENDING' AND expires_at > NOW() "
                    "ORDER BY created_at DESC, id DESC LIMIT 10",
                    (conversation_id, user_id, action_type),
                )
                rows = list(cursor.fetchall())
        for row in rows:
            if _same_payload(
                action_type, _json_object(row["payload_json"]), payload
            ):
                return row
        return None

    def _insert(
        self,
        action_id: str,
        conversation_id: int,
        user_id: int,
        action_type: str,
        payload: dict[str, Any],
        quote: dict[str, Any],
        summary: dict[str, Any],
        expires_at: datetime,
        trace_id: str,
    ) -> dict[str, Any]:
        with self._database.connection() as conn:
            try:
                with conn.cursor() as cursor:
                    cursor.execute(
                        "INSERT INTO agent_pending_action "
                        "(id, conversation_id, user_id, action_type, payload_json, "
                        " quote_json, summary_json, status, expires_at, trace_id) "
                        "VALUES (%s, %s, %s, %s, %s, %s, %s, 'PENDING', %s, %s)",
                        (
                            action_id,
                            conversation_id,
                            user_id,
                            action_type,
                            _json_text(payload),
                            _json_text(quote),
                            _json_text(summary),
                            expires_at,
                            trace_id[:64],
                        ),
                    )
                conn.commit()
            except Exception:
                conn.rollback()
                raise
        row = self._load_owned(user_id, action_id)
        if row is None:
            raise AgentError.system("待确认动作创建失败")
        return row

    def _claim(self, user_id: int, action_id: str) -> bool:
        """条件更新认领；不能先查后改，否则并发确认可能各自认领。"""
        with self._database.connection() as conn:
            try:
                with conn.cursor() as cursor:
                    cursor.execute(
                        "UPDATE agent_pending_action "
                        "SET status = 'CONFIRMING', error_message = NULL, "
                        "trace_id = %s, updated_at = NOW() "
                        "WHERE id = %s AND user_id = %s AND expires_at > NOW() "
                        "AND ((action_type = 'CREATE_ORDER' AND ("
                        "status IN ('PENDING', 'FAILED') OR (status = 'CONFIRMING' "
                        "AND updated_at < DATE_SUB(NOW(), INTERVAL "
                        f"{CONFIRMING_STALE_SECONDS} SECOND)))) "
                        "OR (action_type = 'APPLY_REFUND' AND status = 'PENDING'))",
                        (trace_id_var.get()[:64], action_id, user_id),
                    )
                    claimed = cursor.rowcount == 1
                conn.commit()
                return claimed
            except Exception:
                conn.rollback()
                raise

    def _mark_executed(self, action_id: str, result: dict[str, Any]) -> None:
        with self._database.connection() as conn:
            try:
                with conn.cursor() as cursor:
                    cursor.execute(
                        "UPDATE agent_pending_action "
                        "SET status = 'EXECUTED', result_json = %s, error_message = NULL, "
                        "executed_at = NOW(), updated_at = NOW() "
                        # EXPIRED 是旧版本在 create 在途时误标的状态；订单已存在，必须纠正
                        "WHERE id = %s AND status IN ('CONFIRMING', 'EXPIRED')",
                        (_json_text(result), action_id),
                    )
                    affected = cursor.rowcount
                conn.commit()
            except Exception:
                conn.rollback()
                raise
        if affected != 1:
            # 订单已经创建；状态没抢到只影响展示，不能反过来丢掉订单号
            logger.warning(
                "Agent action executed but status update missed action_id=%s", action_id
            )

    def _fail(self, action_id: str, message: str) -> None:
        with self._database.connection() as conn:
            try:
                with conn.cursor() as cursor:
                    cursor.execute(
                        "UPDATE agent_pending_action "
                        "SET status = 'FAILED', error_message = %s, updated_at = NOW() "
                        "WHERE id = %s AND status = 'CONFIRMING'",
                        (_safe_error(message), action_id),
                    )
                conn.commit()
            except Exception:
                conn.rollback()
                raise

    def _mark_expired(self, action_id: str, user_id: int) -> None:
        """只过期 PENDING/FAILED；CONFIRMING 可能已有 create 在途，不能标 EXPIRED。"""
        with self._database.connection() as conn:
            try:
                with conn.cursor() as cursor:
                    cursor.execute(
                        "UPDATE agent_pending_action SET status = 'EXPIRED', updated_at = NOW() "
                        "WHERE id = %s AND user_id = %s AND result_json IS NULL "
                        "AND status IN ('PENDING', 'FAILED') "
                        "AND expires_at <= NOW()",
                        (action_id, user_id),
                    )
                conn.commit()
            except Exception:
                conn.rollback()
                raise

    def _mark_expired_stale(self, action_id: str, user_id: int) -> None:
        """超过认领租期仍停在 CONFIRMING 且已过期，才能按 EXPIRED 收尾。"""
        with self._database.connection() as conn:
            try:
                with conn.cursor() as cursor:
                    cursor.execute(
                        "UPDATE agent_pending_action SET status = 'EXPIRED', updated_at = NOW() "
                        "WHERE id = %s AND user_id = %s AND result_json IS NULL "
                        "AND status = 'CONFIRMING' AND expires_at <= NOW() "
                        "AND updated_at < DATE_SUB(NOW(), INTERVAL "
                        f"{CONFIRMING_STALE_SECONDS} SECOND)",
                        (action_id, user_id),
                    )
                conn.commit()
            except Exception:
                conn.rollback()
                raise

    def _fail_stale_refund_confirming(self, action_id: str, user_id: int) -> None:
        """陈旧 CONFIRMING 的退款动作只收尾为未知失败，绝不重新认领再 POST。"""
        with self._database.connection() as conn:
            try:
                with conn.cursor() as cursor:
                    cursor.execute(
                        "UPDATE agent_pending_action SET status = 'FAILED', "
                        "error_message = %s, updated_at = NOW() "
                        "WHERE id = %s AND user_id = %s AND action_type = 'APPLY_REFUND' "
                        "AND status = 'CONFIRMING' AND updated_at < DATE_SUB(NOW(), INTERVAL "
                        f"{CONFIRMING_STALE_SECONDS} SECOND)",
                        (_safe_error(UNKNOWN_REFUND_RESULT), action_id, user_id),
                    )
                conn.commit()
            except Exception:
                conn.rollback()
                raise

    def _cancel_pending(self, user_id: int, action_id: str) -> bool:
        with self._database.connection() as conn:
            try:
                with conn.cursor() as cursor:
                    cursor.execute(
                        "UPDATE agent_pending_action SET status = 'CANCELLED', "
                        "updated_at = NOW() WHERE id = %s AND user_id = %s "
                        "AND (status = 'PENDING' OR "
                        "(status = 'FAILED' AND action_type = 'CREATE_ORDER')) "
                        "AND expires_at > NOW()",
                        (action_id, user_id),
                    )
                    cancelled = cursor.rowcount == 1
                conn.commit()
                return cancelled
            except Exception:
                conn.rollback()
                raise

    # ---------- DB reads ----------

    def _load_owned(self, user_id: int, action_id: str) -> dict[str, Any] | None:
        with self._database.connection() as conn:
            with conn.cursor() as cursor:
                cursor.execute(
                    f"SELECT {_ACTION_COLUMNS} FROM agent_pending_action "
                    "WHERE id = %s AND user_id = %s",
                    (action_id, user_id),
                )
                return cursor.fetchone()

    # ---------- 状态映射 ----------

    def _resolve_claim_conflict(
        self, user_id: int, action_id: str
    ) -> dict[str, Any] | None:
        row = self._load_owned(user_id, action_id)
        if row is None:
            raise AgentError.not_found("操作不存在")
        if row["action_type"] not in ACTION_TYPES:
            raise AgentError.conflict("不支持的操作类型")
        if row["status"] == STATUS_EXECUTED:
            # 并发确认里另一方刚好完成，返回同一张订单
            return self._executed_result(row)
        if row["status"] == STATUS_CONFIRMING:
            # 在途请求可能已经发出 create；这里不能标 EXPIRED，交回客户端稍后重试
            raise AgentError.conflict("操作正在处理中，请稍后查看")
        if row["status"] == STATUS_FAILED and row["action_type"] == ACTION_APPLY_REFUND:
            if _is_expired(row):
                self._mark_expired(action_id, user_id)
                raise AgentError.gone("操作已过期，请重新发起")
            raise AgentError.conflict(
                _safe_error(row.get("error_message"), UNKNOWN_REFUND_RESULT)
            )
        if _is_expired(row):
            self._mark_expired(action_id, user_id)
            raise AgentError.gone("操作已过期，请重新发起")
        if row["status"] == STATUS_CANCELLED:
            raise AgentError.conflict("该操作已取消，请重新发起")
        raise AgentError.conflict("操作状态已变化，请刷新后重试")

    @staticmethod
    def _executed_result(row: dict[str, Any]) -> dict[str, Any]:
        result = _json_object(row["result_json"])
        action_type = row.get("action_type")
        if action_type == ACTION_APPLY_REFUND:
            order_no = result.get("orderNo")
            amount = _valid_amount(result.get("amount"))
            refund_status = _refund_status(result.get("refundStatus"))
            if (
                not isinstance(order_no, str)
                or not order_no
                or amount is None
                or refund_status is None
            ):
                raise AgentError.conflict(UNKNOWN_REFUND_RESULT)
            return {
                "actionId": row["id"],
                "status": STATUS_EXECUTED,
                "orderNo": order_no,
                "amount": amount,
                "refundStatus": refund_status,
            }
        if action_type != ACTION_CREATE_ORDER:
            raise AgentError.conflict("不支持的操作类型")
        order_no = result.get("orderNo")
        if not isinstance(order_no, str) or not order_no:
            raise AgentError.conflict("订单已创建，请到订单页查看")
        return {
            "actionId": row["id"],
            "status": STATUS_EXECUTED,
            "orderNo": order_no,
            "payUrl": result.get("payUrl") or f"/pay/{order_no}",
        }

    @staticmethod
    def _cancel_result(row: dict[str, Any]) -> dict[str, Any]:
        return {"actionId": row["id"], "status": STATUS_CANCELLED}

    @staticmethod
    def _view(row: dict[str, Any]) -> dict[str, Any]:
        """对 UI/API 的白名单视图：不返回 payload/quote 原文。"""
        status = row["status"]
        action_type = row["action_type"]
        if action_type not in ACTION_TYPES:
            raise AgentError.conflict("不支持的操作类型")
        result = _json_object(row["result_json"]) if status == STATUS_EXECUTED else {}
        summary = _json_object(row["summary_json"])
        view: dict[str, Any] = {
            "actionId": row["id"],
            "type": action_type,
            "status": status,
            "summary": summary,
            "expiresAt": _iso(row["expires_at"]),
            "createdAt": _iso(row["created_at"]),
            "executedAt": _iso(row["executed_at"]),
            "errorMessage": row["error_message"] if status == STATUS_FAILED else None,
        }
        if action_type == ACTION_APPLY_REFUND:
            if status == STATUS_EXECUTED:
                view["orderNo"] = result.get("orderNo")
                view["amount"] = result.get("amount")
                view["refundStatus"] = _refund_status(result.get("refundStatus"))
            else:
                view["orderNo"] = summary.get("orderNo")
                view["amount"] = summary.get("amount")
                view["refundStatus"] = None
            return view
        view["orderNo"] = result.get("orderNo")
        view["payUrl"] = result.get("payUrl")
        return view

    # ---------- quote ----------

    async def _quote(
        self,
        token: str,
        product_id: int,
        quantity: int,
        user_coupon_id: int | None,
    ) -> dict[str, Any]:
        body: dict[str, Any] = {"productId": product_id, "quantity": quantity}
        if user_coupon_id is not None:
            body["userCouponId"] = user_coupon_id
        data = await self._backend.post("/api/orders/quote", token, body)
        if not isinstance(data, dict):
            raise BackendError("后端返回异常")
        return quote_card(data)

    async def _refund_preview(
        self, token: str, order_no: str
    ) -> dict[str, Any]:
        data = await self._backend.get(
            f"/api/orders/{order_no}/refund-preview", token
        )
        if not isinstance(data, dict) or data.get("orderNo") != order_no:
            raise PrepareRejected("退款预览信息不匹配，请稍后重试", "invalid_preview")
        if data.get("eligible") is not True:
            reason = data.get("reason")
            message = (
                reason.strip()
                if isinstance(reason, str) and reason.strip()
                else "订单当前不符合退款条件"
            )
            raise PrepareRejected(message[:120], "refund_ineligible")
        amount = _valid_amount(data.get("amount"))
        if amount is None:
            raise PrepareRejected("退款金额异常，请稍后重试", "invalid_amount")
        return {"orderNo": order_no, "amount": amount, "eligible": True}

    async def _recover_refund_action(
        self,
        row: dict[str, Any],
        order_no: str,
        expected_amount: float,
        token: str,
        reason: str,
    ) -> dict[str, Any] | None:
        """退款 POST 响应丢失/异常时只读反查售后；没有证据就保持未知，绝不重发 POST。"""
        try:
            data = await self._backend.get(
                f"/api/orders/{order_no}/after-sale", token, quiet=True
            )
        except Exception as exc:  # noqa: BLE001 - 反查失败只能降级为结果未知
            logger.warning(
                "Agent refund after-sale lookup failed action_id=%s type=%s code=%s",
                row["id"],
                type(exc).__name__,
                getattr(exc, "code", None),
            )
            return None
        if not isinstance(data, dict) or data.get("orderNo") != order_no:
            return None
        refund = data.get("refund")
        if not isinstance(refund, dict):
            return None
        refund_status = _refund_status(refund.get("status"))
        amount = _valid_amount(refund.get("amount"))
        if refund_status is None or amount is None:
            return None
        if _money(amount) != _money(expected_amount):
            return None
        result = {
            "orderNo": order_no,
            "amount": expected_amount,
            "refundStatus": refund_status,
        }
        await asyncio.to_thread(self._mark_executed, row["id"], result)
        logger.info(
            "Agent refund action recovered action_id=%s user_id=%s order_no=%s "
            "refund_status=%s reason=%s",
            row["id"],
            row["user_id"],
            order_no,
            refund_status,
            reason,
        )
        return {
            "actionId": row["id"],
            "status": STATUS_EXECUTED,
            "orderNo": order_no,
            "amount": expected_amount,
            "refundStatus": refund_status,
        }

    async def _recover_if_created(
        self,
        row: dict[str, Any],
        payload: dict[str, Any],
        snapshot: dict[str, Any],
        token: str,
        reason: str,
    ) -> dict[str, Any] | None:
        """上次 create 已落库但响应丢失时，按 requestId 找回并标 EXECUTED。"""
        created = await self._find_created(token, row["id"])
        if created is None:
            return None
        if not _created_matches(payload, snapshot, created):
            logger.warning(
                "Agent action lookup mismatch action_id=%s reason=%s",
                row["id"],
                reason,
            )
            return None
        return await self._recover_executed(row, created, reason)

    async def _recover_expired(
        self, row: dict[str, Any], token: str
    ) -> dict[str, Any] | None:
        """EXPIRED 动作先按 requestId 找单；找到说明 create 其实已经成功。"""
        payload = _json_object(row["payload_json"])
        snapshot = _json_object(row["quote_json"])
        return await self._recover_if_created(
            row, payload, snapshot, token, "expired"
        )

    async def _find_created(
        self, token: str, action_id: str
    ) -> dict[str, Any] | None:
        try:
            data = await self._backend.get(
                f"/api/orders/by-request/{action_id}", token, quiet=True
            )
        except BackendError as exc:
            # 404 表示确实没有建单；其他错误只记录，交给上层按失败处理
            if exc.code != 404:
                logger.warning(
                    "Agent action lookup failed action_id=%s code=%s",
                    action_id,
                    exc.code,
                )
            return None
        return data if isinstance(data, dict) else None

    async def _recover_executed(
        self,
        row: dict[str, Any],
        created: dict[str, Any],
        reason: str,
    ) -> dict[str, Any] | None:
        order_no = created.get("orderNo")
        if not isinstance(order_no, str) or not order_no:
            logger.warning(
                "Agent action lookup returned no order_no action_id=%s", row["id"]
            )
            return None
        pay_url = f"/pay/{order_no}"
        await asyncio.to_thread(
            self._mark_executed, row["id"], {"orderNo": order_no, "payUrl": pay_url}
        )
        logger.info(
            "Agent action recovered action_id=%s user_id=%s order_no=%s reason=%s",
            row["id"],
            row["user_id"],
            order_no,
            reason,
        )
        return {
            "actionId": row["id"],
            "status": STATUS_EXECUTED,
            "orderNo": order_no,
            "payUrl": pay_url,
        }


def action_event(view: dict[str, Any]) -> dict[str, Any]:
    """SSE action_required 的唯一来源：由后端按动作记录生成，模型不能编造。"""
    if view.get("type") not in ACTION_TYPES:
        raise ValueError("不支持的操作类型")
    action_id = view["actionId"]
    return {
        "actionId": action_id,
        "type": view["type"],
        "summary": view["summary"],
        "expiresAt": view["expiresAt"],
        "confirmPath": f"/api/agent/actions/{action_id}/confirm",
        "cancelPath": f"/api/agent/actions/{action_id}/cancel",
    }


def _snapshot_changed(
    payload: dict[str, Any],
    snapshot: dict[str, Any],
    quote: dict[str, Any],
) -> str | None:
    if (
        quote.get("productId") != _as_int(payload.get("productId"))
        or quote.get("quantity") != _as_int(payload.get("quantity"))
    ):
        return "套餐或数量已变化"
    if not quote.get("inStock"):
        return "库存不足"
    if payload.get("userCouponId") is not None and not quote.get("couponApplied"):
        return "优惠券已失效"
    if _money(snapshot.get("payAmount")) != _money(quote.get("payAmount")):
        return "价格已变化"
    if _money(snapshot.get("originalAmount")) != _money(quote.get("originalAmount")):
        return "价格已变化"
    if _money(snapshot.get("discountAmount")) != _money(quote.get("discountAmount")):
        return "优惠已变化"
    return None


def _created_matches(
    payload: dict[str, Any],
    snapshot: dict[str, Any],
    created: dict[str, Any],
) -> bool:
    """找回的订单必须和 prepare 快照同商品、同数量、同金额，避免误绑别的订单。"""
    return (
        created.get("productId") == _as_int(payload.get("productId"))
        and created.get("quantity") == _as_int(payload.get("quantity"))
        and _money(created.get("originalAmount"))
        == _money(snapshot.get("originalAmount"))
        and _money(created.get("discountAmount"))
        == _money(snapshot.get("discountAmount"))
        and _money(created.get("payAmount")) == _money(snapshot.get("payAmount"))
    )


def _payload_key(payload: dict[str, Any]) -> tuple[int | None, int | None, int | None]:
    return (
        _as_int(payload.get("productId")),
        _as_int(payload.get("quantity")),
        _as_int(payload.get("userCouponId")),
    )


def _same_payload(
    action_type: str,
    left: dict[str, Any],
    right: dict[str, Any],
) -> bool:
    if action_type == ACTION_APPLY_REFUND:
        return (
            left.get("orderNo") == right.get("orderNo")
            and left.get("reasonCode") == right.get("reasonCode")
        )
    return _payload_key(left) == _payload_key(right)


def _valid_amount(value: Any) -> float | None:
    if isinstance(value, bool) or not isinstance(value, (int, float)):
        return None
    try:
        number = float(value)
    except (TypeError, ValueError):
        return None
    if not math.isfinite(number) or number <= 0:
        return None
    return round(number, 2)


def _refund_status(value: Any) -> int | None:
    if isinstance(value, bool) or not isinstance(value, int):
        return None
    return value if value in REFUND_STATUSES else None


def _refund_snapshot_status(
    raw: Any, order_no: str, expected_amount: float
) -> int | None:
    if not isinstance(raw, dict) or raw.get("orderNo") != order_no:
        return None
    refund_status = _refund_status(raw.get("status"))
    if refund_status is None:
        return None
    amount = _valid_amount(raw.get("amount"))
    if amount is None or _money(amount) != _money(expected_amount):
        return None
    return refund_status


def _money(value: Any) -> Decimal:
    if value is None:
        return Decimal("0.00")
    try:
        return Decimal(str(value)).quantize(Decimal("0.01"))
    except (InvalidOperation, ValueError):
        return Decimal("0.00")


def _is_expired(row: dict[str, Any]) -> bool:
    return bool(row.get("is_expired"))


def _is_stale(row: dict[str, Any]) -> bool:
    return bool(row.get("is_stale"))


def _json_text(value: Any) -> str:
    return json.dumps(value, ensure_ascii=False, separators=(",", ":"))


def _json_object(raw: Any) -> dict[str, Any]:
    if not raw:
        return {}
    try:
        data = json.loads(raw)
    except (TypeError, ValueError):
        return {}
    return data if isinstance(data, dict) else {}


def _as_int(value: Any) -> int | None:
    if value is None or isinstance(value, bool):
        return None
    try:
        return int(value)
    except (TypeError, ValueError):
        return None


def _iso(value: Any) -> str | None:
    if isinstance(value, datetime):
        return value.strftime("%Y-%m-%dT%H:%M:%S")
    return None


def _safe_error(message: str | None, default: str = "下单失败") -> str:
    text = (message or "").strip() or default
    return text[:255]
