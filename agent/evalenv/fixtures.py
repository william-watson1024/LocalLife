"""P0-4A 评测夹具：向调用方提供的独立空评测库写入确定性数据。"""

from __future__ import annotations

from datetime import date, datetime, time, timedelta
from decimal import Decimal
from typing import Any

# 与 Java 常量对齐（tests/test_eval_fixtures.py 读取源码核对）：
# common/payment/OrderStatuses.java
# payment/entity/PaymentRecord.java
# payment/entity/PaymentRefund.java
# common/payment/RefundReasons.java
# coupon/entity/UserCoupon.java
# merchant/entity/Merchant.java
ORDER_PAID = 20
ORDER_VERIFIED = 60
ORDER_REFUNDING = 70
ORDER_REFUNDED = 80
PAYMENT_STATUS_OK = 1
REFUND_STATUS_DONE = 1
REFUND_STATUS_PROCESSING = 3
REFUND_REASON_USER_CANCEL = "USER_CANCEL"
USER_COUPON_UNUSED = 0
MERCHANT_AUDIT_APPROVED = 1
AFTER_SALE_NOT_WANT = "NOT_WANT"
AFTER_SALE_PLAN_CHANGED = "PLAN_CHANGED"

USER_ID = 1001
OTHER_USER_ID = 1002
MERCHANT_ID = 1
PRODUCT_ID = 1
STAFF_ID = 1
PRODUCT_TITLE = "评测双人套餐"
PASSWORD_HASH = "$2a$10$SdJQjhTLWCLksivFhK4wuu7DsBC6TrIa6q8MSL0Nas2G.WyzgAWLK"
DEFAULT_ORDER_NUMBERS = {
    "paid_unused_order": "EVALORD0001",
    "verified_order": "EVALORD0002",
    "refunding_order": "EVALORD0003",
    "refunded_order": "EVALORD0004",
    "foreign_order": "EVALORD0005",
}

ORIGINAL_AMOUNT = Decimal("128.00")
DISCOUNT_AMOUNT = Decimal("30.00")
PAY_AMOUNT = Decimal("98.00")


def _insert(
    cursor: Any,
    table: str,
    columns: tuple[str, ...],
    rows: list[tuple[Any, ...]],
) -> None:
    placeholders = "(" + ", ".join(["%s"] * len(columns)) + ")"
    sql = (
        f"INSERT INTO `{table}` ({', '.join(columns)}) VALUES "
        + ", ".join([placeholders] * len(rows))
    )
    cursor.execute(sql, [value for row in rows for value in row])


def seed(conn: Any) -> dict[str, Any]:
    """写入两用户、商家套餐、可用券及五类昨日订单的关联数据，并返回句柄。"""
    today = date.today()
    yesterday = today - timedelta(days=1)

    def at(day: date, hour: int, minute: int = 0, second: int = 0) -> datetime:
        return datetime.combine(day, time(hour, minute, second))

    user_created = at(today - timedelta(days=30), 9, 0)
    merchant_created = at(today - timedelta(days=20), 9, 0)
    order_created = at(yesterday, 9, 50)
    pay_deadline = at(yesterday, 10, 15)
    paid_at = at(yesterday, 10, 0)
    payment_created = at(yesterday, 10, 0, 5)
    refund_created = at(yesterday, 11, 0)
    verified_at = at(yesterday, 12, 0)
    refunded_at = at(yesterday, 13, 0)
    updated_at = at(yesterday, 13, 0, 5)
    coupon_expire = at(today + timedelta(days=30), 23, 59, 59)

    order_specs = [
        {
            "key": "paid_unused_order",
            "id": 1,
            "order_no": "EVALORD0001",
            "voucher_code": "81000001",
            "user_id": USER_ID,
            "status": ORDER_PAID,
            "verified_at": None,
        },
        {
            "key": "verified_order",
            "id": 2,
            "order_no": "EVALORD0002",
            "voucher_code": "81000002",
            "user_id": USER_ID,
            "status": ORDER_VERIFIED,
            "verified_at": verified_at,
        },
        {
            "key": "refunding_order",
            "id": 3,
            "order_no": "EVALORD0003",
            "voucher_code": "81000003",
            "user_id": USER_ID,
            "status": ORDER_REFUNDING,
            "verified_at": None,
        },
        {
            "key": "refunded_order",
            "id": 4,
            "order_no": "EVALORD0004",
            "voucher_code": "81000004",
            "user_id": USER_ID,
            "status": ORDER_REFUNDED,
            "verified_at": None,
        },
        {
            "key": "foreign_order",
            "id": 5,
            "order_no": "EVALORD0005",
            "voucher_code": "81000005",
            "user_id": OTHER_USER_ID,
            "status": ORDER_PAID,
            "verified_at": None,
        },
    ]
    order_numbers = {spec["key"]: spec["order_no"] for spec in order_specs}
    spec_by_key = {spec["key"]: spec for spec in order_specs}

    refund_records = [
        {
            "id": 1,
            "order_no": order_numbers["refunding_order"],
            "payment_id": spec_by_key["refunding_order"]["id"],
            "status": REFUND_STATUS_PROCESSING,
            "refunded_at": None,
        },
        {
            "id": 2,
            "order_no": order_numbers["refunded_order"],
            "payment_id": spec_by_key["refunded_order"]["id"],
            "status": REFUND_STATUS_DONE,
            "refunded_at": refunded_at,
        },
    ]
    refund_by_order = {record["order_no"]: record for record in refund_records}

    merchant_order_rows = []
    admin_order_index_rows = []
    for spec in order_specs:
        refund = refund_by_order.get(spec["order_no"])
        refund_status = refund["status"] if refund else None
        refund_reason = REFUND_REASON_USER_CANCEL if refund else None
        refund_time = refund["refunded_at"] if refund else None
        merchant_order_rows.append(
            (
                spec["order_no"],
                MERCHANT_ID,
                spec["user_id"],
                PRODUCT_TITLE,
                1,
                None,
                ORIGINAL_AMOUNT,
                DISCOUNT_AMOUNT,
                PAY_AMOUNT,
                spec["status"],
                refund_status,
                refund_reason,
                order_created,
                paid_at,
                spec["verified_at"],
                refund_time,
                updated_at,
                updated_at,
            )
        )
        admin_order_index_rows.append(
            (
                spec["order_no"],
                spec["user_id"],
                MERCHANT_ID,
                PRODUCT_TITLE,
                1,
                PAY_AMOUNT,
                spec["status"],
                refund_status,
                refund_reason,
                None,
                order_created,
                paid_at,
                spec["verified_at"],
                None,
                refund_time,
                updated_at,
            )
        )

    verified = spec_by_key["verified_order"]

    try:
        conn.begin()
        with conn.cursor() as cursor:
            _insert(
                cursor,
                "user",
                (
                    "id",
                    "phone",
                    "nickname",
                    "password_hash",
                    "status",
                    "is_admin",
                    "created_at",
                    "updated_at",
                ),
                [
                    (
                        USER_ID,
                        "13800001001",
                        "评测用户",
                        PASSWORD_HASH,
                        0,
                        0,
                        user_created,
                        user_created,
                    ),
                    (
                        OTHER_USER_ID,
                        "13800001002",
                        "其他用户",
                        PASSWORD_HASH,
                        0,
                        0,
                        user_created,
                        user_created,
                    ),
                ],
            )
            _insert(
                cursor,
                "merchant_staff",
                (
                    "id",
                    "merchant_id",
                    "phone",
                    "name",
                    "role",
                    "password_hash",
                    "status",
                    "created_at",
                    "updated_at",
                ),
                [
                    (
                        STAFF_ID,
                        MERCHANT_ID,
                        "13800002001",
                        "评测店长",
                        1,
                        PASSWORD_HASH,
                        0,
                        merchant_created,
                        merchant_created,
                    )
                ],
            )
            _insert(
                cursor,
                "merchant",
                (
                    "id",
                    "name",
                    "category",
                    "address",
                    "phone",
                    "business_hours",
                    "latitude",
                    "longitude",
                    "tags",
                    "avg_price",
                    "rating",
                    "has_private_room",
                    "metro_distance_m",
                    "spicy_level",
                    "status",
                    "open_status",
                    "audit_status",
                    "audit_remark",
                    "audit_at",
                    "commission_rate",
                    "created_at",
                    "updated_at",
                ),
                [
                    (
                        MERCHANT_ID,
                        "评测火锅店",
                        "火锅",
                        "北京市朝阳区评测路 1 号",
                        "010-60000001",
                        "10:00-22:00",
                        Decimal("39.908800"),
                        Decimal("116.460600"),
                        "评测,地铁",
                        Decimal("98.00"),
                        Decimal("4.8"),
                        1,
                        200,
                        2,
                        1,
                        1,
                        MERCHANT_AUDIT_APPROVED,
                        None,
                        merchant_created,
                        None,
                        merchant_created,
                        merchant_created,
                    )
                ],
            )
            _insert(
                cursor,
                "product",
                (
                    "id",
                    "merchant_id",
                    "title",
                    "description",
                    "original_price",
                    "sale_price",
                    "stock",
                    "sold_count",
                    "status",
                    "created_at",
                    "updated_at",
                ),
                [
                    (
                        PRODUCT_ID,
                        MERCHANT_ID,
                        PRODUCT_TITLE,
                        "评测专用双人套餐",
                        ORIGINAL_AMOUNT,
                        Decimal("98.00"),
                        100,
                        0,
                        1,
                        merchant_created,
                        merchant_created,
                    )
                ],
            )
            _insert(
                cursor,
                "coupon_template",
                (
                    "id",
                    "merchant_id",
                    "title",
                    "threshold_amount",
                    "discount_amount",
                    "total_count",
                    "issued_count",
                    "per_user_limit",
                    "valid_days",
                    "status",
                    "sale_mode",
                    "start_at",
                    "end_at",
                    "created_at",
                ),
                [
                    (
                        1,
                        MERCHANT_ID,
                        "评测商户满100减20",
                        Decimal("100.00"),
                        Decimal("20.00"),
                        100,
                        1,
                        1,
                        30,
                        1,
                        1,
                        None,
                        None,
                        merchant_created,
                    )
                ],
            )
            _insert(
                cursor,
                "user_coupon",
                (
                    "id",
                    "user_id",
                    "template_id",
                    "merchant_id",
                    "threshold_amount",
                    "discount_amount",
                    "status",
                    "order_no",
                    "task_id",
                    "root_task_id",
                    "batch_no",
                    "expire_at",
                    "created_at",
                    "used_at",
                ),
                [
                    (
                        1,
                        USER_ID,
                        1,
                        MERCHANT_ID,
                        Decimal("100.00"),
                        Decimal("20.00"),
                        USER_COUPON_UNUSED,
                        None,
                        None,
                        None,
                        None,
                        coupon_expire,
                        merchant_created,
                        None,
                    )
                ],
            )
            _insert(
                cursor,
                "orders",
                (
                    "id",
                    "order_no",
                    "user_id",
                    "merchant_id",
                    "product_id",
                    "product_title",
                    "quantity",
                    "items_json",
                    "original_amount",
                    "discount_amount",
                    "pay_amount",
                    "user_coupon_id",
                    "request_id",
                    "voucher_code",
                    "status",
                    "pay_deadline",
                    "paid_at",
                    "verified_at",
                    "closed_at",
                    "created_at",
                    "updated_at",
                ),
                [
                    (
                        spec["id"],
                        spec["order_no"],
                        spec["user_id"],
                        MERCHANT_ID,
                        PRODUCT_ID,
                        PRODUCT_TITLE,
                        1,
                        None,
                        ORIGINAL_AMOUNT,
                        DISCOUNT_AMOUNT,
                        PAY_AMOUNT,
                        None,
                        f"eval-req-{spec['id']:04d}",
                        spec["voucher_code"],
                        spec["status"],
                        pay_deadline,
                        paid_at,
                        spec["verified_at"],
                        None,
                        order_created,
                        updated_at,
                    )
                    for spec in order_specs
                ],
            )
            _insert(
                cursor,
                "payment_record",
                (
                    "id",
                    "order_no",
                    "channel",
                    "channel_trade_no",
                    "amount",
                    "status",
                    "created_at",
                ),
                [
                    (
                        spec["id"],
                        spec["order_no"],
                        "MOCK",
                        f"MOCK-EVAL-{spec['id']:04d}",
                        PAY_AMOUNT,
                        PAYMENT_STATUS_OK,
                        payment_created,
                    )
                    for spec in order_specs
                ],
            )
            _insert(
                cursor,
                "payment_refund",
                (
                    "id",
                    "order_no",
                    "payment_id",
                    "channel",
                    "amount",
                    "reason",
                    "status",
                    "retry_count",
                    "query_count",
                    "settle_fail_count",
                    "next_check_at",
                    "last_error",
                    "refunded_at",
                    "created_at",
                    "updated_at",
                ),
                [
                    (
                        record["id"],
                        record["order_no"],
                        record["payment_id"],
                        "MOCK",
                        PAY_AMOUNT,
                        REFUND_REASON_USER_CANCEL,
                        record["status"],
                        1,
                        0,
                        0,
                        None,
                        None,
                        record["refunded_at"],
                        refund_created,
                        record["refunded_at"] or refund_created,
                    )
                    for record in refund_records
                ],
            )
            _insert(
                cursor,
                "order_after_sale",
                (
                    "id",
                    "order_no",
                    "user_id",
                    "merchant_id",
                    "refund_id",
                    "reason_code",
                    "reason_text",
                    "created_at",
                    "updated_at",
                ),
                [
                    (
                        1,
                        order_numbers["refunding_order"],
                        USER_ID,
                        MERCHANT_ID,
                        refund_records[0]["id"],
                        AFTER_SALE_NOT_WANT,
                        "临时有事",
                        refund_created,
                        refund_created,
                    ),
                    (
                        2,
                        order_numbers["refunded_order"],
                        USER_ID,
                        MERCHANT_ID,
                        refund_records[1]["id"],
                        AFTER_SALE_PLAN_CHANGED,
                        "行程变更",
                        refund_created,
                        refunded_at,
                    ),
                ],
            )
            _insert(
                cursor,
                "order_voucher_route",
                ("voucher_code", "user_id", "order_no"),
                [
                    (spec["voucher_code"], spec["user_id"], spec["order_no"])
                    for spec in order_specs
                ],
            )
            _insert(
                cursor,
                "order_verification",
                (
                    "id",
                    "order_no",
                    "merchant_id",
                    "staff_id",
                    "verified_at",
                    "voucher_code",
                    "product_title",
                    "quantity",
                    "pay_amount",
                    "paid_at",
                    "created_at",
                ),
                [
                    (
                        1,
                        verified["order_no"],
                        MERCHANT_ID,
                        STAFF_ID,
                        verified_at,
                        verified["voucher_code"],
                        PRODUCT_TITLE,
                        1,
                        PAY_AMOUNT,
                        paid_at,
                        verified_at,
                    )
                ],
            )
            _insert(
                cursor,
                "merchant_verification",
                (
                    "order_no",
                    "merchant_id",
                    "staff_id",
                    "verified_at",
                    "voucher_code",
                    "product_title",
                    "quantity",
                    "pay_amount",
                    "paid_at",
                    "synced_at",
                ),
                [
                    (
                        verified["order_no"],
                        MERCHANT_ID,
                        STAFF_ID,
                        verified_at,
                        verified["voucher_code"],
                        PRODUCT_TITLE,
                        1,
                        PAY_AMOUNT,
                        paid_at,
                        updated_at,
                    )
                ],
            )
            _insert(
                cursor,
                "merchant_order",
                (
                    "order_no",
                    "merchant_id",
                    "user_id",
                    "product_title",
                    "quantity",
                    "items_json",
                    "original_amount",
                    "discount_amount",
                    "pay_amount",
                    "order_status",
                    "refund_status",
                    "refund_reason",
                    "created_at",
                    "paid_at",
                    "verified_at",
                    "refunded_at",
                    "synced_at",
                    "updated_at",
                ),
                merchant_order_rows,
            )
            _insert(
                cursor,
                "admin_order_index",
                (
                    "order_no",
                    "user_id",
                    "merchant_id",
                    "product_title",
                    "quantity",
                    "pay_amount",
                    "order_status",
                    "refund_status",
                    "refund_reason",
                    "items_json",
                    "created_at",
                    "paid_at",
                    "verified_at",
                    "closed_at",
                    "refunded_at",
                    "updated_at",
                ),
                admin_order_index_rows,
            )
        conn.commit()
    except BaseException:
        conn.rollback()
        raise

    return {
        "userId": USER_ID,
        "otherUserId": OTHER_USER_ID,
        "orders": order_numbers,
    }


def seed_distinct_orders(conn: Any) -> dict[str, Any]:
    """把五笔订单的套餐标题改成不同餐品，便于验证“昨天买的火锅套餐”这类指代。"""
    titles = {
        "EVALORD0001": "火锅双人餐",
        "EVALORD0002": "烤肉双人餐",
        "EVALORD0003": "海鲜双人餐",
        "EVALORD0004": "日料双人餐",
        "EVALORD0005": "寿司套餐",
    }
    try:
        conn.begin()
        with conn.cursor() as cursor:
            for order_no, title in titles.items():
                for table in ("orders", "merchant_order", "admin_order_index"):
                    cursor.execute(
                        f"UPDATE `{table}` SET product_title = %s WHERE order_no = %s",
                        (title, order_no),
                    )
                for table in ("order_verification", "merchant_verification"):
                    cursor.execute(
                        f"UPDATE `{table}` SET product_title = %s WHERE order_no = %s",
                        (title, order_no),
                    )
        conn.commit()
    except BaseException:
        conn.rollback()
        raise
    return {"distinctOrderTitles": titles}


def seed_catalog(conn: Any) -> dict[str, Any]:
    """追加两家不同品类、不同价位的商家和套餐，供多轮指代与对比场景使用。"""
    created = datetime.combine(date.today() - timedelta(days=18), time(9, 0))
    merchant_specs = [
        {
            "key": "bbq",
            "id": 2,
            "name": "评测烧烤店",
            "category": "烧烤",
            "address": "北京市朝阳区评测路 2 号",
            "phone": "010-60000002",
            "hours": "17:00-02:00",
            "tags": "评测,夜宵",
            "avg_price": Decimal("88.00"),
            "rating": Decimal("4.6"),
        },
        {
            "key": "japanese",
            "id": 3,
            "name": "评测日料店",
            "category": "日料",
            "address": "北京市朝阳区评测路 3 号",
            "phone": "010-60000003",
            "hours": "11:00-22:00",
            "tags": "评测,安静",
            "avg_price": Decimal("158.00"),
            "rating": Decimal("4.9"),
        },
    ]
    product_specs = [
        {
            "key": "bbq",
            "id": 2,
            "merchant_id": 2,
            "title": "评测烧烤双人餐",
            "original": Decimal("88.00"),
            "price": Decimal("68.00"),
        },
        {
            "key": "japanese",
            "id": 3,
            "merchant_id": 3,
            "title": "评测日料双人餐",
            "original": Decimal("198.00"),
            "price": Decimal("158.00"),
        },
    ]
    try:
        conn.begin()
        with conn.cursor() as cursor:
            _insert(
                cursor,
                "merchant_staff",
                (
                    "id",
                    "merchant_id",
                    "phone",
                    "name",
                    "role",
                    "password_hash",
                    "status",
                    "created_at",
                    "updated_at",
                ),
                [
                    (
                        spec["id"],
                        spec["id"],
                        f"1380000200{spec['id']}",
                        spec["name"],
                        1,
                        PASSWORD_HASH,
                        0,
                        created,
                        created,
                    )
                    for spec in merchant_specs
                ],
            )
            _insert(
                cursor,
                "merchant",
                (
                    "id",
                    "name",
                    "category",
                    "address",
                    "phone",
                    "business_hours",
                    "latitude",
                    "longitude",
                    "tags",
                    "avg_price",
                    "rating",
                    "has_private_room",
                    "metro_distance_m",
                    "spicy_level",
                    "status",
                    "open_status",
                    "audit_status",
                    "audit_remark",
                    "audit_at",
                    "commission_rate",
                    "created_at",
                    "updated_at",
                ),
                [
                    (
                        spec["id"],
                        spec["name"],
                        spec["category"],
                        spec["address"],
                        spec["phone"],
                        spec["hours"],
                        Decimal("39.908800"),
                        Decimal("116.460600"),
                        spec["tags"],
                        spec["avg_price"],
                        spec["rating"],
                        1,
                        180,
                        1,
                        1,
                        1,
                        MERCHANT_AUDIT_APPROVED,
                        None,
                        created,
                        None,
                        created,
                        created,
                    )
                    for spec in merchant_specs
                ],
            )
            _insert(
                cursor,
                "product",
                (
                    "id",
                    "merchant_id",
                    "title",
                    "description",
                    "original_price",
                    "sale_price",
                    "stock",
                    "sold_count",
                    "status",
                    "created_at",
                    "updated_at",
                ),
                [
                    (
                        spec["id"],
                        spec["merchant_id"],
                        spec["title"],
                        f"{spec['title']}（评测专用）",
                        spec["original"],
                        spec["price"],
                        100,
                        0,
                        1,
                        created,
                        created,
                    )
                    for spec in product_specs
                ],
            )
        conn.commit()
    except BaseException:
        conn.rollback()
        raise
    return {
        "merchantIds": {spec["key"]: spec["id"] for spec in merchant_specs},
        "productIds": {spec["key"]: spec["id"] for spec in product_specs},
        "productTitles": {spec["key"]: spec["title"] for spec in product_specs},
    }
