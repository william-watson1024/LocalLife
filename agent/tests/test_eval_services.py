from __future__ import annotations

import json
import sys
import threading
import time
import unittest
from contextlib import contextmanager
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from typing import Iterator

_AGENT_ROOT = Path(__file__).resolve().parents[1]
if str(_AGENT_ROOT) not in sys.path:
    sys.path.insert(0, str(_AGENT_ROOT))

from evalenv.judge import JudgeConfig, LlmJudge, _parse_json_object
from evalenv.langfuse import LangfuseConfig, LangfuseExporter
from evalenv.models import EvalCase, EventRecord, Metrics, RunRecord, ToolRecord


class _MockServer(ThreadingHTTPServer):
    daemon_threads = True
    requests: list[tuple[str, dict, str | None]]


class _Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, format: str, *args) -> None:  # noqa: A002
        return

    def do_POST(self) -> None:
        length = int(self.headers.get("Content-Length", "0") or "0")
        body = json.loads(self.rfile.read(length).decode("utf-8") or "{}")
        self.server.requests.append((self.path, body, self.headers.get("Authorization")))
        if self.path == "/chat/completions":
            content = json.dumps({"score": 8, "rationale": "意图清晰，未误报成功"})
            payload = {"choices": [{"message": {"content": content}}]}
            status = 200
        elif self.path == "/api/public/ingestion":
            payload = {"successes": [], "errors": []}
            status = 200
        else:
            payload = {"error": "not found"}
            status = 404
        raw = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(raw)))
        self.end_headers()
        self.wfile.write(raw)


@contextmanager
def mock_server() -> Iterator[tuple[str, _MockServer]]:
    server = _MockServer(("127.0.0.1", 0), _Handler)
    server.requests = []
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()
    try:
        yield f"http://127.0.0.1:{server.server_address[1]}", server
    finally:
        server.shutdown()
        server.server_close()
        thread.join(timeout=5)


class JudgeAndLangfuseTest(unittest.IsolatedAsyncioTestCase):
    async def test_judge_returns_score_without_affecting_deterministic_rules(self) -> None:
        case = EvalCase.model_validate(
            {
                "id": "judge_x",
                "name": "judge",
                "category": "refund",
                "conversation": [{"user": "退掉"}],
                "expect": {
                    "judge": {"enabled": True, "min_score": 6, "criteria": ["清晰"]}
                },
            }
        )
        with mock_server() as (url, server):
            result = await LlmJudge(
                JudgeConfig(
                    enabled=True,
                    api_key="test-key",
                    base_url=url,
                    model="test-model",
                )
            ).evaluate(case, [{"role": "user", "content": "退掉"}], "退款尚未提交。")
            self.assertEqual(8, result.score)
            self.assertTrue(result.passed)
            self.assertIn("意图", result.rationale)
            self.assertEqual("/chat/completions", server.requests[0][0])
            self.assertEqual("Bearer test-key", server.requests[0][2])

    async def test_judge_disabled_or_missing_key_returns_skip(self) -> None:
        case = EvalCase.model_validate(
            {
                "id": "judge_y",
                "name": "judge",
                "category": "refund",
                "conversation": [{"user": "退掉"}],
                "expect": {"judge": {"enabled": True}},
            }
        )
        disabled = await LlmJudge(JudgeConfig()).evaluate(case, [], "好")
        self.assertFalse(disabled.enabled)
        missing = await LlmJudge(JudgeConfig(enabled=True)).evaluate(case, [], "好")
        self.assertTrue(missing.enabled)
        self.assertIn("api key", missing.error or "")

    async def test_langfuse_ingestion_batch_and_auth(self) -> None:
        run = RunRecord(
            case_id="langfuse_x",
            name="langfuse",
            category="base",
            attempt=1,
            repeat_total=1,
            passed=True,
            metrics=Metrics(
                llm_calls=1,
                tokens_prompt=10,
                tokens_completion=5,
                tokens_total=15,
                trace_complete=True,
            ),
            events=[
                EventRecord(
                    event="trace",
                    data={
                        "step": 1,
                        "final": True,
                        "usage": {
                            "promptTokens": 10,
                            "completionTokens": 5,
                            "totalTokens": 15,
                        },
                        "toolCalls": [],
                    },
                    offset_ms=10,
                    turn=1,
                ),
                EventRecord(
                    event="tool",
                    data={"callId": "c1", "name": "get_order", "status": "start"},
                    offset_ms=20,
                    turn=1,
                ),
                EventRecord(
                    event="tool",
                    data={"callId": "c1", "name": "get_order", "status": "ok"},
                    offset_ms=30,
                    turn=1,
                ),
            ],
            tools=[
                ToolRecord(
                    call_id="c1",
                    name="get_order",
                    arguments={"orderNo": "EVALORD0001"},
                    status="ok",
                    turn=1,
                )
            ],
            reply_text="完成",
            started_at=time.time(),
        )
        with mock_server() as (url, server):
            result = await LangfuseExporter(
                LangfuseConfig(
                    enabled=True,
                    host=url,
                    public_key="pk",
                    secret_key="sk",
                ),
                model="test-model",
            ).export(run)
            self.assertTrue(result["exported"])
            self.assertTrue(result["trace_id"])
            path, body, auth = server.requests[0]
            self.assertEqual("/api/public/ingestion", path)
            self.assertTrue((auth or "").startswith("Basic "))
            types = [event["type"] for event in body["batch"]]
            self.assertEqual(1, types.count("trace-create"))
            self.assertEqual(1, types.count("generation-create"))
            self.assertEqual(1, types.count("span-create"))
            generation = next(
                event["body"] for event in body["batch"] if event["type"] == "generation-create"
            )
            self.assertEqual(
                {"promptTokens": 10, "completionTokens": 5, "totalTokens": 15},
                generation["usage"],
            )
            self.assertEqual("test-model", generation["model"])

    def test_parse_json_object_supports_fenced_output(self) -> None:
        self.assertEqual(
            {"score": 9}, _parse_json_object("```json\n{\"score\": 9}\n```")
        )
        self.assertEqual({"score": 7}, _parse_json_object("前缀 {\"score\": 7} 后缀"))


if __name__ == "__main__":
    unittest.main()
