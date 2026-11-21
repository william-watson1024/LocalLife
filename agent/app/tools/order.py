from __future__ import annotations

from typing import Any

from ..actions import ActionService, PrepareRejected, action_event
from ..backend import BackendError
from .base import (
    AgentTool,
    ToolArgumentError,
    ToolContext,
    ToolResult,
    failure,
    optional_int,
    required_int,
    success,
)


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
