from __future__ import annotations

from datetime import datetime
from typing import Any
from urllib.parse import quote

ORDER_STATUS = {
    10: "待支付",
    20: "已支付",
    30: "已取消",
    40: "已超时关闭",
    50: "异常",
    60: "已核销",
    70: "退款中",
    80: "已退款",
}


def merchant_card(raw: dict[str, Any]) -> dict[str, Any]:
    """Merchant 白名单：只保留模型和 UI 需要的字段。"""
    return {
        "id": _int(raw.get("id")),
        "name": _text(raw.get("name")),
        "category": _text(raw.get("category")),
        "address": _text(raw.get("address")),
        "avgPrice": _amount(raw.get("avgPrice")),
        "rating": _number(raw.get("rating")),
        "hasPrivateRoom": _flag(raw.get("hasPrivateRoom")),
        "metroDistanceM": _int(raw.get("metroDistanceM")),
        "spicyLevel": _int(raw.get("spicyLevel")),
        "tags": _text(raw.get("tags")),
        "phone": _text(raw.get("phone")),
        "businessHours": _text(raw.get("businessHours")),
    }


def product_card(raw: dict[str, Any]) -> dict[str, Any]:
    return {
        "id": _int(raw.get("id")),
        "merchantId": _int(raw.get("merchantId")),
        "title": _text(raw.get("title")),
        "description": _text(raw.get("description")),
        "originalPrice": _amount(raw.get("originalPrice")),
        "salePrice": _amount(raw.get("salePrice")),
        "stock": _int(raw.get("stock")),
        "soldCount": _int(raw.get("soldCount")),
    }


def coupon_card(raw: dict[str, Any]) -> dict[str, Any]:
    # 不返回 userId / templateId / orderNo，避免模型把模板 id 当券 id
    return {
        "userCouponId": _int(raw.get("id")),
        "merchantId": _int(raw.get("merchantId")),
        "thresholdAmount": _amount(raw.get("thresholdAmount")),
        "discountAmount": _amount(raw.get("discountAmount")),
        "status": _int(raw.get("status")),
        "expireAt": _datetime(raw.get("expireAt")),
    }


def order_card(raw: dict[str, Any]) -> dict[str, Any]:
    status = _int(raw.get("status"))
    # voucherCode 只用于推导「这张单有没有券」，绝不进入卡片
    return {
        "orderNo": _text(raw.get("orderNo")),
        "status": status,
        "productTitle": _text(raw.get("productTitle")),
        "merchantName": _text(raw.get("merchantName")),
        "quantity": _int(raw.get("quantity")),
        "originalAmount": _amount(raw.get("originalAmount")),
        "discountAmount": _amount(raw.get("discountAmount")),
        "payAmount": _amount(raw.get("payAmount")),
        "createdAt": _datetime(raw.get("createdAt")),
        "paidAt": _datetime(raw.get("paidAt")),
        "verifiedAt": _datetime(raw.get("verifiedAt")),
        "refundStatus": _int(raw.get("refundStatus")),
        "refundReason": _text(raw.get("refundReason")),
        # 搜索接口不读取券码；未知不能误报为「没有券」，出示时再由券接口确认。
        "voucherAvailable": (status in (20, 60) and bool(raw.get("voucherCode")))
        if "voucherCode" in raw else None,
    }


def voucher_status_card(
    order_no: str,
    *,
    has_voucher: bool,
    order_status: int | None,
    verified_at: Any,
) -> dict[str, Any]:
    # 只给「有没有券 + 状态 + 核销时间 + 订单页入口」，不返回 8 位券码
    status_text = ORDER_STATUS.get(order_status)
    if status_text is None and order_status is not None:
        status_text = f"状态{order_status}"
    return {
        "orderNo": order_no,
        "hasVoucher": has_voucher,
        "orderStatus": status_text,
        "verifiedAt": _datetime(verified_at),
        "orderUrl": order_url(order_no),
    }


def quote_card(raw: dict[str, Any]) -> dict[str, Any]:
    return {
        "productId": _int(raw.get("productId")),
        "productTitle": _text(raw.get("productTitle")),
        "merchantId": _int(raw.get("merchantId")),
        "merchantName": _text(raw.get("merchantName")),
        "quantity": _int(raw.get("quantity")),
        "originalAmount": _amount(raw.get("originalAmount")),
        "discountAmount": _amount(raw.get("discountAmount")),
        "payAmount": _amount(raw.get("payAmount")),
        "inStock": bool(raw.get("inStock")),
        "availableStock": _int(raw.get("availableStock")),
        "userCouponId": _int(raw.get("userCouponId")),
        "couponApplied": bool(raw.get("couponApplied")),
        "couponReason": _text(raw.get("couponReason")),
        "estimated": bool(raw.get("estimated", True)),
    }


def order_url(order_no: str) -> str:
    return f"/orders?orderNo={quote(order_no, safe='')}"


def _text(value: Any) -> str | None:
    if value is None:
        return None
    if isinstance(value, str):
        return value
    return str(value)


def _int(value: Any) -> int | None:
    if value is None or isinstance(value, bool):
        return None
    try:
        return int(value)
    except (TypeError, ValueError):
        return None


def _number(value: Any) -> float | None:
    if value is None or isinstance(value, bool):
        return None
    try:
        return round(float(value), 2)
    except (TypeError, ValueError):
        return None


def _amount(value: Any) -> float | None:
    return _number(value)


def _flag(value: Any) -> bool | None:
    if value is None:
        return None
    if isinstance(value, bool):
        return value
    return bool(_int(value))


def _datetime(value: Any) -> str | None:
    """统一成 YYYY-MM-DD HH:MM，绝不把数据库/Jackson 原始格式透传。"""
    if value is None or value == "":
        return None
    dt: datetime | None = None
    if isinstance(value, datetime):
        dt = value
    elif isinstance(value, (list, tuple)) and len(value) >= 5:
        try:
            dt = datetime(*[int(part) for part in value[:6]])
        except (TypeError, ValueError):
            dt = None
    elif isinstance(value, str):
        text = value.strip()
        try:
            dt = datetime.fromisoformat(text.replace("Z", "+00:00"))
        except ValueError:
            dt = None
    if dt is None:
        return None
    return dt.strftime("%Y-%m-%d %H:%M")
