"""异步评测 Runner：SSE 对话、确认模拟、数据库结果采集、校验与指标。"""

from __future__ import annotations

import asyncio
import json
import re
import shutil
import time
from collections import defaultdict
from dataclasses import dataclass, field
from datetime import date, datetime
from decimal import Decimal
from pathlib import Path
from typing import Any, Callable

import httpx

from .judge import JudgeConfig, LlmJudge
from .langfuse import LangfuseConfig, LangfuseExporter
from .models import (
    ActionRecord,
    CheckResult,
    EvalCase,
    EventRecord,
    JudgeResult,
    Metrics,
    ProxyRequest,
    RunRecord,
    ToolRecord,
)
from .system import DEFAULT_JWT_SECRET, ExternalSystem, ManagedSystem
from .verifiers import claims_success, verify_case

_TEMPLATE_RE = re.compile(r"\{\{\s*([A-Za-z0-9_.]+)\s*\}\}")


@dataclass
class EvalOptions:
    repo_root: Path = field(default_factory=lambda: Path(__file__).resolve().parents[2])
    output_dir: Path = field(default_factory=lambda: Path("target/eval-reports"))
    agent_python: str | None = None
    java_bin: str | None = None
    java_jar: Path | None = None
    request_timeout_seconds: float = 180.0
    concurrency: int = 1
    retain_success_logs: bool = False
    judge: JudgeConfig = field(default_factory=JudgeConfig)
    langfuse: LangfuseConfig = field(default_factory=LangfuseConfig)
    price_input_per_million: float = 0.0
    price_output_per_million: float = 0.0
    model: str = "deepseek-flash"
    external_agent_url: str | None = None
    external_jwt_secret: str = DEFAULT_JWT_SECRET
    external_mysql_host: str = "127.0.0.1"
    external_mysql_port: int = 3306
    external_mysql_user: str = "ll"
    external_mysql_password: str = ""
    external_mysql_database: str = "locallife"


@dataclass
class ChatResult:
    events: list[EventRecord]
    first_response_ms: int | None
    error: str | None = None
    error_event: bool = False


class EvalRunner:
    def __init__(self, options: EvalOptions) -> None:
        self.options = options

    async def run(
        self,
        cases: list[EvalCase],
        *,
        repeat_override: int | None = None,
        on_result: Callable[[RunRecord], None] | None = None,
    ) -> list[RunRecord]:
        if repeat_override is not None and repeat_override < 1:
            raise ValueError("repeat_override must be >= 1")
        semaphore = asyncio.Semaphore(max(1, self.options.concurrency))

        async def guarded(case: EvalCase, attempt: int, total: int) -> RunRecord:
            async with semaphore:
                record = await self._run_attempt(case, attempt, total)
                if on_result is not None:
                    on_result(record)
                return record

        jobs = []
        for case in cases:
            total = repeat_override if repeat_override is not None else case.repeat
            for attempt in range(1, total + 1):
                jobs.append(guarded(case, attempt, total))
        return list(await asyncio.gather(*jobs))

    async def _run_attempt(
        self, case: EvalCase, attempt: int, total: int
    ) -> RunRecord:
        external = self.options.external_agent_url is not None
        log_dir = (
            None
            if external
            else self.options.output_dir / "logs" / f"{case.id}-{attempt}"
        )
        if log_dir is not None:
            shutil.rmtree(log_dir, ignore_errors=True)
        system: ManagedSystem | ExternalSystem | None = None
        record: RunRecord | None = None
        cleanup_error: str | None = None
        try:
            if external:
                system = ExternalSystem(
                    case,
                    agent_url=self.options.external_agent_url or "",
                    mysql_host=self.options.external_mysql_host,
                    mysql_port=self.options.external_mysql_port,
                    mysql_user=self.options.external_mysql_user,
                    mysql_password=self.options.external_mysql_password,
                    mysql_database=self.options.external_mysql_database,
                    jwt_secret=self.options.external_jwt_secret,
                )
            else:
                system = ManagedSystem(
                    case,
                    repo_root=self.options.repo_root,
                    agent_python=self.options.agent_python,
                    java_bin=self.options.java_bin,
                    java_jar=self.options.java_jar,
                    log_dir=log_dir,
                )
            await asyncio.to_thread(system.start)
            record = await self._evaluate_running_system(
                system, case, attempt, total
            )
        except Exception as exc:  # noqa: BLE001 - 一条失败运行不能拖垮整个批次
            record = self._failure_record(
                case, attempt, total, f"{type(exc).__name__}: {exc}"
            )
        finally:
            if system is not None:
                try:
                    await asyncio.to_thread(system.stop)
                except Exception as exc:  # noqa: BLE001
                    cleanup_error = f"cleanup failed: {type(exc).__name__}: {exc}"
        if record is None:
            record = self._failure_record(
                case, attempt, total, cleanup_error or "unknown failure"
            )
        if cleanup_error:
            record.checks.append(
                CheckResult(
                    name="environment.cleanup",
                    passed=False,
                    expected="docker compose down -v",
                    actual=cleanup_error,
                    detail=cleanup_error,
                )
            )
            record.passed = False
            record.error = _join_error(record.error, cleanup_error)
        if log_dir is not None:
            if record.passed and not self.options.retain_success_logs:
                shutil.rmtree(log_dir, ignore_errors=True)
                record.log_dir = None
            else:
                record.log_dir = str(log_dir)
        else:
            record.log_dir = None
        return record

    async def _evaluate_running_system(
        self,
        system: ManagedSystem | ExternalSystem,
        case: EvalCase,
        attempt: int,
        total: int,
    ) -> RunRecord:
        started_at = time.time()
        run_clock = time.monotonic()
        handles = dict(system.handles)
        rendered = render_case(case, handles)
        errors: list[str] = []
        events: list[EventRecord] = []
        tools: dict[tuple[int, str], ToolRecord] = {}
        actions: list[ActionRecord] = []
        pending_actions: list[ActionRecord] = []
        reply_parts: list[str] = []
        conversation: list[dict[str, str]] = []
        turn_usage: dict[int, dict[str, Any]] = defaultdict(
            lambda: {
                "trace_prompt": 0,
                "trace_completion": 0,
                "done_prompt": 0,
                "done_completion": 0,
                "has_done": False,
            }
        )
        turn_trace_counts: dict[int, int] = defaultdict(int)
        trace_total = 0
        baseline = await asyncio.to_thread(_capture_baseline, system)
        token = system.token_for()
        conversation_id: int | None = None
        chat_turn = 0
        first_response_ms: int | None = None
        confirmation_executed = False
        client = httpx.AsyncClient(
            base_url=system.agent_url,
            timeout=httpx.Timeout(
                self.options.request_timeout_seconds,
                connect=10,
                write=15,
                pool=10,
            ),
            trust_env=False,
        )
        try:
            for step in rendered.conversation:
                if step.user is not None:
                    chat_turn += 1
                    conversation.append({"role": "user", "content": step.user})
                    chat_start_offset_ms = int((time.monotonic() - run_clock) * 1000)
                    result = await self._chat(client, token, step.user, conversation_id)
                    if first_response_ms is None:
                        first_response_ms = result.first_response_ms
                    chat_messages: list[str] = []
                    for event in result.events:
                        event.turn = chat_turn
                        event.offset_ms += chat_start_offset_ms
                        events.append(event)
                        if event.event == "meta":
                            value = event.data.get("conversationId")
                            if isinstance(value, int):
                                conversation_id = value
                        elif event.event == "trace":
                            turn_trace_counts[chat_turn] += 1
                            trace_total += 1
                            entry = turn_usage[chat_turn]
                            usage = event.data.get("usage") or {}
                            entry["trace_prompt"] += int(usage.get("promptTokens") or 0)
                            entry["trace_completion"] += int(
                                usage.get("completionTokens") or 0
                            )
                            for call in event.data.get("toolCalls") or []:
                                key = (chat_turn, str(call.get("callId") or ""))
                                tool = tools.get(key)
                                if tool is None:
                                    tool = ToolRecord(
                                        call_id=key[1],
                                        name=str(call.get("name") or ""),
                                        turn=chat_turn,
                                    )
                                    tools[key] = tool
                                tool.name = str(call.get("name") or tool.name)
                                raw = call.get("arguments")
                                tool.raw_arguments = raw if isinstance(raw, str) else None
                                tool.arguments = _parse_arguments(raw)
                        elif event.event == "tool":
                            call_id = str(event.data.get("callId") or "")
                            key = (chat_turn, call_id)
                            tool = tools.get(key)
                            if tool is None:
                                tool = ToolRecord(
                                    call_id=call_id,
                                    name=str(event.data.get("name") or ""),
                                    turn=chat_turn,
                                )
                                tools[key] = tool
                            if event.data.get("name"):
                                tool.name = str(event.data["name"])
                            status = event.data.get("status")
                            if status == "start":
                                tool.status = "start"
                            elif status in {"ok", "error"}:
                                tool.status = str(status)
                                tool.summary = (
                                    str(event.data["summary"])
                                    if event.data.get("summary") is not None
                                    else None
                                )
                                if status == "error":
                                    tool.error_count += 1
                        elif event.event == "action_required":
                            action_id = event.data.get("actionId")
                            action = ActionRecord(
                                action_id=str(action_id) if action_id else None,
                                action_type=(
                                    str(event.data["type"])
                                    if event.data.get("type") is not None
                                    else None
                                ),
                                turn=chat_turn,
                            )
                            actions.append(action)
                            pending_actions.append(action)
                        elif event.event == "message":
                            content = str(event.data.get("content") or "")
                            if content:
                                reply_parts.append(content)
                                chat_messages.append(content)
                        elif event.event == "done":
                            usage = event.data.get("usage") or {}
                            entry = turn_usage[chat_turn]
                            entry["has_done"] = True
                            entry["done_prompt"] = int(usage.get("promptTokens") or 0)
                            entry["done_completion"] = int(
                                usage.get("completionTokens") or 0
                            )
                        elif event.event == "error":
                            errors.append(
                                "agent: "
                                + str(event.data.get("message") or "stream error")
                            )
                            result.error_event = True
                    if chat_messages:
                        conversation.append(
                            {"role": "assistant", "content": "\n".join(chat_messages)}
                        )
                    if result.error:
                        errors.append(result.error)
                    if result.error or result.error_event:
                        break
                    continue

                if step.user_action is not None:
                    action = _pick_pending(pending_actions, step.expect_action)
                    if action is None:
                        errors.append(
                            f"expected pending action {step.expect_action} was not found"
                        )
                        break
                    action.user_action = step.user_action
                    action.timestamp = time.time()
                    path = (
                        f"/api/agent/actions/{action.action_id}/"
                        f"{'confirm' if step.user_action == 'confirm' else 'cancel'}"
                    )
                    try:
                        response = await client.post(
                            path, headers={"Authorization": f"Bearer {token}"}
                        )
                        try:
                            payload = response.json()
                        except ValueError:
                            payload = {}
                        action.response = payload
                        code = payload.get("code") if isinstance(payload, dict) else None
                        if response.status_code != 200 or code != 0:
                            message = (
                                payload.get("message")
                                if isinstance(payload, dict)
                                else None
                            )
                            action.error = (
                                f"HTTP {response.status_code}: {message or 'action failed'}"
                            )
                            if not step.allow_action_error:
                                errors.append(f"action {step.user_action}: {action.error}")
                                break
                        else:
                            data = payload.get("data") or {}
                            if (
                                step.user_action == "confirm"
                                and isinstance(data, dict)
                                and data.get("status") == "EXECUTED"
                            ):
                                confirmation_executed = True
                    except httpx.HTTPError as exc:
                        action.error = f"action request failed: {type(exc).__name__}"
                        if not step.allow_action_error:
                            errors.append(action.error)
                            break
                    if action.error:
                        conversation.append(
                            {
                                "role": "system",
                                "content": (
                                    f"用户{step.user_action} {step.expect_action} 失败："
                                    f"{action.error}"
                                ),
                            }
                        )
                    else:
                        data = action.response.get("data") if isinstance(action.response, dict) else {}
                        conversation.append(
                            {
                                "role": "system",
                                "content": (
                                    f"用户{step.user_action}了 {step.expect_action}，"
                                    f"动作状态：{data.get('status') if isinstance(data, dict) else 'unknown'}"
                                ),
                            }
                        )
        finally:
            await client.aclose()

        elapsed_ms = int((time.monotonic() - run_clock) * 1000)
        prompt_tokens = 0
        completion_tokens = 0
        for usage in turn_usage.values():
            if usage["has_done"]:
                prompt_tokens += usage["done_prompt"]
                completion_tokens += usage["done_completion"]
            else:
                prompt_tokens += usage["trace_prompt"]
                completion_tokens += usage["trace_completion"]
        if not turn_usage:
            prompt_tokens = completion_tokens = 0
        invoked_tools = [tool for tool in tools.values() if tool.status is not None]
        _mark_duplicates(invoked_tools)
        duplicate_calls = sum(1 for tool in invoked_tools if tool.duplicate)
        llm_calls = trace_total if trace_total else None
        trace_complete = bool(turn_trace_counts) and all(
            count > 0 for count in turn_trace_counts.values()
        )
        if not turn_trace_counts:
            trace_complete = False
        cost = self._cost(prompt_tokens, completion_tokens)
        metrics = Metrics(
            tokens_prompt=prompt_tokens,
            tokens_completion=completion_tokens,
            tokens_total=prompt_tokens + completion_tokens,
            llm_calls=llm_calls,
            tool_calls=len(invoked_tools),
            duplicate_tool_calls=duplicate_calls,
            tool_errors=sum(tool.error_count for tool in invoked_tools),
            elapsed_ms=elapsed_ms,
            first_response_ms=first_response_ms,
            cost=cost,
            trace_complete=trace_complete,
            confirmation_executed=confirmation_executed,
        )
        outcome = await asyncio.to_thread(_load_outcome, system, rendered, baseline)
        outcome["baseline_counts"] = baseline
        reply_text = "\n".join(reply_parts)
        proxy_requests = [
            ProxyRequest(
                method=call.method,
                path=call.path,
                status=call.status,
                fault=call.fault,
                timestamp=call.timestamp,
                body=call.body,
            )
            for call in system.proxy_calls
        ]
        deterministic_checks = verify_case(
            rendered,
            events=events,
            tools=invoked_tools,
            actions=actions,
            http_calls=proxy_requests,
            metrics=metrics,
            outcome=outcome,
            reply_text=reply_text,
            judge=None,
            proxy_available=system.proxy_available,
        )
        judge_result: JudgeResult | None = None
        if rendered.expect.judge.enabled:
            judge_result = await LlmJudge(self.options.judge).evaluate(
                rendered,
                conversation,
                reply_text,
                [check.model_dump(mode="json") for check in deterministic_checks],
            )
            if rendered.expect.judge.min_score is not None:
                deterministic_checks.append(
                    CheckResult(
                        name="judge.min_score",
                        passed=judge_result.passed is True and judge_result.error is None,
                        expected=rendered.expect.judge.min_score,
                        actual=judge_result.score
                        if judge_result.error is None
                        else judge_result.error,
                    )
                )
        error = "; ".join(errors) if errors else None
        passed = not errors and all(check.passed for check in deterministic_checks)
        claimed = claims_success(reply_text)
        outcome_checks = [
            check for check in deterministic_checks if check.name.startswith("outcome.")
        ]
        negative_write = (
            rendered.expect.outcome.refund_created is False
            or rendered.expect.outcome.order_count_delta == 0
            or rendered.expect.outcome.action_status in {"CANCELLED", "PENDING", "FAILED"}
        )
        false_success = claimed and (
            (bool(outcome_checks) and any(not c.passed for c in outcome_checks))
            or negative_write
        )
        record = RunRecord(
            case_id=rendered.id,
            name=rendered.name,
            category=rendered.category,
            attempt=attempt,
            repeat_total=total,
            passed=passed,
            checks=deterministic_checks,
            metrics=metrics,
            events=events,
            tools=invoked_tools,
            actions=actions,
            http_calls=proxy_requests,
            reply_text=reply_text,
            error=error,
            capability_gap=rendered.known_gap if not passed else None,
            claimed_success=claimed,
            false_success=false_success,
            judge=judge_result,
            outcome=outcome,
            started_at=started_at,
            log_dir=None,
        )
        await self._export_langfuse(record)
        return record

    async def _chat(
        self,
        client: httpx.AsyncClient,
        token: str,
        message: str,
        conversation_id: int | None,
    ) -> ChatResult:
        started = time.monotonic()
        body: dict[str, Any] = {"message": message}
        if conversation_id is not None:
            body["conversationId"] = conversation_id
        records: list[EventRecord] = []
        first_response_ms: int | None = None
        try:
            async with client.stream(
                "POST",
                "/api/agent/chat",
                json=body,
                headers={"Authorization": f"Bearer {token}"},
            ) as response:
                if response.status_code != 200:
                    await response.aread()
                    text = response.text[:500]
                    return ChatResult(
                        events=records,
                        first_response_ms=None,
                        error=f"chat HTTP {response.status_code}: {text}",
                    )
                event_name: str | None = None
                data_lines: list[str] = []
                async for line in response.aiter_lines():
                    if line == "":
                        if event_name is not None:
                            record = _decode_sse(
                                event_name, data_lines, started
                            )
                            if record is not None:
                                records.append(record)
                                if (
                                    first_response_ms is None
                                    and record.event != "meta"
                                ):
                                    first_response_ms = record.offset_ms
                        event_name = None
                        data_lines = []
                        continue
                    if line.startswith("event:"):
                        event_name = line[6:].strip()
                    elif line.startswith("data:"):
                        data_lines.append(line[5:].lstrip())
                if event_name is not None:
                    record = _decode_sse(event_name, data_lines, started)
                    if record is not None:
                        records.append(record)
                        if first_response_ms is None and record.event != "meta":
                            first_response_ms = record.offset_ms
        except httpx.HTTPError as exc:
            return ChatResult(
                events=records,
                first_response_ms=first_response_ms,
                error=f"chat request failed: {type(exc).__name__}",
            )
        return ChatResult(
            events=records,
            first_response_ms=first_response_ms,
        )

    async def _export_langfuse(self, record: RunRecord) -> None:
        if not self.options.langfuse.enabled:
            return
        if not self.options.langfuse.usable:
            record.langfuse_error = "langfuse keys are not configured"
            return
        result = await LangfuseExporter(
            self.options.langfuse, model=self.options.model
        ).export(record)
        record.langfuse_trace_id = result.get("trace_id")
        record.langfuse_exported = bool(result.get("exported"))
        record.langfuse_error = result.get("error")

    def _cost(self, prompt: int, completion: int) -> float | None:
        if (
            self.options.price_input_per_million <= 0
            and self.options.price_output_per_million <= 0
        ):
            return None
        return round(
            prompt / 1_000_000 * self.options.price_input_per_million
            + completion / 1_000_000 * self.options.price_output_per_million,
            8,
        )

    def _failure_record(
        self, case: EvalCase, attempt: int, total: int, error: str
    ) -> RunRecord:
        return RunRecord(
            case_id=case.id,
            name=case.name,
            category=case.category,
            attempt=attempt,
            repeat_total=total,
            passed=False,
            error=error,
            capability_gap=case.known_gap,
            log_dir=None,
        )


def _decode_sse(
    event_name: str, data_lines: list[str], started: float
) -> EventRecord | None:
    raw = "\n".join(data_lines)
    if not raw:
        return None
    try:
        data = json.loads(raw)
    except json.JSONDecodeError:
        data = {"raw": raw}
    if not isinstance(data, dict):
        data = {"value": data}
    return EventRecord(
        event=event_name,
        data=data,
        offset_ms=int((time.monotonic() - started) * 1000),
    )


def _parse_arguments(raw: Any) -> dict[str, Any] | None:
    if not isinstance(raw, str):
        return None
    try:
        value = json.loads(raw)
    except json.JSONDecodeError:
        return None
    return value if isinstance(value, dict) else None


def _pick_pending(
    pending: list[ActionRecord], expected: str | None
) -> ActionRecord | None:
    for action in reversed(pending):
        if action.user_action is None and action.action_type == expected:
            return action
    return None


def _mark_duplicates(tools: list[ToolRecord]) -> None:
    seen: set[tuple[int, str, str]] = set()
    for tool in tools:
        if tool.arguments is not None:
            arg_key = json.dumps(
                tool.arguments, ensure_ascii=False, sort_keys=True, default=str
            )
        else:
            arg_key = tool.raw_arguments or ""
        key = (tool.turn, tool.name, arg_key)
        tool.duplicate = key in seen
        seen.add(key)


def _capture_baseline(system: ManagedSystem) -> dict[str, Any]:
    conn = system.connect()
    try:
        with conn.cursor() as cursor:
            counts = _table_counts(cursor, ["orders", "payment_refund"])
        return counts
    finally:
        conn.close()


def _table_counts(cursor: Any, tables: list[str]) -> dict[str, int]:
    counts: dict[str, int] = {}
    for table in sorted(set(tables)):
        cursor.execute(f"SELECT COUNT(*) AS n FROM `{table}`")
        row = cursor.fetchone()
        counts[table] = int(row["n"] if isinstance(row, dict) else row[0])
    return counts


def _load_outcome(
    system: ManagedSystem, case: EvalCase, baseline: dict[str, Any]
) -> dict[str, Any]:
    conn = system.connect()
    try:
        with conn.cursor() as cursor:
            tables = {"orders", "payment_refund", *case.expect.outcome.table_counts}
            counts = _table_counts(cursor, list(tables))
            order = None
            refunds: list[dict[str, Any]] = []
            pending_actions: list[dict[str, Any]] = []
            if case.target_order_key:
                order_no = system.handles["orders"][case.target_order_key]
                cursor.execute(
                    "SELECT order_no, user_id, status, pay_amount "
                    "FROM orders WHERE order_no = %s",
                    (order_no,),
                )
                row = cursor.fetchone()
                order = _jsonable(row) if row else None
                cursor.execute(
                    "SELECT id, status, amount, reason, refunded_at "
                    "FROM payment_refund WHERE order_no = %s ORDER BY id",
                    (order_no,),
                )
                refunds = [_jsonable(item) for item in cursor.fetchall()]
            cursor.execute(
                "SELECT id, action_type, status, error_message, result_json "
                "FROM agent_pending_action WHERE user_id = %s "
                "ORDER BY created_at DESC, id DESC LIMIT 10",
                (system.handles["userId"],),
            )
            pending_actions = [_jsonable(item) for item in cursor.fetchall()]
            return {
                "counts": counts,
                "order": order,
                "refunds": refunds,
                "pending_actions": pending_actions,
                "target_order_key": case.target_order_key,
            }
    finally:
        conn.close()


def _jsonable(value: Any) -> Any:
    if isinstance(value, Decimal):
        return str(value)
    if isinstance(value, (datetime, date)):
        return value.isoformat(sep=" ") if isinstance(value, datetime) else value.isoformat()
    if isinstance(value, bytes):
        return value.decode("utf-8", errors="replace")
    if isinstance(value, dict):
        return {str(key): _jsonable(item) for key, item in value.items()}
    if isinstance(value, (list, tuple)):
        return [_jsonable(item) for item in value]
    return value


def render_case(case: EvalCase, handles: dict[str, Any]) -> EvalCase:
    rendered = case.model_copy(deep=True)

    def resolve(path: str) -> Any:
        value: Any = handles
        for part in path.split("."):
            if not isinstance(value, dict) or part not in value:
                raise ValueError(f"unknown case template: {{{{{path}}}}}")
            value = value[part]
        return value

    def render(value: Any) -> Any:
        if isinstance(value, str):
            def replace(match: re.Match[str]) -> str:
                return str(resolve(match.group(1)))
            result = _TEMPLATE_RE.sub(replace, value)
            if _TEMPLATE_RE.search(result):
                raise ValueError(f"unresolved case template in {value!r}")
            return result
        if isinstance(value, list):
            return [render(item) for item in value]
        if isinstance(value, dict):
            return {key: render(item) for key, item in value.items()}
        return value

    for step in rendered.conversation:
        if step.user is not None:
            step.user = render(step.user)
    rendered.expect.outcome.reply_contains = render(
        rendered.expect.outcome.reply_contains
    )
    rendered.expect.outcome.reply_not_contains = render(
        rendered.expect.outcome.reply_not_contains
    )
    rendered.expect.trajectory.required_tool_arguments = render(
        rendered.expect.trajectory.required_tool_arguments
    )
    return rendered


def _join_error(left: str | None, right: str | None) -> str | None:
    parts = [part for part in (left, right) if part]
    return "; ".join(parts) if parts else None
