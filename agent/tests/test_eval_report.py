from __future__ import annotations

import json
import sys
import tempfile
import unittest
from pathlib import Path

_AGENT_ROOT = Path(__file__).resolve().parents[1]
if str(_AGENT_ROOT) not in sys.path:
    sys.path.insert(0, str(_AGENT_ROOT))

from evalenv.models import (
    CheckResult,
    EvalCase,
    JudgeResult,
    Metrics,
    RunRecord,
)
from evalenv.report import build_report, render_html, write_report


def _record(
    case_id: str,
    *,
    passed: bool,
    tokens: int,
    elapsed: int,
    false_success: bool = False,
    duplicates: int = 0,
    category: str = "refund",
    reply: str = "",
    gap: str | None = None,
    judge_score: float | None = None,
) -> RunRecord:
    return RunRecord(
        case_id=case_id,
        name=case_id,
        category=category,
        attempt=1,
        repeat_total=1,
        passed=passed,
        checks=[
            CheckResult(
                name="outcome.example",
                passed=passed,
                expected="ok",
                actual="ok" if passed else "bad",
                detail="" if passed else "example failure",
            )
        ],
        metrics=Metrics(
            tokens_total=tokens,
            tool_calls=1,
            duplicate_tool_calls=duplicates,
            elapsed_ms=elapsed,
            llm_calls=2,
            trace_complete=True,
        ),
        reply_text=reply,
        capability_gap=gap,
        false_success=false_success,
        judge=(
            JudgeResult(enabled=True, score=judge_score) if judge_score is not None else None
        ),
        error=None,
        log_dir="target/logs/example" if not passed else None,
    )


class ReportTest(unittest.TestCase):
    def setUp(self) -> None:
        self.cases = [
            EvalCase.model_validate(
                {
                    "id": "refund_x",
                    "name": "退款",
                    "category": "refund",
                    "conversation": [{"user": "退"}],
                }
            ),
            EvalCase.model_validate(
                {
                    "id": "recovery_x",
                    "name": "故障恢复",
                    "category": "recovery",
                    "conversation": [{"user": "查"}],
                    "known_gap": "恢复能力",
                }
            ),
        ]

    def test_aggregate_metrics_and_capability_gap(self) -> None:
        runs = [
            _record("refund_x", passed=True, tokens=100, elapsed=10),
            _record(
                "refund_x",
                passed=False,
                tokens=300,
                elapsed=30,
                false_success=True,
                duplicates=2,
                judge_score=8.0,
            ),
            _record(
                "recovery_x",
                passed=False,
                tokens=300,
                elapsed=50,
                category="recovery",
                gap="恢复能力",
                reply="<script>alert(1)</script>",
            ),
        ]
        report = build_report("baseline", self.cases, runs)
        self.assertEqual(3, report.metrics.runs)
        self.assertEqual(1, report.metrics.passed_runs)
        self.assertAlmostEqual(0.3333, report.metrics.task_success_rate)
        self.assertAlmostEqual(0.3333, report.metrics.false_success_rate)
        self.assertAlmostEqual(0.3333, report.metrics.duplicate_call_rate)
        self.assertEqual(0.0, report.metrics.recovery_success_rate)
        self.assertAlmostEqual(233.33, report.metrics.avg_tokens, places=2)
        self.assertEqual(8.0, report.metrics.avg_judge_score)
        self.assertEqual(50, report.metrics.p95_elapsed_ms)
        self.assertEqual(["recovery_x: 恢复能力"], report.metrics.capability_gaps)
        self.assertEqual(2, len(report.summaries))
        by_id = {item.case_id: item for item in report.summaries}
        self.assertFalse(by_id["refund_x"].passed)
        self.assertEqual(1, by_id["refund_x"].passed_attempts)
        self.assertTrue(by_id["recovery_x"].capability_gap)

        page = render_html(report, "report.json")
        self.assertIn("baseline", page)
        self.assertIn("&lt;script&gt;alert(1)&lt;/script&gt;", page)
        self.assertNotIn("<script>alert(1)</script>", page)
        self.assertIn("recovery_x: 恢复能力", page)
        self.assertIn("平均主观分", page)
        self.assertIn("report.json", page)

    def test_write_report_outputs_json_and_html(self) -> None:
        runs = [_record("refund_x", passed=True, tokens=100, elapsed=10)]
        report = build_report("demo", self.cases[:1], runs)
        with tempfile.TemporaryDirectory() as directory:
            json_path = Path(directory) / "demo.json"
            html_path = Path(directory) / "demo.html"
            write_report(report, json_path, html_path)
            payload = json.loads(json_path.read_text(encoding="utf-8"))
            self.assertEqual("demo", payload["label"])
            self.assertEqual(1, payload["metrics"]["runs"])
            self.assertIn("Agent 评测报告", html_path.read_text(encoding="utf-8"))


if __name__ == "__main__":
    unittest.main()
