from __future__ import annotations

import re
from typing import Any

from ..actions import (
    REFUND_DEFAULT_REASON,
    REFUND_REASONS,
    ActionService,
    PrepareRejected,
    action_event,
)
from ..backend import BackendError
from .base import (
    AgentTool,
    ToolArgumentError,
    ToolContext,
    ToolResult,
    failure,
    optional_int,
    required_int,
    required_str,
    success,
)

_ORDER_NO_PATTERN = re.compile(r"^[A-Za-z0-9_-]{1,32}$")


class PrepareOrder(AgentTool):
    name = "prepare_order"
    description = (
        "准备下单，但绝不创建订单：只生成一张待确认卡片，用户点击确认后才真正下单。"
        "只有用户明确说「帮我订 / 下单 / 就这个」且已确定 productId 和数量时才调用；"
        "缺少套餐或数量先追问，不要猜。数量默认 1。userCouponId 是「我的券」里的 id，"
        "不是券模板 id。库存不足或券不适用时返回 error，不会创建动作。"
        "成功只代表「已准备」，必须告诉用户「订单尚未创建，请点击确认」，"
        "不能声称已下单成功，也不能替用户确认。"
    )

    def __init__(self, actions: ActionService) -> None:
        self._actions = actions

    def parameters(self) -> dict[str, Any]:
        return {
            "type": "object",
            "properties": {
                "productId": {"type": "integer", "description": "套餐 id"},
                "quantity": {
                    "type": "integer",
                    "minimum": 1,
                    "description": "购买数量，默认 1",
                },
                "userCouponId": {
                    "type": "integer",
                    "description": "用户券 id（不是模板 id），可选",
                },
            },
            "required": ["productId"],
        }

    async def _execute(
        self, arguments: dict[str, Any], context: ToolContext
    ) -> ToolResult:
        if "couponId" in arguments or "templateId" in arguments:
            raise ToolArgumentError("优惠券参数请使用 userCouponId")
        product_id = required_int(arguments, "productId", minimum=1)
        quantity = optional_int(arguments, "quantity", minimum=1, maximum=99) or 1
        user_coupon_id = optional_int(arguments, "userCouponId", minimum=1)

        try:
            view = await self._actions.prepare(
                user_id=context.user_id,
                conversation_id=context.conversation_id,
                trace_id=context.trace_id,
                token=context.token,
                product_id=product_id,
                quantity=quantity,
                user_coupon_id=user_coupon_id,
            )
        except PrepareRejected as exc:
            return failure(exc.code, exc.message, "无法准备下单")
        except BackendError as exc:
            return failure("backend_error", exc.message, "无法准备下单")

        event = action_event(view)
        summary = view["summary"]
        pay_amount = summary.get("payAmount")
        pay_text = f"{pay_amount:.2f}" if isinstance(pay_amount, (int, float)) else "-"
        title = summary.get("productTitle") or f"套餐 {product_id}"
        model_payload = {
            "actionId": view["actionId"],
            "status": view["status"],
            "summary": summary,
            "expiresAt": view["expiresAt"],
            "note": (
                "订单尚未创建。只有用户点击确认后才会创建订单；"
                "不要声称已下单成功，也不要替用户确认。"
            ),
        }
        return success(
            model_payload,
            f"已准备下单：{title} × {summary.get('quantity')}，应付 ¥{pay_text}",
            {"type": "action", "action": event},
            action=event,
        )


class PrepareRefund(AgentTool):
    name = "prepare_refund"
    description = (
        "准备退款申请，但绝不直接提交：只生成一张待确认卡片，用户点击确认后才提交退款。"
        "只有用户明确要求对某笔本人订单退款时才调用。只接受 orderNo 和可选 reasonCode，"
        "禁止传金额、用户身份、订单 id 或其他额外参数；退款金额和资格以服务端预览为准。"
        "reasonCode 白名单：NOT_WANT（不想要了）、PLAN_CHANGED（计划有变）、"
        "WRONG_PURCHASE（买错了）、OTHER（其他，默认）。订单不符合退款条件时返回 error，"
        "不会创建动作。成功只代表「已准备退款确认」，必须告诉用户「退款尚未提交，请点击确认」，"
        "不能声称退款成功、已退款或已到账，也不能替用户确认或重新提交。"
    )

    def __init__(self, actions: ActionService) -> None:
        self._actions = actions

    def parameters(self) -> dict[str, Any]:
        return {
            "type": "object",
            "properties": {
                "orderNo": {"type": "string", "description": "本人订单号"},
                "reasonCode": {
                    "type": "string",
                    "enum": list(REFUND_REASONS),
                    "description": "退款原因，可选，默认 OTHER",
                },
            },
            "required": ["orderNo"],
        }

    async def _execute(
        self, arguments: dict[str, Any], context: ToolContext
    ) -> ToolResult:
        extras = set(arguments) - {"orderNo", "reasonCode"}
        if extras:
            raise ToolArgumentError("prepare_refund 只接受 orderNo 和 reasonCode")
        order_no = required_str(arguments, "orderNo", max_length=32)
        if not _ORDER_NO_PATTERN.fullmatch(order_no):
            raise ToolArgumentError("orderNo 格式不正确")
        if "reasonCode" in arguments:
            reason_code = arguments["reasonCode"]
            if not isinstance(reason_code, str) or reason_code not in REFUND_REASONS:
                raise ToolArgumentError("reasonCode 不在允许的退款原因白名单内")
        else:
            reason_code = REFUND_DEFAULT_REASON

        try:
            view = await self._actions.prepare_refund(
                user_id=context.user_id,
                conversation_id=context.conversation_id,
                trace_id=context.trace_id,
                token=context.token,
                order_no=order_no,
                reason_code=reason_code,
            )
        except PrepareRejected as exc:
            return failure(exc.code, exc.message, "无法准备退款申请")
        except BackendError as exc:
            return failure("backend_error", exc.message, "无法准备退款申请")

        event = action_event(view)
        summary = view["summary"]
        amount = summary.get("amount")
        amount_text = f"{amount:.2f}" if isinstance(amount, (int, float)) else "-"
        model_payload = {
            "actionId": view["actionId"],
            "status": view["status"],
            "summary": summary,
            "expiresAt": view["expiresAt"],
            "note": (
                "退款尚未提交。只有用户点击确认后才会提交退款申请；"
                "不要声称退款已成功或已到账，也不要替用户确认。"
            ),
        }
        return success(
            model_payload,
            f"已准备退款申请：订单 {order_no}，退款金额 ¥{amount_text}",
            {"type": "action", "action": event},
            action=event,
        )
