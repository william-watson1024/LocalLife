"""P0-4A real Docker integration test; opt in with LL_EVAL_DOCKER=1."""
from __future__ import annotations

import os
import subprocess
import sys
import unittest
from decimal import Decimal
from pathlib import Path
import redis
from pymysql.err import IntegrityError

_AGENT_ROOT = Path(__file__).resolve().parents[1]
if str(_AGENT_ROOT) not in sys.path:
    sys.path.insert(0, str(_AGENT_ROOT))
from evalenv import EvalStack, fixtures

_TABLES = (
    "user", "merchant_staff", "merchant", "product", "coupon_template",
    "user_coupon", "orders", "payment_record", "payment_refund",
    "order_after_sale", "order_voucher_route", "order_verification",
    "merchant_verification", "merchant_order", "admin_order_index",
)

def _snapshot(conn):
    result = {}
    with conn.cursor() as cur:
        for table in _TABLES:
            cur.execute(f"SELECT * FROM `{table}` ORDER BY 1")
            result[table] = cur.fetchall()
    return result

def _docker(*args: str) -> str:
    completed = subprocess.run(
        ["docker", *args], capture_output=True, text=True, check=True
    )
    return completed.stdout.strip()

@unittest.skipUnless(
    os.environ.get("LL_EVAL_DOCKER") == "1", "set LL_EVAL_DOCKER=1"
)
class EvalDockerTest(unittest.TestCase):
    def test_ephemeral_stack_redis_mysql_seed_and_cleanup(self) -> None:
        class BodyFailure(RuntimeError):
            pass
        project = ""
        with self.assertRaises(BodyFailure):
            with EvalStack() as stack:
                project = stack.project
                client = redis.Redis.from_url(stack.redis_url)
                try:
                    self.assertTrue(client.ping())
                    self.assertEqual(0, client.dbsize())
                finally:
                    client.close()
                conn = stack.connect()
                try:
                    with conn.cursor() as cur:
                        for table in _TABLES:
                            cur.execute(f"SELECT COUNT(*) AS n FROM `{table}`")
                            self.assertEqual(0, cur.fetchone()["n"], table)
                    result = fixtures.seed(conn)
                    orders = result["orders"]
                    expected = {
                        orders["paid_unused_order"]: (20, 1, None, None, 1001),
                        orders["verified_order"]: (60, 1, None, None, 1001),
                        orders["refunding_order"]: (70, 1, 3, "NOT_WANT", 1001),
                        orders["refunded_order"]: (80, 1, 1, "PLAN_CHANGED", 1001),
                        orders["foreign_order"]: (20, 1, None, None, 1002),
                    }
                    with conn.cursor() as cur:
                        cur.execute(
                            "SELECT o.order_no, o.status, o.user_id, o.verified_at, "
                            "p.status AS pay_status, p.amount AS pay_amount, r.status AS refund_status, "
                            "r.refunded_at, s.reason_code FROM orders o "
                            "JOIN payment_record p ON p.order_no = o.order_no "
                            "LEFT JOIN payment_refund r ON r.order_no = o.order_no AND r.payment_id = p.id "
                            "LEFT JOIN order_after_sale s ON s.order_no = o.order_no AND s.refund_id = r.id "
                            "WHERE o.order_no IN (%s, %s, %s, %s, %s)",
                            tuple(orders.values()),
                        )
                        rows = {row["order_no"]: row for row in cur.fetchall()}
                    self.assertEqual(set(expected), set(rows))
                    for order_no, spec in expected.items():
                        row = rows[order_no]
                        self.assertEqual(spec, (
                            row["status"], row["pay_status"], row["refund_status"],
                            row["reason_code"], row["user_id"],
                        ))
                    self.assertTrue(all(r["pay_amount"] == Decimal("98.00") for r in rows.values()))
                    self.assertEqual({orders["verified_order"]}, {n for n, r in rows.items() if r["verified_at"]})
                    self.assertEqual({orders["refunded_order"]}, {n for n, r in rows.items() if r["refunded_at"]})
                    before = _snapshot(conn)
                    with self.assertRaises(IntegrityError):
                        fixtures.seed(conn)
                    self.assertEqual(before, _snapshot(conn))
                    raise BodyFailure("force context cleanup")
                finally:
                    conn.close()
        self.assertTrue(project)
        label = f"com.docker.compose.project={project}"
        self.assertEqual("", _docker("ps", "-aq", "--filter", f"label={label}"))
        self.assertEqual("", _docker("network", "ls", "-q", "--filter", f"label={label}"))
        self.assertEqual("", _docker("network", "ls", "-q", "--filter", f"name={project}"))
