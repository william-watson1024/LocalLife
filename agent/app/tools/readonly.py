from __future__ import annotations

import asyncio
import re
from datetime import datetime
from typing import Any

from ..backend import BackendClient, BackendError
from .base import (
    AgentTool,
    ToolArgumentError,
    ToolContext,
    ToolResult,
    optional_bool,
    optional_int,
    optional_number,
    optional_str,
    required_int,
    required_str,
    success,
)
from .cards import (
    ORDER_STATUS,
    _amount,
    _datetime,
    _int,
    coupon_card,
    merchant_card,
    order_card,
    product_card,
    quote_card,
    voucher_status_card,
)

ORDER_STATUSES = {10, 20, 30, 40, 50, 60, 70, 80}
# 只有这两个状态的订单还能在现有订单页查看/出示到店券；已退款、退款中、取消、超时等
# 即使 orders.voucher_code 还留着历史值，也不能报告为「有券」。
VOUCHER_VISIBLE_STATUSES = {20, 60}
ORDER_NO_PATTERN = re.compile(r"^[A-Za-z0-9_-]{1,32}$")
PRODUCT_SORTS = {"price-asc", "price-desc", "stock"}
REFUND_STATUS = {
    0: "待退款",
    1: "已退款",
    2: "退款失败",
    3: "退款中",
    4: "需人工",
    5: "已人工处理",
}


def build_readonly_tools(backend: BackendClient) -> list[AgentTool]:
    return [
        SearchMerchants(backend),
        GetMerchant(backend),
        SearchProducts(backend),
        GetProduct(backend),
        ListMyCoupons(backend),
        QuoteOrder(backend),
        ListMyOrders(backend),
        GetOrder(backend),
        GetAfterSale(backend),
        GetVoucherStatus(backend),
        ShowVoucher(backend),
    ]


class _BackendTool(AgentTool):
    def __init__(self, backend: BackendClient) -> None:
        self._backend = backend


def _schema(
    properties: dict[str, Any], required: list[str] | None = None
) -> dict[str, Any]:
    schema: dict[str, Any] = {"type": "object", "properties": properties}
    if required:
        schema["required"] = required
    return schema


def _page(size: int, **filters: Any) -> dict[str, Any]:
    params: dict[str, Any] = {"page": 1, "size": size}
    params.update({key: value for key, value in filters.items() if value is not None})
    return params


def _dict(data: Any) -> dict[str, Any]:
    if not isinstance(data, dict):
        raise BackendError("后端返回异常")
    return data


def _records(data: Any) -> tuple[list[dict[str, Any]], int]:
    payload = _dict(data)
    raw = payload.get("records")
    records = [item for item in raw if isinstance(item, dict)] if isinstance(raw, list) else []
    total = payload.get("total")
    total_int = int(total) if isinstance(total, (int, float)) and not isinstance(total, bool) else len(records)
    return records, total_int


class SearchMerchants(_BackendTool):
    name = "search_merchants"
    description = (
        "按条件搜索商家，服务端在分页之前过滤，只返回评分最高的前 5 家。"
        "keyword 是文本匹配（店名/地址/标签/品类），例如「国贸附近」传 keyword=国贸，不是距离检索；"
        "菜系用 category，例如火锅。maxAvgPrice 是人均预算，只有用户明确说「人均 300」时才传；"
        "「两人 300」是总预算，不要传 maxAvgPrice。hasPrivateRoom=true 表示需要包间；"
        "maxMetroDistanceM 是距地铁的米数上限。结果不是全量候选，不能承诺覆盖所有商家。"
    )

    def parameters(self) -> dict[str, Any]:
        return _schema(
            {
                "keyword": {
                    "type": "string",
                    "description": "地址/店名/标签/品类的文本关键词，如「国贸」",
                },
                "category": {"type": "string", "description": "品类，如火锅、咖啡"},
                "maxAvgPrice": {
                    "type": "number",
                    "description": "人均预算上限（元），仅在用户说「人均」时使用",
                },
                "minRating": {"type": "number", "description": "最低评分，0–5"},
                "hasPrivateRoom": {
                    "type": "boolean",
                    "description": "true 只返回有包间的商家",
                },
                "maxMetroDistanceM": {
                    "type": "integer",
                    "description": "距地铁站的最大米数",
                },
            }
        )

    async def _execute(
        self, arguments: dict[str, Any], context: ToolContext
    ) -> ToolResult:
        keyword = optional_str(arguments, "keyword", max_length=64)
        category = optional_str(arguments, "category", max_length=32)
        max_avg_price = optional_number(arguments, "maxAvgPrice", minimum=0)
        min_rating = optional_number(arguments, "minRating", minimum=0)
        if min_rating is not None and min_rating > 5:
            raise ToolArgumentError("minRating 不能大于 5")
        has_private_room = optional_bool(arguments, "hasPrivateRoom")
        max_metro = optional_int(arguments, "maxMetroDistanceM", minimum=0)

        data = await self._backend.get(
            "/api/merchants",
            context.token,
            _page(
                5,
                keyword=keyword,
                category=category,
                maxAvgPrice=max_avg_price,
                minRating=min_rating,
                hasPrivateRoom=has_private_room,
                maxMetroDistanceM=max_metro,
            ),
        )
        records, total = _records(data)
        items = [merchant_card(item) for item in records]
        summary = f"找到 {total} 家商家" if items else "没有符合条件的商家"
        return success(
            {
                "total": total,
                "returned": len(items),
                "items": items,
                "note": "服务端已按条件筛选，按评分排序，最多返回 5 家，不是全量候选。",
            },
            summary,
            {"type": "merchants", "items": items},
        )


class GetMerchant(_BackendTool):
    name = "get_merchant"
    description = "按 merchantId 查商家详情。只返回商家公开信息，不返回内部状态。"

    def parameters(self) -> dict[str, Any]:
        return _schema(
            {"merchantId": {"type": "integer", "description": "商家 id"}},
            ["merchantId"],
        )

    async def _execute(
        self, arguments: dict[str, Any], context: ToolContext
    ) -> ToolResult:
        merchant_id = required_int(arguments, "merchantId", minimum=1)
        data = await self._backend.get(f"/api/merchants/{merchant_id}", context.token)
        merchant = merchant_card(_dict(data))
        return success(
            {"merchant": merchant},
            f"商家详情：{merchant.get('name') or merchant_id}",
            {"type": "merchant", "item": merchant},
        )


class SearchProducts(_BackendTool):
    name = "search_products"
    description = (
        "搜索套餐，服务端在分页之前过滤，最多返回 8 个。maxPrice 是套餐单价上限，不是订单总价；"
        "订单总价必须用 quote_order 估算。inStockOnly=true 只返回有库存的套餐；"
        "sort 只支持 price-asc / price-desc / stock。结果不是全量候选。"
    )

    def parameters(self) -> dict[str, Any]:
        return _schema(
            {
                "merchantId": {"type": "integer", "description": "限定商家 id"},
                "keyword": {"type": "string", "description": "套餐标题关键词"},
                "maxPrice": {
                    "type": "number",
                    "description": "套餐单价上限（元），不是订单总价",
                },
                "inStockOnly": {
                    "type": "boolean",
                    "description": "true 只返回 stock > 0 的套餐",
                },
                "sort": {
                    "type": "string",
                    "enum": ["price-asc", "price-desc", "stock"],
                    "description": "排序方式",
                },
            }
        )

    async def _execute(
        self, arguments: dict[str, Any], context: ToolContext
    ) -> ToolResult:
        merchant_id = optional_int(arguments, "merchantId", minimum=1)
        keyword = optional_str(arguments, "keyword", max_length=64)
        max_price = optional_number(arguments, "maxPrice", minimum=0)
        in_stock_only = optional_bool(arguments, "inStockOnly")
        sort = optional_str(arguments, "sort", max_length=16)
        if sort is not None and sort not in PRODUCT_SORTS:
            raise ToolArgumentError("sort 只能是 price-asc、price-desc 或 stock")

        data = await self._backend.get(
            "/api/products",
            context.token,
            _page(
                8,
                merchantId=merchant_id,
                keyword=keyword,
                maxPrice=max_price,
                inStockOnly=in_stock_only,
                sort=sort,
            ),
        )
        records, total = _records(data)
        items = [product_card(item) for item in records]
        summary = f"找到 {total} 个套餐" if items else "没有符合条件的套餐"
        return success(
            {
                "total": total,
                "returned": len(items),
                "items": items,
                "note": "服务端已按条件筛选和排序，最多返回 8 个，不是全量候选。",
            },
            summary,
            {"type": "products", "items": items},
        )


class GetProduct(_BackendTool):
    name = "get_product"
    description = "按 productId 查套餐详情，返回价格、库存、已售数量等。"

    def parameters(self) -> dict[str, Any]:
        return _schema(
            {"productId": {"type": "integer", "description": "套餐 id"}},
            ["productId"],
        )

    async def _execute(
        self, arguments: dict[str, Any], context: ToolContext
    ) -> ToolResult:
        product_id = required_int(arguments, "productId", minimum=1)
        data = await self._backend.get(f"/api/products/{product_id}", context.token)
        product = product_card(_dict(data))
        return success(
            {"product": product},
            f"套餐详情：{product.get('title') or product_id}",
            {"type": "product", "item": product},
        )


class ListMyCoupons(_BackendTool):
    name = "list_my_coupons"
    description = (
        "查当前用户未使用（status=0）的优惠券，服务端过滤，最多 20 张。"
        "不返回 userId、券模板 id 或订单号。券最终能不能抵扣必须以 quote_order 为准。"
    )

    def parameters(self) -> dict[str, Any]:
        return _schema({})

    async def _execute(
        self, arguments: dict[str, Any], context: ToolContext
    ) -> ToolResult:
        data = await self._backend.get(
            "/api/coupons/mine",
            context.token,
            _page(20, status=0),
        )
        records, total = _records(data)
        items = [coupon_card(item) for item in records]
        summary = f"查到 {len(items)} 张未使用券"
        return success(
            {
                "total": total,
                "returned": len(items),
                "items": items,
                "note": "只查未使用券，最多 20 张；是否适用由 quote_order 最终校验。",
            },
            summary,
            {"type": "coupons", "items": items},
        )


class QuoteOrder(_BackendTool):
    name = "quote_order"
    description = (
        "只读估算订单金额，不扣库存、不锁券、不走下单防刷。返回原价、优惠、应付、库存和券是否适用。"
        "userCouponId 是「我的券」里的 id，不是券模板 id。库存不足时 inStock=false；"
        "券不可用时 couponApplied=false 且仍给出未用券报价。estimated=true 表示这是估算。"
    )

    def parameters(self) -> dict[str, Any]:
        return _schema(
            {
                "productId": {"type": "integer", "description": "套餐 id"},
                "quantity": {
                    "type": "integer",
                    "minimum": 1,
                    "description": "购买数量，默认 1",
                },
                "userCouponId": {
                    "type": "integer",
                    "description": "用户券 id（不是模板 id）",
                },
            },
            ["productId"],
        )

    async def _execute(
        self, arguments: dict[str, Any], context: ToolContext
    ) -> ToolResult:
        if "couponId" in arguments or "templateId" in arguments:
            raise ToolArgumentError("优惠券参数请使用 userCouponId")
        product_id = required_int(arguments, "productId", minimum=1)
        quantity = optional_int(arguments, "quantity", minimum=1, maximum=99)
        user_coupon_id = optional_int(arguments, "userCouponId", minimum=1)

        body: dict[str, Any] = {"productId": product_id}
        if quantity is not None:
            body["quantity"] = quantity
        if user_coupon_id is not None:
            body["userCouponId"] = user_coupon_id

        data = await self._backend.post("/api/orders/quote", context.token, body)
        quote = quote_card(_dict(data))
        pay_amount = quote.get("payAmount")
        pay_text = f"{pay_amount:.2f}" if isinstance(pay_amount, (int, float)) else "-"
        if not quote["inStock"]:
            summary = f"库存不足，仅剩 {quote['availableStock']} 份"
        elif quote["couponApplied"]:
            summary = f"估算应付 ¥{pay_text}"
        elif quote["couponReason"]:
            summary = "优惠券不可用，按未用券估算"
        else:
            summary = f"估算应付 ¥{pay_text}"
        return success(
            {
                "quote": quote,
                "note": "estimated=true，仅估算；不扣库存、不锁券。",
            },
            summary,
            {"type": "quote", "item": quote},
        )


class ListMyOrders(_BackendTool):
    name = "list_my_orders"
    description = (
        "搜索本人的历史订单，按套餐/商家关键词、商家名、支付时间和状态筛选，每页 5 笔。"
        "找买过的到店券时用 sort=paid（最近支付优先，排除未支付订单），其他查询默认 created。"
        "时间用本地 ISO 日期时间；paidFrom 包含边界，paidTo 不包含。page 从 1 开始，hasMore=true 可继续翻页。"
        "返回顺序就是订单卡片序号；多笔不明确时请用户选择，明确说「上次/最近一次」则取最近匹配购买。"
        "状态：10待支付 20已支付 30已取消 40已超时关闭 50异常 60已核销 70退款中 80已退款。"
        "不返回券码；出示券码使用 show_voucher。"
    )

    def parameters(self) -> dict[str, Any]:
        return _schema(
            {
                "status": {
                    "type": "integer",
                    "enum": sorted(ORDER_STATUSES),
                    "description": "订单状态；不传则查全部",
                },
                "keyword": {"type": "string", "description": "套餐标题或商家名称关键词，不含上次、券码等指令词"},
                "merchantName": {"type": "string", "description": "商家名，可和套餐关键词组合"},
                "paidFrom": {"type": "string", "description": "支付起始时间，含，如 2026-11-01T00:00:00"},
                "paidTo": {"type": "string", "description": "支付截止时间，不含，如 2026-12-01T00:00:00"},
                "sort": {"type": "string", "enum": ["created", "paid"]},
                "page": {"type": "integer", "minimum": 1, "description": "页码，默认 1"},
            }
        )

    async def _execute(
        self, arguments: dict[str, Any], context: ToolContext
    ) -> ToolResult:
        status = optional_int(arguments, "status")
        if status is not None and status not in ORDER_STATUSES:
            raise ToolArgumentError("status 不是有效的订单状态")
        sort = optional_str(arguments, "sort", max_length=10) or "created"
        if sort not in {"created", "paid"}:
            raise ToolArgumentError("sort 不是有效的排序方式")
        page = optional_int(arguments, "page", minimum=1) or 1
        paid_from = _paid_time(arguments, "paidFrom")
        paid_to = _paid_time(arguments, "paidTo")
        if paid_from and paid_to and paid_from >= paid_to:
            raise ToolArgumentError("支付时间范围不正确")
        params = {
            "page": page, "size": 5, "status": status, "sort": sort,
            "keyword": optional_str(arguments, "keyword", max_length=100),
            "merchantName": optional_str(arguments, "merchantName", max_length=100),
            "paidFrom": paid_from, "paidTo": paid_to,
        }
        data = _dict(await self._backend.get("/api/orders/mine/search", context.token, params))
        records, total = _records(data)
        items = [order_card(item) for item in records]
        summary = f"查到 {total} 笔匹配订单，当前第 {page} 页"
        has_more = data.get("hasMore") is True
        return success(
            {
                "total": total,
                "returned": len(items),
                "items": items,
                "page": page,
                "hasMore": has_more,
                "note": "序号对应本页订单卡片顺序。此页不是全量结果，hasMore=true 时可继续翻页。",
            },
            summary,
            {"type": "orders", "items": items, "page": page, "hasMore": has_more},
        )


class GetOrder(_BackendTool):
    name = "get_order"
    description = (
        "按 orderNo 查当前用户的一笔订单。只返回订单白名单字段，不返回券码、userId、"
        "优惠券 id 或内部字段。includeRefundPreview=true 时额外只读查询退款资格预览；"
        "仅用于回答能否退款，不代表已申请退款；用户要申请退款时使用 prepare_refund "
        "生成待确认动作，由用户点击确认后才提交。"
    )

    def parameters(self) -> dict[str, Any]:
        return _schema(
            {
                "orderNo": {"type": "string", "description": "订单号"},
                "includeRefundPreview": {
                    "type": "boolean",
                    "description": "是否额外查询退款资格预览，默认 false；仅预览，不代表已申请退款",
                },
            },
            ["orderNo"],
        )

    async def _execute(
        self, arguments: dict[str, Any], context: ToolContext
    ) -> ToolResult:
        order_no = _order_no(arguments)
        include_preview = False
        if "includeRefundPreview" in arguments:
            value = arguments["includeRefundPreview"]
            if not isinstance(value, bool):
                raise ToolArgumentError("includeRefundPreview 必须是布尔值")
            include_preview = value
        data = await self._backend.get(f"/api/orders/{order_no}", context.token)
        raw_order = _dict(data)
        if raw_order.get("orderNo") != order_no:
            raise BackendError("订单信息不匹配")
        order = order_card(raw_order)
        preview: dict[str, Any] | None = None
        if include_preview:
            raw_preview: Any = None
            deadline = getattr(context, "deadline", None)
            try:
                if deadline is None:
                    raw_preview = await self._backend.get(
                        f"/api/orders/{order_no}/refund-preview", context.token
                    )
                else:
                    remaining = (
                        deadline - asyncio.get_running_loop().time() - 0.05
                    )
                    if remaining > 0:
                        raw_preview = await asyncio.wait_for(
                            self._backend.get(
                                f"/api/orders/{order_no}/refund-preview",
                                context.token,
                            ),
                            timeout=remaining,
                        )
            except (asyncio.TimeoutError, BackendError):
                raw_preview = None
            preview = _refund_preview(order_no, raw_preview)

        status_text = _order_status_text(order.get("status"))
        if preview is None:
            summary = f"订单 {order_no} 当前状态：{status_text}"
        elif preview["eligible"] is True:
            amount = preview.get("amount")
            amount_text = f"，预计可退 ¥{amount:.2f}" if isinstance(amount, (int, float)) else ""
            summary = f"订单 {order_no} 当前状态：{status_text}；符合退款条件{amount_text}（仅预览，未申请退款）"
        elif preview["eligible"] is False:
            reason = preview.get("reason")
            summary = f"订单 {order_no} 当前状态：{status_text}；不符合退款条件"
            if reason:
                summary += f"：{reason}"
        else:
            summary = f"订单 {order_no} 当前状态：{status_text}；退款资格暂未知"
        return success(
            {"order": order, "refundPreview": preview},
            summary,
            {"type": "order", "item": order},
        )


class GetAfterSale(_BackendTool):
    name = "get_after_sale"
    description = (
        "按 orderNo 只读查询当前用户的售后进度：订单状态、最新退款单状态/金额/时间、"
        "申请原因枚举 code 和进度时间线。仅查询，不修改退款状态，也不能操作资金；"
        "用户要申请退款时使用 prepare_refund 生成待确认动作，由用户点击确认后才提交。"
        "不返回内部 id、lastError、时间线错误文本、用户自由文本或券码。"
        "退款状态：0 待退款，1 已退款，2 退款失败，3 退款中，4 需人工，5 已人工处理；"
        "1/5 仅表示平台退款流程完成，不代表资金已实时到账。"
    )

    def parameters(self) -> dict[str, Any]:
        return _schema(
            {"orderNo": {"type": "string", "description": "订单号"}},
            ["orderNo"],
        )

    async def _execute(
        self, arguments: dict[str, Any], context: ToolContext
    ) -> ToolResult:
        order_no = _order_no(arguments)
        if arguments.get("orderNo") != order_no:
            raise ToolArgumentError("orderNo 格式不正确")
        data = await self._backend.get(
            f"/api/orders/{order_no}/after-sale", context.token
        )
        raw = _dict(data)
        if raw.get("orderNo") != order_no:
            raise BackendError("订单信息不匹配")
        after_sale = _after_sale_view(order_no, raw)
        refund = after_sale["refund"]
        status_text = after_sale["orderStatusText"]
        if refund is None:
            summary = f"订单 {order_no} 当前状态：{status_text}；未查到退款记录"
        else:
            summary = (
                f"订单 {order_no} 当前状态：{status_text}；"
                f"退款状态：{refund['statusText']}"
            )
        return success(
            {
                "afterSale": after_sale,
                "note": (
                    "仅查询售后进度，不修改退款状态；需要申请退款时调用 prepare_refund "
                    "生成待确认动作；资金到账时间以渠道为准。"
                ),
            },
            summary,
        )


class GetVoucherStatus(_BackendTool):
    name = "get_voucher_status"
    description = (
        "查订单到店券状态：是否有可查看的券、订单状态、核销时间、订单页入口。"
        "hasVoucher=true 只表示订单状态为已支付或已核销且仍有券记录：已支付=可用，"
        "已核销=已使用，退款中/已退款/取消/超时等一律 false。不返回 8 位券码。"
        "用户要出示券码时，调用 show_voucher 在聊天中展示券卡。"
    )

    def parameters(self) -> dict[str, Any]:
        return _schema(
            {"orderNo": {"type": "string", "description": "订单号"}},
            ["orderNo"],
        )

    async def _execute(
        self, arguments: dict[str, Any], context: ToolContext
    ) -> ToolResult:
        order_no = _order_no(arguments)
        try:
            data = await self._backend.get(
                f"/api/orders/{order_no}/voucher", context.token
            )
            voucher = _dict(data)
            status = _as_status(voucher.get("status"))
            card = voucher_status_card(
                order_no,
                has_voucher=_voucher_visible(status, voucher),
                order_status=status,
                verified_at=voucher.get("verifiedAt"),
            )
        except BackendError:
            # 未支付/已取消/已退款等状态 voucher 接口会拒；退回订单详情给状态，
            # 但不能用历史的 voucher_code 是否非空来判断可用性。
            order = _dict(
                await self._backend.get(f"/api/orders/{order_no}", context.token)
            )
            status = _as_status(order.get("status"))
            card = voucher_status_card(
                order_no,
                has_voucher=_voucher_visible(status, order),
                order_status=status,
                verified_at=order.get("verifiedAt"),
            )

        status_text = card.get("orderStatus") or "未知"
        if card["hasVoucher"] and status == 60:
            summary = "券码已核销，订单状态：已核销"
        elif card["hasVoucher"]:
            summary = f"有可用券码，订单状态：{status_text}"
        else:
            summary = f"暂无可用券码，订单状态：{status_text}"
        return success(
            {
                "voucherStatus": card,
                "note": (
                    "hasVoucher=true 且 orderStatus=已支付 表示可用；"
                    "orderStatus=已核销 表示已核销；其余状态为已失效。"
                    "需要出示券码时调用 show_voucher。"
                ),
            },
            summary,
            {"type": "voucherStatus", "item": card},
        )


class ShowVoucher(_BackendTool):
    name = "show_voucher"
    description = (
        "在聊天中直接出示本人订单的到店券卡片（含真实券码和复制按钮），不需要用户再确认或跳页。"
        "已知订单号直接调用；不知道则先 list_my_orders 按购买描述搜索，不能猜订单号。"
        "工具仅给模型返回展示引用，前端自动查询最新券码；正文只说明已展示，不要生成或抄写券码。"
        "已核销券会标为已使用，退款中/已退款/未支付等不能出示可用券。"
    )

    def parameters(self) -> dict[str, Any]:
        return _schema({"orderNo": {"type": "string", "description": "已确定的本人订单号"}}, ["orderNo"])

    async def _execute(self, arguments: dict[str, Any], context: ToolContext) -> ToolResult:
        order_no = _order_no(arguments)
        # 复用 Java 的归属/状态校验。真实券码只由前端重新取数展示，不送给模型或会话库。
        raw = _dict(await self._backend.get(f"/api/orders/{order_no}/voucher", context.token))
        status = _as_status(raw.get("status"))
        if status not in VOUCHER_VISIBLE_STATUSES:
            raise BackendError("当前订单状态不支持出示到店券")
        return success(
            {"orderNo": order_no, "status": status, "productTitle": raw.get("productTitle"),
             "merchantName": raw.get("merchantName"), "hasCode": bool(raw.get("voucherCode")),
             "note": "已发送券卡展示引用，界面会自动加载最新券码；不要在正文编写数字券码。"},
            "已发送到店券卡片" if status == 20 else "已发送已核销券记录",
            {"type": "voucher", "item": {"orderNo": order_no}},
        )


def _paid_time(arguments: dict[str, Any], name: str) -> str | None:
    value = optional_str(arguments, name, max_length=32)
    if value is None:
        return None
    try:
        dt = datetime.fromisoformat(value)
        if dt.tzinfo is not None or "T" not in value:
            raise ValueError()
        return dt.isoformat(timespec="seconds")
    except ValueError:
        raise ToolArgumentError(f"{name} 必须是本地 ISO 日期时间，如 2026-11-01T00:00:00") from None


def _order_no(arguments: dict[str, Any]) -> str:
    order_no = required_str(arguments, "orderNo", max_length=32)
    if not ORDER_NO_PATTERN.fullmatch(order_no):
        raise ToolArgumentError("orderNo 格式不正确")
    return order_no


def _as_status(value: Any) -> int | None:
    if isinstance(value, bool):
        return None
    try:
        return int(value)
    except (TypeError, ValueError):
        return None


def _voucher_visible(status: int | None, raw: dict[str, Any]) -> bool:
    """订单状态允许查看且确有券记录，才算 hasVoucher；不看已退款单的历史券码。"""
    return status in VOUCHER_VISIBLE_STATUSES and bool(raw.get("voucherCode"))


def _order_status_text(status: Any) -> str:
    return ORDER_STATUS.get(status, "未知")


def _refund_status_text(status: Any) -> str:
    if status is None:
        return "未知状态"
    return REFUND_STATUS.get(status, f"未知状态（{status}）")


def _refund_preview(order_no: str, raw: Any) -> dict[str, Any]:
    unknown = {
        "orderNo": order_no,
        "eligible": None,
        "amount": None,
        "reason": None,
    }
    if not isinstance(raw, dict) or raw.get("orderNo") != order_no:
        return unknown
    eligible = raw.get("eligible")
    if not isinstance(eligible, bool):
        return unknown
    reason = raw.get("reason")
    return {
        "orderNo": order_no,
        "eligible": eligible,
        "amount": _amount(raw.get("amount")),
        "reason": reason if isinstance(reason, str) else None,
    }


def _after_sale_view(order_no: str, raw: dict[str, Any]) -> dict[str, Any]:
    order_status = _int(raw.get("orderStatus"))
    return {
        "orderNo": order_no,
        "orderStatus": order_status,
        "orderStatusText": _order_status_text(order_status),
        "refund": _refund_view(raw.get("refund")),
        "userReason": _user_reason(raw.get("userReason")),
        "timeline": _timeline(raw.get("timeline")),
    }


def _refund_view(raw: Any) -> dict[str, Any] | None:
    if not isinstance(raw, dict):
        return None
    status = _int(raw.get("status"))
    return {
        "status": status,
        "statusText": _refund_status_text(status),
        "amount": _amount(raw.get("amount")),
        "createdAt": _datetime(raw.get("createdAt")),
        "refundedAt": _datetime(raw.get("refundedAt")),
    }


def _user_reason(raw: Any) -> dict[str, str] | None:
    if not isinstance(raw, dict):
        return None
    code = raw.get("code")
    if not isinstance(code, str) or not code.strip():
        return None
    return {"code": code.strip()}


def _timeline(raw: Any) -> list[dict[str, Any]]:
    if not isinstance(raw, list):
        return []
    items: list[dict[str, Any]] = []
    for item in raw:
        if not isinstance(item, dict):
            continue
        key = item.get("key")
        if not isinstance(key, str) or not key:
            continue
        items.append({"key": key, "time": _datetime(item.get("time"))})
    return items
