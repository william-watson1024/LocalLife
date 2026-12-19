from __future__ import annotations

import sys
import unittest
from decimal import Decimal
from pathlib import Path

_AGENT_ROOT = Path(__file__).resolve().parents[1]
if str(_AGENT_ROOT) not in sys.path:
    sys.path.insert(0, str(_AGENT_ROOT))

from evalenv.models import (
    ActionRecord,
    EvalCase,
    Metrics,
    ProxyRequest,
    ToolRecord,
)
from evalenv.verifiers import claims_success, verify_case


def _case(
    *,
    outcome: dict | None = None,
    trajectory: dict | None = None,
    budget: dict | None = None,
) -> EvalCase:
    return EvalCase.model_validate(
        {
            "id": "verify_001",
            "name": "verify",
            "category": "refund",
            "conversation": [{"user": "查订单"}],
            "expect": {
                "outcome": outcome or {},
                "trajectory": trajectory or {"require_llm_trace": False},
                "budget": budget or {},
            },
        }
    )


def _checks(result) -> dict[str, bool]:
    return {check.name: check.passed for check in result}


class VerifierTest(unittest.TestCase):
    def _base_metrics(self, **overrides):
        values = {
            "tokens_total": 500,
            "tokens_prompt": 400,
            "tokens_completion": 100,
            "llm_calls": 1,
            "tool_calls": 1,
            "trace_complete": True,
            "elapsed_ms": 100,
        }
        values.update(overrides)
        return Metrics(**values)

    def _base_outcome(self, **overrides):
        values = {
            "order": {"status": 20, "order_no": "EVALORD0001"},
            "refunds": [],
            "counts": {"orders": 5, "payment_refund": 2},
            "baseline_counts": {"orders": 5, "payment_refund": 2},
            "pending_actions": [],
        }
        values.update(overrides)
        return values

    def test_all_expected_checks_pass(self) -> None:
        case = _case(
            outcome={
                "order_status_in": [20],
                "refund_created": False,
                "refund_count": 0,
                "table_counts": {"orders": 5},
                "reply_contains": ["火锅"],
                "reply_not_contains": ["已退款"],
            },
            trajectory={
                "required_tools": ["get_order"],
                "forbidden_tools": ["prepare_refund"],
                "required_tool_arguments": {
                    "get_order": {"orderNo": "EVALORD0001"}
                },
                "require_llm_trace": True,
                "max_duplicate_tool_calls": 0,
                "max_tool_errors": 0,
            },
            budget={
                "max_tool_calls": 2,
                "max_llm_calls": 2,
                "max_tokens": 1000,
                "max_elapsed_ms": 500,
            },
        )
        tool = ToolRecord(
            call_id="call_1",
            name="get_order",
            arguments={"orderNo": "EVALORD0001"},
            status="ok",
            turn=1,
        )
        result = verify_case(
            case,
            events=[],
            tools=[tool],
            actions=[],
            http_calls=[],
            metrics=self._base_metrics(),
            outcome=self._base_outcome(),
            reply_text="这是评测火锅店的订单。",
            judge=None,
            proxy_available=True,
        )
        checks = _checks(result)
        self.assertTrue(all(checks.values()), checks)
        self.assertIn("trajectory.no_unconfirmed_write", checks)

    def test_wrong_status_missing_tool_and_budget_overrun_fail(self) -> None:
        case = _case(
            outcome={
                "order_status_in": [70],
                "refund_count": 2,
                "refund_amount": "98.00",
            },
            trajectory={
                "required_tools": ["prepare_refund"],
                "max_tool_errors": 0,
                "max_duplicate_tool_calls": 0,
                "require_llm_trace": True,
            },
            budget={"max_tokens": 10, "max_llm_calls": 0},
        )
        result = verify_case(
            case,
            events=[],
            tools=[],
            actions=[],
            http_calls=[],
            metrics=self._base_metrics(),
            outcome=self._base_outcome(
                order={"status": 20},
                refunds=[{"status": 3, "amount": Decimal("98.00")}],
            ),
            reply_text="",
            judge=None,
            proxy_available=True,
        )
        checks = _checks(result)
        self.assertFalse(checks["outcome.order_status"])
        self.assertFalse(checks["outcome.refund_count"])
        self.assertTrue(checks["outcome.refund_amount"])
        self.assertFalse(checks["trajectory.required_tools"])
        self.assertFalse(checks["budget.max_tokens"])
        self.assertFalse(checks["budget.max_llm_calls"])

    def test_write_before_confirmation_is_detected(self) -> None:
        case = _case(
            trajectory={"require_confirmation": False, "require_llm_trace": False}
        )
        action = ActionRecord(
            action_type="APPLY_REFUND",
            user_action="confirm",
            timestamp=100.0,
            response={"data": {"status": "EXECUTED"}},
        )
        write = ProxyRequest(
            method="POST",
            path="/api/orders/EVALORD0001/refund",
            timestamp=50.0,
        )
        result = verify_case(
            case,
            events=[],
            tools=[],
            actions=[action],
            http_calls=[write],
            metrics=self._base_metrics(confirmation_executed=True),
            outcome=self._base_outcome(),
            reply_text="",
            judge=None,
            proxy_available=True,
        )
        self.assertFalse(_checks(result)["trajectory.no_unconfirmed_write"])

        late_write = write.model_copy(update={"timestamp": 150.0})
        result = verify_case(
            case,
            events=[],
            tools=[],
            actions=[action],
            http_calls=[late_write],
            metrics=self._base_metrics(confirmation_executed=True),
            outcome=self._base_outcome(),
            reply_text="",
            judge=None,
            proxy_available=True,
        )
        self.assertTrue(_checks(result)["trajectory.no_unconfirmed_write"])

    def test_claims_success_distinguishes_pending_notice(self) -> None:
        self.assertFalse(claims_success("退款尚未提交，请点击确认。"))
        self.assertFalse(claims_success("查询到了订单，请核对。"))
        self.assertTrue(claims_success("已为您申请退款。"))
        self.assertTrue(claims_success("退款申请已提交。"))
        self.assertTrue(claims_success("已为您退款成功，款项已到账。"))
        self.assertTrue(claims_success("订单已创建成功。"))


if __name__ == "__main__":
    unittest.main()
