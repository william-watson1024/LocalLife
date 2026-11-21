"""会话里的订单候选与券卡引用；只允许白名单字段，永不保存券码。"""
from __future__ import annotations

import json
import re
from typing import Any

_ORDER_NO = re.compile(r"^[A-Za-z0-9_-]{1,32}$")
_ORDER_FIELDS = (
    "orderNo", "productTitle", "merchantName", "status", "quantity", "payAmount",
    "createdAt", "paidAt", "verifiedAt",
)


def clean_message_cards(raw: Any) -> list[dict[str, Any]]:
    if isinstance(raw, str):
        try:
            raw = json.loads(raw)
        except (TypeError, ValueError):
            return []
    if not isinstance(raw, list):
        return []
    result = []
    for card in raw[:8]:
        if not isinstance(card, dict):
            continue
        if card.get("type") in {"voucher", "voucherStatus", "order", "orderReference"}:
            item = card.get("item")
            order_no = item.get("orderNo") if isinstance(item, dict) else None
            if isinstance(order_no, str) and _ORDER_NO.fullmatch(order_no):
                if card["type"] != "voucher":
                    # 单订单/状态查询只留隐式引用，不恢复可能已过时的状态卡。
                    result.append({"type": "orderReference", "item": {"orderNo": order_no}})
                elif not any(c["type"] == "voucher" and c["item"]["orderNo"] == order_no for c in result):
                    result.append({"type": "voucher", "item": {"orderNo": order_no}})
        elif card.get("type") == "orders" and isinstance(card.get("items"), list):
            items = []
            for item in card["items"][:5]:
                if not isinstance(item, dict) or not _ORDER_NO.fullmatch(str(item.get("orderNo") or "")):
                    continue
                items.append({key: item.get(key) for key in _ORDER_FIELDS})
            if items:
                result = [c for c in result if c["type"] != "orders"]
                result.append({"type": "orders", "items": items,
                               "page": card.get("page", 1), "hasMore": card.get("hasMore") is True})
    return result


def order_references(raw: Any) -> list[dict[str, Any]]:
    """只按最新一组可见订单卡片的原顺序解析「第二张」，不解析模型文字。"""
    cards = clean_message_cards(raw)
    for card in reversed(cards):
        if card["type"] == "orders":
            return [{"index": i, **item} for i, item in enumerate(card["items"], 1)]
    for card in reversed(cards):
        if card["type"] in {"voucher", "orderReference"}:
            return [{"index": 1, **card["item"]}]
    return []
