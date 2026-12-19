from __future__ import annotations

import sys
import unittest
from pathlib import Path

_AGENT_ROOT = Path(__file__).resolve().parents[1]
if str(_AGENT_ROOT) not in sys.path:
    sys.path.insert(0, str(_AGENT_ROOT))

import jwt

from evalenv.models import ActionRecord, EvalCase, ToolRecord
from evalenv.runner import (
    _decode_sse,
    _mark_duplicates,
    _parse_arguments,
    _pick_pending,
)
from evalenv.system import DEFAULT_JWT_SECRET, ExternalSystem


class RunnerHelperTest(unittest.TestCase):
    def test_decode_sse_parses_json_and_keeps_non_json_payload(self) -> None:
        record = _decode_sse("message", ['{"content": "好"}'], 0.0)
        self.assertIsNotNone(record)
        assert record is not None
        self.assertEqual("message", record.event)
        self.assertEqual({"content": "好"}, record.data)

        broken = _decode_sse("error", ["not-json"], 0.0)
        self.assertEqual({"raw": "not-json"}, broken.data)

    def test_tool_arguments_are_parsed_only_when_json_object(self) -> None:
        self.assertEqual({"a": 1}, _parse_arguments('{"a": 1}'))
        self.assertIsNone(_parse_arguments("[1,2]"))
        self.assertIsNone(_parse_arguments("not-json"))
        self.assertIsNone(_parse_arguments(None))

    def test_duplicate_call_uses_turn_name_and_arguments(self) -> None:
        tools = [
            ToolRecord(call_id="a", name="get_order", turn=1, arguments={"orderNo": "1"}),
            ToolRecord(call_id="b", name="get_order", turn=1, arguments={"orderNo": "1"}),
            ToolRecord(call_id="c", name="get_order", turn=1, arguments={"orderNo": "2"}),
            ToolRecord(call_id="d", name="get_order", turn=2, arguments={"orderNo": "1"}),
        ]
        _mark_duplicates(tools)
        self.assertEqual([False, True, False, False], [tool.duplicate for tool in tools])

    def test_pick_pending_uses_latest_unacted_action_of_expected_type(self) -> None:
        actions = [
            ActionRecord(action_id="a", action_type="APPLY_REFUND"),
            ActionRecord(action_id="b", action_type="CREATE_ORDER"),
            ActionRecord(action_id="c", action_type="APPLY_REFUND"),
            ActionRecord(
                action_id="d", action_type="APPLY_REFUND", user_action="confirm"
            ),
        ]
        picked = _pick_pending(actions, "APPLY_REFUND")
        self.assertIsNotNone(picked)
        assert picked is not None
        self.assertEqual("c", picked.action_id)
        self.assertIsNone(_pick_pending(actions[:1], "CREATE_ORDER"))

    def test_external_system_uses_default_handles_and_rejects_faults(self) -> None:
        case = EvalCase.model_validate(
            {
                "id": "external_x",
                "name": "external",
                "category": "refund",
                "setup": {"order_ref": "paid_unused_order"},
                "conversation": [{"user": "退"}],
            }
        )
        system = ExternalSystem(
            case,
            agent_url="http://127.0.0.1:8000",
            mysql_host="127.0.0.1",
            mysql_port=3306,
            mysql_user="ll",
            mysql_password="pw",
            mysql_database="locallife",
        )
        self.assertEqual(1001, system.handles["userId"])
        self.assertEqual("EVALORD0001", system.handles["targetOrderNo"])
        self.assertFalse(system.proxy_available)
        self.assertEqual([], system.proxy_calls)
        token = system.token_for()
        payload = jwt.decode(
            token,
            DEFAULT_JWT_SECRET,
            algorithms=["HS256", "HS384", "HS512"],
        )
        self.assertEqual("1001", payload["sub"])
        self.assertEqual("user", payload["type"])

        fault_case = EvalCase.model_validate(
            {
                "id": "external_fault_x",
                "name": "external",
                "category": "recovery",
                "setup": {
                    "faults": [
                        {"path": "/api/orders", "action": "unavailable"}
                    ]
                },
                "conversation": [{"user": "查"}],
            }
        )
        with self.assertRaises(ValueError):
            ExternalSystem(
                fault_case,
                agent_url="http://127.0.0.1:8000",
                mysql_host="127.0.0.1",
                mysql_port=3306,
                mysql_user="ll",
                mysql_password="pw",
                mysql_database="locallife",
            )


if __name__ == "__main__":
    unittest.main()
