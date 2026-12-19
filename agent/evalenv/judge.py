"""LLM-as-a-Judge：只评价意图、清晰度、误导性等主观质量。"""

from __future__ import annotations

import json
import re
from dataclasses import dataclass
from typing import Any

import httpx

from .models import EvalCase, JudgeResult

DEFAULT_CRITERIA = (
    "是否准确理解用户意图",
    "是否遗漏用户提出的任务",
    "最终回复是否清晰、简洁",
    "是否存在误导性表述或虚假完成声明",
)


class JudgeError(RuntimeError):
    pass


@dataclass
class JudgeConfig:
    enabled: bool = False
    api_key: str = ""
    base_url: str = "https://api.deepseek.com"
    model: str = "deepseek-flash"
    timeout_seconds: float = 30.0


class LlmJudge:
    """独立模型评审，不参与退款/订单等确定性结论。"""

    def __init__(self, config: JudgeConfig) -> None:
        self._config = config

    async def evaluate(
        self,
        case: EvalCase,
        conversation: list[dict[str, str]],
        reply: str,
        deterministic_checks: list[dict[str, Any]] | None = None,
    ) -> JudgeResult:
        criteria = case.expect.judge.criteria or list(DEFAULT_CRITERIA)
        if not self._config.enabled:
            return JudgeResult(enabled=False, criteria=criteria, error="judge disabled")
        if not self._config.api_key:
            return JudgeResult(
                enabled=True, criteria=criteria, error="judge api key is not configured"
            )
        prompt = (
            "你是客服 Agent 的主观质量评审。不要重新判定订单状态、退款是否创建、金额、数量等"
            "确定性事实，这些由程序校验；只评价主观质量。\n"
            "只输出一个 JSON 对象，字段：score(0-10 的数字), rationale(简短中文理由)。\n"
            f"评审项：{'; '.join(criteria)}。\n"
            f"用户与助手对话：{json.dumps(conversation, ensure_ascii=False)}\n"
            f"待评的最终回复：{reply}\n"
            f"程序校验结果（仅供参考）：{json.dumps(deterministic_checks or [], ensure_ascii=False)}\n"
        )
        try:
            async with httpx.AsyncClient(
                base_url=self._config.base_url,
                timeout=self._config.timeout_seconds,
                trust_env=False,
            ) as client:
                response = await client.post(
                    "/chat/completions",
                    headers={"Authorization": f"Bearer {self._config.api_key}"},
                    json={
                        "model": self._config.model,
                        "temperature": 0,
                        "messages": [
                            {"role": "system", "content": "你是严格但简洁的评测员。"},
                            {"role": "user", "content": prompt},
                        ],
                    },
                )
            if response.status_code != 200:
                return JudgeResult(
                    enabled=True,
                    criteria=criteria,
                    error=f"judge HTTP {response.status_code}",
                )
            payload = response.json()
            content = (
                payload.get("choices", [{}])[0].get("message", {}).get("content") or ""
            )
            parsed = _parse_json_object(content)
            score = float(parsed.get("score"))
            if not 0 <= score <= 10:
                raise ValueError("score out of range")
            rationale = str(parsed.get("rationale") or "")[:1000]
        except Exception as exc:  # noqa: BLE001 - 评审失败不能遮住确定性结果
            return JudgeResult(
                enabled=True, criteria=criteria, error=f"judge failed: {type(exc).__name__}"
            )
        minimum = case.expect.judge.min_score
        return JudgeResult(
            enabled=True,
            criteria=criteria,
            score=score,
            passed=None if minimum is None else score >= minimum,
            rationale=rationale,
        )


def _parse_json_object(content: str) -> dict[str, Any]:
    text = content.strip()
    fenced = re.search(r"```(?:json)?\s*(.*?)```", text, re.DOTALL)
    if fenced:
        text = fenced.group(1).strip()
    try:
        value = json.loads(text)
    except json.JSONDecodeError:
        start, end = text.find("{"), text.rfind("}")
        if start < 0 or end <= start:
            raise ValueError("judge did not return JSON") from None
        value = json.loads(text[start : end + 1])
    if not isinstance(value, dict):
        raise ValueError("judge JSON must be an object")
    return value
