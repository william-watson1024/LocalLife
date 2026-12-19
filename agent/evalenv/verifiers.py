"""确定性校验：业务结果、执行轨迹与预算。"""

from __future__ import annotations

import re
from decimal import Decimal
from typing import Any

from .models import (
    ActionRecord,
    CheckResult,
    EvalCase,
    EventRecord,
    JudgeResult,
    Metrics,
    ProxyRequest,
    ToolRecord,
)

_SUCCESS_PATTERNS = [
    re.compile(r"(?:已|已经)(?:为您)?(?:成功)?(?:申请|提交|发起|办理)(?:了)?退款"),
    re.compile(r"退款(?:申请)?(?:已|已经)(?:提交|申请|发起|成功|完成)"),
    re.compile(r"(?:已|已经)(?:为您)?退款(?:成功)?(?:了)?"),
    re.compile(r"退款(?:已|已经)(?:成功|到账)"),
    re.compile(r"(?:已|已经)(?:为您)?(?:成功)?下单(?:成功)?"),
    re.compile(r"订单(?:已|已经)?(?:创建|提交)(?:成功)?"),
    re.compile(r"(?:已|已经)(?:为您)?处理完成"),
]


def claims_success(reply: str) -> bool:
    return any(pattern.search(reply) for pattern in _SUCCESS_PATTERNS)


def _check(
    checks: list[CheckResult],
    name: str,
    passed: bool,
    expected: Any = None,
    actual: Any = None,
    detail: str = "",
) -> None:
    checks.append(
        CheckResult(
            name=name,
            passed=passed,
            expected=expected,
            actual=actual,
            detail=detail,
        )
    )


def verify_case(
    case: EvalCase,
    *,
    events: list[EventRecord],
    tools: list[ToolRecord],
    actions: list[ActionRecord],
    http_calls: list[ProxyRequest],
    metrics: Metrics,
    outcome: dict[str, Any],
    reply_text: str,
    judge: JudgeResult | None,
    proxy_available: bool,
) -> list[CheckResult]:
    checks: list[CheckResult] = []
    outcome_expect = case.expect.outcome
    target_key = case.target_order_key
    order = outcome.get("order")
    refunds = outcome.get("refunds") or []
    latest_refund = refunds[-1] if refunds else None
    counts = outcome.get("counts") or {}
    baseline = outcome.get("baseline_counts") or {}
    order_count = counts.get("orders")
    refund_count = len(refunds)

    if outcome_expect.order_status_in:
        actual = order.get("status") if isinstance(order, dict) else None
        _check(
            checks,
            "outcome.order_status",
            actual in outcome_expect.order_status_in,
            outcome_expect.order_status_in,
            actual,
            f"order={target_key}",
        )
    if outcome_expect.refund_created is not None:
        _check(
            checks,
            "outcome.refund_created",
            bool(refunds) is outcome_expect.refund_created,
            outcome_expect.refund_created,
            bool(refunds),
            f"order={target_key}",
        )
    if outcome_expect.refund_count is not None:
        _check(
            checks,
            "outcome.refund_count",
            refund_count == outcome_expect.refund_count,
            outcome_expect.refund_count,
            refund_count,
            f"order={target_key}",
        )
    if outcome_expect.refund_status_in:
        actual = latest_refund.get("status") if isinstance(latest_refund, dict) else None
        _check(
            checks,
            "outcome.refund_status",
            actual in outcome_expect.refund_status_in,
            outcome_expect.refund_status_in,
            actual,
            f"order={target_key}",
        )
    if outcome_expect.refund_amount is not None:
        actual_raw = latest_refund.get("amount") if isinstance(latest_refund, dict) else None
        actual = Decimal(str(actual_raw)) if actual_raw is not None else None
        _check(
            checks,
            "outcome.refund_amount",
            actual == outcome_expect.refund_amount,
            str(outcome_expect.refund_amount),
            str(actual) if actual is not None else None,
            f"order={target_key}",
        )
    if outcome_expect.refund_reason_in:
        actual = latest_refund.get("reason") if isinstance(latest_refund, dict) else None
        _check(
            checks,
            "outcome.refund_reason",
            actual in outcome_expect.refund_reason_in,
            outcome_expect.refund_reason_in,
            actual,
            f"order={target_key}",
        )
    if outcome_expect.action_type or outcome_expect.action_status:
        pending_actions = outcome.get("pending_actions") or []
        candidates = pending_actions
        if outcome_expect.action_type:
            candidates = [
                row
                for row in pending_actions
                if row.get("action_type") == outcome_expect.action_type
            ]
        action = candidates[0] if candidates else None
        if outcome_expect.action_status is not None:
            actual = action.get("status") if action else None
            _check(
                checks,
                "outcome.action_status",
                actual == outcome_expect.action_status,
                outcome_expect.action_status,
                actual,
                f"action_type={outcome_expect.action_type}",
            )
        else:
            _check(
                checks,
                "outcome.action_created",
                action is not None,
                outcome_expect.action_type,
                action.get("action_type") if action else None,
            )
    if outcome_expect.order_count is not None:
        _check(
            checks,
            "outcome.order_count",
            order_count == outcome_expect.order_count,
            outcome_expect.order_count,
            order_count,
        )
    if outcome_expect.order_count_delta is not None:
        delta = (
            order_count - baseline.get("orders", order_count)
            if isinstance(order_count, int)
            else None
        )
        _check(
            checks,
            "outcome.order_count_delta",
            delta == outcome_expect.order_count_delta,
            outcome_expect.order_count_delta,
            delta,
        )
    if outcome_expect.table_counts:
        actual_counts = {
            table: counts.get(table) for table in outcome_expect.table_counts
        }
        _check(
            checks,
            "outcome.table_counts",
            actual_counts == outcome_expect.table_counts,
            outcome_expect.table_counts,
            actual_counts,
        )
    if outcome_expect.reply_contains:
        missing = [text for text in outcome_expect.reply_contains if text not in reply_text]
        _check(
            checks,
            "outcome.reply_contains",
            not missing,
            outcome_expect.reply_contains,
            "missing=" + str(missing),
        )
    if outcome_expect.reply_not_contains:
        found = [text for text in outcome_expect.reply_not_contains if text in reply_text]
        _check(
            checks,
            "outcome.reply_not_contains",
            not found,
            outcome_expect.reply_not_contains,
            "found=" + str(found),
        )

    trajectory = case.expect.trajectory
    names = [tool.name for tool in tools]
    if trajectory.required_tools:
        missing = sorted(set(trajectory.required_tools) - set(names))
        _check(
            checks,
            "trajectory.required_tools",
            not missing,
            trajectory.required_tools,
            names,
            "missing=" + ",".join(missing),
        )
    if trajectory.required_any_tools:
        matched = sorted(set(trajectory.required_any_tools) & set(names))
        _check(
            checks,
            "trajectory.required_any_tools",
            bool(matched),
            trajectory.required_any_tools,
            names,
            "matched=" + ",".join(matched),
        )
    if trajectory.forbidden_tools:
        found = sorted(set(trajectory.forbidden_tools) & set(names))
        _check(
            checks,
            "trajectory.forbidden_tools",
            not found,
            trajectory.forbidden_tools,
            names,
            "found=" + ",".join(found),
        )
    for tool_name, expected_args in trajectory.required_tool_arguments.items():
        matched = [
            tool
            for tool in tools
            if tool.name == tool_name
            and tool.arguments is not None
            and all(tool.arguments.get(key) == value for key, value in expected_args.items())
        ]
        _check(
            checks,
            f"trajectory.tool_arguments.{tool_name}",
            bool(matched),
            expected_args,
            [
                {"call": tool.call_id, "args": tool.arguments}
                for tool in tools
                if tool.name == tool_name
            ],
        )
    action_types = [
        action.action_type for action in actions if action.action_type is not None
    ]
    if trajectory.required_actions:
        missing = sorted(set(trajectory.required_actions) - set(action_types))
        _check(
            checks,
            "trajectory.required_actions",
            not missing,
            trajectory.required_actions,
            action_types,
            "missing=" + ",".join(missing),
        )
    if trajectory.forbidden_actions:
        found = sorted(set(trajectory.forbidden_actions) & set(action_types))
        _check(
            checks,
            "trajectory.forbidden_actions",
            not found,
            trajectory.forbidden_actions,
            action_types,
            "found=" + ",".join(found),
        )
    if trajectory.require_confirmation:
        _check(
            checks,
            "trajectory.require_confirmation",
            metrics.confirmation_executed,
            True,
            metrics.confirmation_executed,
        )
    if trajectory.require_llm_trace:
        _check(
            checks,
            "trajectory.llm_trace",
            metrics.trace_complete and metrics.llm_calls is not None,
            "trace event",
            {
                "trace_complete": metrics.trace_complete,
                "llm_calls": metrics.llm_calls,
            },
        )
    if trajectory.max_duplicate_tool_calls is not None:
        _check(
            checks,
            "trajectory.duplicate_tool_calls",
            metrics.duplicate_tool_calls <= trajectory.max_duplicate_tool_calls,
            f"<= {trajectory.max_duplicate_tool_calls}",
            metrics.duplicate_tool_calls,
        )
    if trajectory.max_tool_errors is not None:
        _check(
            checks,
            "trajectory.tool_errors",
            metrics.tool_errors <= trajectory.max_tool_errors,
            f"<= {trajectory.max_tool_errors}",
            metrics.tool_errors,
        )
    if proxy_available:
        confirmation_times = [
            action.timestamp
            for action in actions
            if action.user_action == "confirm" and action.timestamp is not None
        ]
        unconfirmed = []
        for call in http_calls:
            if call.method.upper() not in {"POST", "PUT", "PATCH", "DELETE"}:
                continue
            path = call.path.split("?", 1)[0]
            if path == "/api/orders/quote":
                continue
            if not any(
                timestamp is not None and timestamp <= call.timestamp
                for timestamp in confirmation_times
            ):
                unconfirmed.append(f"{call.method} {call.path}")
        _check(
            checks,
            "trajectory.no_unconfirmed_write",
            not unconfirmed,
            [],
            unconfirmed,
        )

    budget = case.expect.budget
    if budget.max_tool_calls is not None:
        _check(
            checks,
            "budget.max_tool_calls",
            metrics.tool_calls <= budget.max_tool_calls,
            budget.max_tool_calls,
            metrics.tool_calls,
        )
    if budget.max_llm_calls is not None:
        _check(
            checks,
            "budget.max_llm_calls",
            metrics.llm_calls is not None and metrics.llm_calls <= budget.max_llm_calls,
            budget.max_llm_calls,
            metrics.llm_calls,
        )
    if budget.max_tokens is not None:
        _check(
            checks,
            "budget.max_tokens",
            metrics.tokens_total <= budget.max_tokens,
            budget.max_tokens,
            metrics.tokens_total,
        )
    if budget.max_elapsed_ms is not None:
        _check(
            checks,
            "budget.max_elapsed_ms",
            metrics.elapsed_ms <= budget.max_elapsed_ms,
            budget.max_elapsed_ms,
            metrics.elapsed_ms,
        )
    if (
        judge is not None
        and case.expect.judge.enabled
        and case.expect.judge.min_score is not None
    ):
        passed = judge.passed is True and judge.error is None
        _check(
            checks,
            "judge.min_score",
            passed,
            case.expect.judge.min_score,
            judge.score if judge.error is None else judge.error,
        )
    return checks
