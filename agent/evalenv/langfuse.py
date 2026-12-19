"""可选 Langfuse 导出：把评测回合、模型调用和工具调用写入公开 ingestion API。"""

from __future__ import annotations

import base64
import json
import uuid
from dataclasses import dataclass
from datetime import datetime, timezone
from typing import Any

import httpx

from .models import RunRecord


@dataclass
class LangfuseConfig:
    enabled: bool = False
    host: str = "https://cloud.langfuse.com"
    public_key: str = ""
    secret_key: str = ""
    environment: str = "eval"

    @property
    def usable(self) -> bool:
        return self.enabled and bool(self.public_key) and bool(self.secret_key)


class LangfuseExporter:
    def __init__(self, config: LangfuseConfig, model: str = "unknown") -> None:
        self._config = config
        self._model = model

    async def export(self, run: RunRecord) -> dict[str, Any]:
        if not self._config.usable:
            return {"exported": False, "error": None, "trace_id": None}
        trace_id = uuid.uuid4().hex
        started = run.started_at or _now()
        base = datetime.fromtimestamp(started, tz=timezone.utc)
        tag = json.dumps(
            {
                "attempt": run.attempt,
                "repeat_total": run.repeat_total,
                "passed": run.passed,
                "false_success": run.false_success,
                "capability_gap": run.capability_gap,
                "metrics": run.metrics.model_dump(),
            },
            ensure_ascii=False,
        )
        batch: list[dict[str, Any]] = [
            _event(
                "trace-create",
                {
                    "id": trace_id,
                    "timestamp": _iso(base),
                    "name": f"eval:{run.case_id}",
                    "userId": "eval-user",
                    "input": {"case_id": run.case_id, "attempt": run.attempt},
                    "output": run.reply_text,
                    "metadata": json.loads(tag),
                    "tags": ["p0-4", run.category, "pass" if run.passed else "fail"],
                    "environment": self._config.environment,
                },
            )
        ]
        for index, event in enumerate(run.events):
            if event.event != "trace":
                continue
            usage = event.data.get("usage") or {}
            batch.append(
                _event(
                    "generation-create",
                    {
                        "id": uuid.uuid4().hex,
                        "traceId": trace_id,
                        "name": f"llm.step.{event.data.get('step', 0)}",
                        "startTime": _iso(_offset(base, event.offset_ms)),
                        "endTime": _iso(
                            _offset(
                                base,
                                event.offset_ms
                                + max(1, _gap_to_next(run, index)),
                            )
                        ),
                        "model": self._model,
                        "input": {"final": event.data.get("final")},
                        "output": {
                            "toolCalls": [
                                {"name": call.get("name")}
                                for call in event.data.get("toolCalls", [])
                            ]
                        },
                        "usage": {
                            "promptTokens": usage.get("promptTokens", 0),
                            "completionTokens": usage.get("completionTokens", 0),
                            "totalTokens": usage.get("totalTokens", 0),
                        },
                    },
                )
            )
        end_offsets: dict[str, int] = {}
        for event in run.events:
            if event.event == "tool" and event.data.get("status") in {"ok", "error"}:
                end_offsets[str(event.data.get("callId") or "")] = event.offset_ms
        for tool in run.tools:
            start_offset = _tool_start_offset(run, tool.call_id)
            batch.append(
                _event(
                    "span-create",
                    {
                        "id": uuid.uuid4().hex,
                        "traceId": trace_id,
                        "name": f"tool.{tool.name}",
                        "startTime": _iso(_offset(base, start_offset)),
                        "endTime": _iso(
                            _offset(
                                base,
                                max(start_offset, end_offsets.get(tool.call_id, start_offset)),
                            )
                        ),
                        "input": tool.arguments if tool.arguments is not None else tool.raw_arguments,
                        "output": tool.summary,
                        "metadata": {
                            "status": tool.status,
                            "duplicate": tool.duplicate,
                            "turn": tool.turn,
                        },
                    },
                )
            )
        try:
            token = base64.b64encode(
                f"{self._config.public_key}:{self._config.secret_key}".encode()
            ).decode()
            async with httpx.AsyncClient(
                base_url=self._config.host.rstrip("/"),
                timeout=15,
                trust_env=False,
            ) as client:
                response = await client.post(
                    "/api/public/ingestion",
                    headers={"Authorization": f"Basic {token}"},
                    json={"batch": batch},
                )
            if response.status_code not in {200, 207}:
                return {
                    "exported": False,
                    "error": f"langfuse HTTP {response.status_code}",
                    "trace_id": trace_id,
                }
            payload = response.json()
            if response.status_code == 207 and payload.get("errors"):
                return {
                    "exported": False,
                    "error": f"langfuse partial errors: {len(payload['errors'])}",
                    "trace_id": trace_id,
                }
            return {"exported": True, "error": None, "trace_id": trace_id}
        except Exception as exc:  # noqa: BLE001 - 观测失败不影响评测结论
            return {
                "exported": False,
                "error": f"langfuse {type(exc).__name__}",
                "trace_id": trace_id,
            }


def _event(event_type: str, body: dict[str, Any]) -> dict[str, Any]:
    return {
        "id": uuid.uuid4().hex,
        "type": event_type,
        "timestamp": _now_iso(),
        "body": body,
    }


def _tool_start_offset(run: RunRecord, call_id: str) -> int:
    for event in run.events:
        if (
            event.event == "tool"
            and event.data.get("callId") == call_id
            and event.data.get("status") == "start"
        ):
            return event.offset_ms
    return 0


def _gap_to_next(run: RunRecord, index: int) -> int:
    for event in run.events[index + 1 :]:
        return max(1, event.offset_ms - run.events[index].offset_ms)
    return 1


def _now() -> float:
    return datetime.now(tz=timezone.utc).timestamp()


def _now_iso() -> str:
    return _iso(datetime.now(tz=timezone.utc))


def _offset(base: datetime, milliseconds: int) -> datetime:
    return datetime.fromtimestamp(base.timestamp() + milliseconds / 1000, tz=timezone.utc)


def _iso(value: datetime) -> str:
    return value.astimezone(timezone.utc).isoformat().replace("+00:00", "Z")
