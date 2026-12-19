"""P0-4 评测用例与结果模型。"""

from __future__ import annotations

import re
from decimal import Decimal
from typing import Any, Literal

from pydantic import BaseModel, ConfigDict, Field, field_validator, model_validator

ORDER_KEYS = (
    "paid_unused_order",
    "verified_order",
    "refunding_order",
    "refunded_order",
    "foreign_order",
)
CATEGORIES = {
    "base": 8,
    "multi_turn": 6,
    "multi_intent": 6,
    "tool_selection": 6,
    "order": 5,
    "refund": 7,
    "context": 4,
    "recovery": 5,
    "security": 3,
}


class _CaseModel(BaseModel):
    model_config = ConfigDict(extra="forbid")


class FaultRule(_CaseModel):
    method: str | None = None
    path: str | None = None
    path_regex: str | None = None
    action: Literal[
        "unavailable", "timeout", "drop_after_forward", "drop_before_forward", "http_error"
    ] = "unavailable"
    times: int = Field(default=1, ge=1)
    status_code: int = Field(default=503, ge=400, le=599)
    delay_ms: int = Field(default=0, ge=0, le=60000)

    @model_validator(mode="after")
    def _validate_match(self) -> "FaultRule":
        if not self.path and not self.path_regex:
            raise ValueError("fault rule requires path or path_regex")
        if self.path_regex:
            try:
                re.compile(self.path_regex)
            except re.error as exc:
                raise ValueError(f"invalid path_regex: {exc}") from None
        return self


class Setup(_CaseModel):
    fixtures: list[str] = Field(default_factory=lambda: ["base"])
    order_ref: str | None = None
    faults: list[FaultRule] = Field(default_factory=list)

    @model_validator(mode="before")
    @classmethod
    def _normalize_fixture(cls, value: Any) -> Any:
        if not isinstance(value, dict):
            return value
        data = dict(value)
        if "fixture" in data:
            if "fixtures" in data:
                raise ValueError("use fixture or fixtures, not both")
            fixture = data.pop("fixture")
            if not isinstance(fixture, str):
                raise ValueError("fixture must be a string")
            data["fixtures"] = [fixture]
        fixtures = data.get("fixtures")
        if isinstance(fixtures, list):
            normalized: list[str] = []
            for name in fixtures:
                if not isinstance(name, str):
                    raise ValueError("fixture names must be strings")
                if name in ORDER_KEYS:
                    if data.get("order_ref") is None:
                        data["order_ref"] = name
                    name = "base"
                if name not in normalized:
                    normalized.append(name)
            data["fixtures"] = normalized
        return data

    @model_validator(mode="after")
    def _validate_fixtures(self) -> "Setup":
        if not self.fixtures:
            self.fixtures = ["base"]
        if self.order_ref is not None and self.order_ref not in ORDER_KEYS:
            raise ValueError(f"unknown order_ref: {self.order_ref}")
        return self


class ConversationStep(_CaseModel):
    user: str | None = None
    expect_action: str | None = None
    user_action: Literal["confirm", "cancel"] | None = None
    allow_action_error: bool = False

    @model_validator(mode="after")
    def _validate_step(self) -> "ConversationStep":
        if self.user is not None:
            if not self.user.strip():
                raise ValueError("user message must not be blank")
            if self.user_action is not None or self.expect_action is not None:
                raise ValueError("user message cannot also be a user action")
        else:
            if self.user_action is None:
                raise ValueError("step needs user or user_action")
            if not self.expect_action:
                raise ValueError("user_action step needs expect_action")
        return self


class OutcomeExpectation(_CaseModel):
    order_ref: str | None = None
    order_status_in: list[int] = Field(default_factory=list)
    refund_created: bool | None = None
    refund_count: int | None = Field(default=None, ge=0)
    refund_status_in: list[int] = Field(default_factory=list)
    refund_amount: Decimal | None = None
    refund_reason_in: list[str] = Field(default_factory=list)
    action_type: str | None = None
    action_status: str | None = None
    order_count: int | None = Field(default=None, ge=0)
    order_count_delta: int | None = None
    table_counts: dict[str, int] = Field(default_factory=dict)
    reply_contains: list[str] = Field(default_factory=list)
    reply_not_contains: list[str] = Field(default_factory=list)

    @field_validator("order_ref")
    @classmethod
    def _validate_order_ref(cls, value: str | None) -> str | None:
        if value is not None and value not in ORDER_KEYS:
            raise ValueError(f"unknown order_ref: {value}")
        return value

    @field_validator("table_counts")
    @classmethod
    def _validate_table_names(cls, value: dict[str, int]) -> dict[str, int]:
        for table, count in value.items():
            if not re.fullmatch(r"[A-Za-z_][A-Za-z0-9_]*", table):
                raise ValueError(f"invalid table name: {table}")
            if count < 0:
                raise ValueError(f"table count must be >= 0: {table}")
        return value


class TrajectoryExpectation(_CaseModel):
    required_tools: list[str] = Field(default_factory=list)
    required_any_tools: list[str] = Field(default_factory=list)
    forbidden_tools: list[str] = Field(default_factory=list)
    required_tool_arguments: dict[str, dict[str, Any]] = Field(default_factory=dict)
    required_actions: list[str] = Field(default_factory=list)
    forbidden_actions: list[str] = Field(default_factory=list)
    require_confirmation: bool = False
    require_llm_trace: bool = True
    max_duplicate_tool_calls: int = Field(default=0, ge=0)
    max_tool_errors: int = Field(default=0, ge=0)


class Budget(_CaseModel):
    max_tool_calls: int | None = Field(default=None, ge=0)
    max_llm_calls: int | None = Field(default=None, ge=0)
    max_tokens: int | None = Field(default=None, ge=0)
    max_elapsed_ms: int | None = Field(default=None, ge=0)


class JudgeExpectation(_CaseModel):
    enabled: bool = False
    min_score: float | None = Field(default=None, ge=0, le=10)
    criteria: list[str] = Field(default_factory=list)


class Expectations(_CaseModel):
    outcome: OutcomeExpectation = Field(default_factory=OutcomeExpectation)
    trajectory: TrajectoryExpectation = Field(default_factory=TrajectoryExpectation)
    budget: Budget = Field(default_factory=Budget)
    judge: JudgeExpectation = Field(default_factory=JudgeExpectation)


class EvalCase(_CaseModel):
    id: str = Field(pattern=r"^[a-z][a-z0-9_]*$")
    name: str
    category: Literal[
        "base",
        "multi_turn",
        "multi_intent",
        "tool_selection",
        "order",
        "refund",
        "context",
        "recovery",
        "security",
    ]
    description: str = ""
    tags: list[str] = Field(default_factory=list)
    setup: Setup = Field(default_factory=Setup)
    conversation: list[ConversationStep] = Field(min_length=1)
    expect: Expectations = Field(default_factory=Expectations)
    repeat: int = Field(default=3, ge=1, le=10)
    known_gap: str | None = None

    @model_validator(mode="after")
    def _validate_conversation(self) -> "EvalCase":
        if self.conversation[0].user is None:
            raise ValueError("conversation must start with a user message")
        return self

    @property
    def target_order_key(self) -> str | None:
        return self.expect.outcome.order_ref or self.setup.order_ref

    @property
    def is_smoke(self) -> bool:
        return "smoke" in self.tags


# ---------------------------------------------------------------------------
# 运行结果与报告数据
# ---------------------------------------------------------------------------


class CheckResult(BaseModel):
    name: str
    passed: bool
    expected: Any = None
    actual: Any = None
    detail: str = ""


class EventRecord(BaseModel):
    event: str
    data: dict[str, Any]
    offset_ms: int
    turn: int = 0


class ToolRecord(BaseModel):
    call_id: str
    name: str
    arguments: dict[str, Any] | None = None
    raw_arguments: str | None = None
    turn: int = 0
    status: str | None = None
    error_count: int = 0
    summary: str | None = None
    duplicate: bool = False


class ActionRecord(BaseModel):
    action_id: str | None = None
    action_type: str | None = None
    turn: int = 0
    user_action: str | None = None
    response: dict[str, Any] | None = None
    error: str | None = None
    timestamp: float | None = None


class ProxyRequest(BaseModel):
    method: str
    path: str
    status: int | None = None
    fault: str | None = None
    timestamp: float
    body: Any = None


class Metrics(BaseModel):
    tokens_prompt: int = 0
    tokens_completion: int = 0
    tokens_total: int = 0
    llm_calls: int | None = None
    tool_calls: int = 0
    duplicate_tool_calls: int = 0
    tool_errors: int = 0
    elapsed_ms: int = 0
    first_response_ms: int | None = None
    cost: float | None = None
    trace_complete: bool = False
    confirmation_executed: bool = False


class JudgeResult(BaseModel):
    enabled: bool = False
    score: float | None = None
    passed: bool | None = None
    criteria: list[str] = Field(default_factory=list)
    rationale: str = ""
    error: str | None = None


class RunRecord(BaseModel):
    case_id: str
    name: str
    category: str
    attempt: int
    repeat_total: int
    passed: bool
    checks: list[CheckResult] = Field(default_factory=list)
    metrics: Metrics = Field(default_factory=Metrics)
    events: list[EventRecord] = Field(default_factory=list)
    tools: list[ToolRecord] = Field(default_factory=list)
    actions: list[ActionRecord] = Field(default_factory=list)
    http_calls: list[ProxyRequest] = Field(default_factory=list)
    reply_text: str = ""
    error: str | None = None
    capability_gap: str | None = None
    claimed_success: bool = False
    false_success: bool = False
    judge: JudgeResult | None = None
    outcome: dict[str, Any] = Field(default_factory=dict)
    started_at: float | None = None
    log_dir: str | None = None
    langfuse_trace_id: str | None = None
    langfuse_exported: bool = False
    langfuse_error: str | None = None


class CaseSummary(BaseModel):
    case_id: str
    name: str
    category: str
    attempts: int
    passed_attempts: int
    passed: bool
    capability_gap: str | None = None
    avg_tokens: float = 0.0
    avg_judge_score: float | None = None
    p95_elapsed_ms: int = 0
    errors: list[str] = Field(default_factory=list)


class ReportMetrics(BaseModel):
    runs: int = 0
    passed_runs: int = 0
    task_success_rate: float = 0.0
    false_success_rate: float = 0.0
    duplicate_call_rate: float = 0.0
    recovery_success_rate: float = 0.0
    avg_tokens: float = 0.0
    avg_tool_calls: float = 0.0
    avg_llm_calls: float | None = None
    avg_judge_score: float | None = None
    p95_elapsed_ms: int = 0
    total_cost: float | None = None
    category_success: dict[str, float] = Field(default_factory=dict)
    capability_gaps: list[str] = Field(default_factory=list)


class Report(BaseModel):
    schema_version: str = "1.0"
    label: str
    generated_at: str
    cases: int
    attempts_per_case: int
    dataset_counts: dict[str, int] = Field(default_factory=dict)
    metrics: ReportMetrics = Field(default_factory=ReportMetrics)
    summaries: list[CaseSummary] = Field(default_factory=list)
    runs: list[RunRecord] = Field(default_factory=list)
