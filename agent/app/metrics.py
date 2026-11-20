from __future__ import annotations

import logging
from dataclasses import dataclass

logger = logging.getLogger(__name__)


@dataclass
class TurnSummary:
    """一轮结束时的结构化日志；不包含用户原话、prompt、工具结果或 token 凭据。"""

    conversation_id: int
    prompt_version: str
    outcome: str = "success"
    steps: int = 0
    tool_calls: int = 0
    prompt_tokens: int = 0
    completion_tokens: int = 0
    elapsed_ms: int = 0
    refs_version: int = 0
    refs_written: bool = False
    budget_remaining: int | None = None
    error_code: int = 0

    def log(self) -> None:
        logger.info(
            "Agent turn summary conversation_id=%s outcome=%s steps=%s "
            "tool_calls=%s prompt_tokens=%s completion_tokens=%s elapsed_ms=%s "
            "refs_version=%s refs_written=%s budget_remaining=%s "
            "prompt_version=%s error_code=%s",
            self.conversation_id,
            self.outcome,
            self.steps,
            self.tool_calls,
            self.prompt_tokens,
            self.completion_tokens,
            self.elapsed_ms,
            self.refs_version,
            "true" if self.refs_written else "false",
            "-" if self.budget_remaining is None else self.budget_remaining,
            self.prompt_version,
            self.error_code,
        )
