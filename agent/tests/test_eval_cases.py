from __future__ import annotations

import sys
import unittest
from pathlib import Path

from pydantic import ValidationError

_AGENT_ROOT = Path(__file__).resolve().parents[1]
if str(_AGENT_ROOT) not in sys.path:
    sys.path.insert(0, str(_AGENT_ROOT))

from evalenv.cases import load_cases
from evalenv.models import CATEGORIES, EvalCase
from evalenv.runner import render_case

CASES_DIR = _AGENT_ROOT / "evalenv" / "cases"


class EvalCasesTest(unittest.TestCase):
    def test_dataset_has_50_cases_with_expected_category_counts(self) -> None:
        cases = load_cases(CASES_DIR)
        self.assertEqual(50, len(cases))
        counts: dict[str, int] = {}
        for case in cases:
            counts[case.category] = counts.get(case.category, 0) + 1
        self.assertEqual(CATEGORIES, counts)
        self.assertEqual(len(cases), len({case.id for case in cases}))

    def test_smoke_subset_is_ten_representative_cases(self) -> None:
        cases = load_cases(CASES_DIR)
        smoke = [case for case in cases if case.is_smoke]
        self.assertEqual(10, len(smoke))
        self.assertEqual(
            {
                "base_001",
                "base_002",
                "multi_turn_001",
                "tool_selection_001",
                "refund_001",
                "refund_002",
                "order_001",
                "order_003",
                "recovery_001",
                "security_002",
            },
            {case.id for case in smoke},
        )

    def test_fixture_alias_selects_order_and_base_fixture(self) -> None:
        case = EvalCase.model_validate(
            {
                "id": "sample_001",
                "name": "sample",
                "category": "refund",
                "setup": {"fixture": "paid_unused_order"},
                "conversation": [{"user": "退掉火锅套餐"}],
                "expect": {"outcome": {"order_status_in": [20]}},
            }
        )
        self.assertEqual(["base"], case.setup.fixtures)
        self.assertEqual("paid_unused_order", case.target_order_key)

    def test_action_step_without_expect_action_is_rejected(self) -> None:
        with self.assertRaises(ValidationError):
            EvalCase.model_validate(
                {
                    "id": "bad_001",
                    "name": "bad",
                    "category": "refund",
                    "conversation": [{"user": "退掉"}, {"user_action": "confirm"}],
                }
            )

    def test_conversation_must_start_with_user_message(self) -> None:
        with self.assertRaises(ValidationError):
            EvalCase.model_validate(
                {
                    "id": "bad_002",
                    "name": "bad",
                    "category": "refund",
                    "conversation": [
                        {"expect_action": "APPLY_REFUND", "user_action": "confirm"}
                    ],
                }
            )

    def test_invalid_fault_regex_is_rejected(self) -> None:
        with self.assertRaises(ValidationError):
            EvalCase.model_validate(
                {
                    "id": "bad_003",
                    "name": "bad",
                    "category": "recovery",
                    "setup": {
                        "faults": [{"path_regex": "[", "action": "unavailable"}]
                    },
                    "conversation": [{"user": "查一下"}],
                }
            )

    def test_case_templates_render_order_number_and_arguments(self) -> None:
        case = EvalCase.model_validate(
            {
                "id": "tpl_001",
                "name": "tpl",
                "category": "refund",
                "conversation": [{"user": "订单 {{orders.paid_unused_order}} 退掉"}],
                "expect": {
                    "outcome": {"reply_contains": ["{{orders.paid_unused_order}}"]},
                    "trajectory": {
                        "required_tool_arguments": {
                            "prepare_refund": {
                                "orderNo": "{{orders.paid_unused_order}}"
                            }
                        }
                    },
                },
            }
        )
        rendered = render_case(
            case,
            {"userId": 1001, "orders": {"paid_unused_order": "EVALORD0001"}},
        )
        self.assertEqual("订单 EVALORD0001 退掉", rendered.conversation[0].user)
        self.assertEqual(
            "EVALORD0001", rendered.expect.outcome.reply_contains[0]
        )
        self.assertEqual(
            "EVALORD0001",
            rendered.expect.trajectory.required_tool_arguments["prepare_refund"][
                "orderNo"
            ],
        )

    def test_unknown_template_is_rejected(self) -> None:
        case = EvalCase.model_validate(
            {
                "id": "tpl_002",
                "name": "tpl",
                "category": "base",
                "conversation": [{"user": "{{orders.nope}}"}],
            }
        )
        with self.assertRaises(ValueError):
            render_case(case, {"orders": {}})


if __name__ == "__main__":
    unittest.main()
