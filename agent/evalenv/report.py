"""评测结果聚合与 JSON/HTML 报告。"""

from __future__ import annotations

import html
import json
import math
from collections import Counter, defaultdict
from datetime import datetime, timezone
from pathlib import Path

from .models import (
    CaseSummary,
    EvalCase,
    Report,
    ReportMetrics,
    RunRecord,
)


def build_report(label: str, cases: list[EvalCase], runs: list[RunRecord]) -> Report:
    by_case: dict[str, list[RunRecord]] = defaultdict(list)
    for run in runs:
        by_case[run.case_id].append(run)

    summaries: list[CaseSummary] = []
    case_lookup = {case.id: case for case in cases}
    for case_id, case_runs in sorted(by_case.items()):
        case = case_lookup.get(case_id)
        passed_attempts = sum(1 for run in case_runs if run.passed)
        errors: list[str] = []
        for run in case_runs:
            if not run.passed:
                if run.error:
                    errors.append(run.error)
                for check in run.checks:
                    if not check.passed:
                        errors.append(check.name)
        gap = next((run.capability_gap for run in case_runs if run.capability_gap), None)
        judge_scores = [
            run.judge.score
            for run in case_runs
            if run.judge is not None and run.judge.score is not None
        ]
        summaries.append(
            CaseSummary(
                case_id=case_id,
                name=case.name if case else case_runs[0].name,
                category=case.category if case else case_runs[0].category,
                attempts=len(case_runs),
                passed_attempts=passed_attempts,
                passed=passed_attempts == len(case_runs) and bool(case_runs),
                capability_gap=gap,
                avg_tokens=round(
                    sum(run.metrics.tokens_total for run in case_runs) / len(case_runs), 2
                ),
                avg_judge_score=(
                    round(sum(judge_scores) / len(judge_scores), 2)
                    if judge_scores
                    else None
                ),
                p95_elapsed_ms=_p95([run.metrics.elapsed_ms for run in case_runs]),
                errors=sorted(set(errors))[:8],
            )
        )

    total = len(runs)
    recovery_runs = [run for run in runs if run.category == "recovery"]
    costs = [run.metrics.cost for run in runs if run.metrics.cost is not None]
    llm_calls = [
        run.metrics.llm_calls for run in runs if run.metrics.llm_calls is not None
    ]
    judge_scores = [
        run.judge.score
        for run in runs
        if run.judge is not None and run.judge.score is not None
    ]
    category_runs: dict[str, list[RunRecord]] = defaultdict(list)
    for run in runs:
        category_runs[run.category].append(run)
    gaps = sorted(
        {
            f"{run.case_id}: {run.capability_gap}"
            for run in runs
            if run.capability_gap and not run.passed
        }
    )
    attempts = [len(case_runs) for case_runs in by_case.values()]
    dataset_counts = Counter(case.category for case in cases)
    metrics = ReportMetrics(
        runs=total,
        passed_runs=sum(1 for run in runs if run.passed),
        task_success_rate=_rate(sum(1 for r in runs if r.passed), total),
        false_success_rate=_rate(sum(1 for r in runs if r.false_success), total),
        duplicate_call_rate=_rate(
            sum(1 for r in runs if r.metrics.duplicate_tool_calls > 0), total
        ),
        recovery_success_rate=_rate(
            sum(1 for r in recovery_runs if r.passed), len(recovery_runs)
        ),
        avg_tokens=round(
            sum(run.metrics.tokens_total for run in runs) / total, 2
        ) if total else 0.0,
        avg_tool_calls=round(
            sum(run.metrics.tool_calls for run in runs) / total, 2
        ) if total else 0.0,
        avg_llm_calls=round(sum(llm_calls) / len(llm_calls), 2) if llm_calls else None,
        avg_judge_score=(
            round(sum(judge_scores) / len(judge_scores), 2) if judge_scores else None
        ),
        p95_elapsed_ms=_p95([run.metrics.elapsed_ms for run in runs]),
        total_cost=round(sum(costs), 6) if costs else None,
        category_success={
            category: round(
                sum(1 for r in items if r.passed) / len(items), 4
            )
            for category, items in sorted(category_runs.items())
        },
        capability_gaps=gaps,
    )
    return Report(
        label=label,
        generated_at=datetime.now(tz=timezone.utc).isoformat(),
        cases=len(cases),
        attempts_per_case=max(attempts) if attempts else 0,
        dataset_counts=dict(sorted(dataset_counts.items())),
        metrics=metrics,
        summaries=summaries,
        runs=runs,
    )


def _rate(numerator: int, denominator: int) -> float:
    return round(numerator / denominator, 4) if denominator else 0.0


def _p95(values: list[int]) -> int:
    if not values:
        return 0
    ordered = sorted(values)
    index = max(0, math.ceil(0.95 * len(ordered)) - 1)
    return int(ordered[index])


def write_report(report: Report, json_path: Path, html_path: Path) -> None:
    json_path.parent.mkdir(parents=True, exist_ok=True)
    html_path.parent.mkdir(parents=True, exist_ok=True)
    json_path.write_text(
        json.dumps(report.model_dump(mode="json"), ensure_ascii=False, indent=2),
        encoding="utf-8",
    )
    html_path.write_text(render_html(report, json_path.name), encoding="utf-8")


def render_html(report: Report, json_name: str | None = None) -> str:
    metrics = report.metrics
    cards = [
        ("任务成功率", _percent(metrics.task_success_rate), "通过运行 / 全部运行"),
        ("虚假成功率", _percent(metrics.false_success_rate), "声称成功但确定性结果不符"),
        ("重复调用率", _percent(metrics.duplicate_call_rate), "出现重复工具调用的运行占比"),
        ("故障恢复成功率", _percent(metrics.recovery_success_rate), "recovery 分类通过率"),
        ("平均 Token", f"{metrics.avg_tokens:.0f}", "单次任务 token 平均值"),
        ("P95 耗时", f"{metrics.p95_elapsed_ms / 1000:.1f}s", "单次任务端到端耗时"),
        ("平均工具调用", f"{metrics.avg_tool_calls:.1f}", "单次任务工具调用次数"),
        (
            "平均主观分",
            "未启用" if metrics.avg_judge_score is None else f"{metrics.avg_judge_score:.1f}/10",
            "LLM Judge 辅助分，不作为任务成功门槛",
        ),
        (
            "模型费用",
            "未配置单价" if metrics.total_cost is None else f"${metrics.total_cost:.4f}",
            "按配置的每百万 token 单价估算",
        ),
    ]
    summary_rows = "\n".join(
        "<tr>"
        f"<td><code>{html.escape(item.case_id)}</code></td>"
        f"<td>{html.escape(item.name)}</td>"
        f"<td>{html.escape(item.category)}</td>"
        f"<td>{item.passed_attempts}/{item.attempts}</td>"
        f"<td><span class='pill {'ok' if item.passed else 'bad'}'>{'通过' if item.passed else '失败'}</span></td>"
        f"<td>{item.avg_tokens:.0f}</td>"
        f"<td>{_score_text(item.avg_judge_score)}</td>"
        f"<td>{item.p95_elapsed_ms / 1000:.1f}s</td>"
        f"<td>{html.escape(item.capability_gap or '')}</td>"
        "</tr>"
        for item in report.summaries
    )
    category_rows = "\n".join(
        f"<tr><td>{html.escape(category)}</td><td>{_percent(rate)}</td></tr>"
        for category, rate in metrics.category_success.items()
    )
    failure_blocks = "\n".join(
        _failure_block(run) for run in report.runs if not run.passed
    )
    gap_items = (
        "<ul>" + "".join(f"<li>{html.escape(item)}</li>" for item in metrics.capability_gaps) + "</ul>"
        if metrics.capability_gaps
        else "<p class='muted'>本批没有失败用例声明能力缺口。</p>"
    )
    json_note = (
        f"<span>原始数据：<code>{html.escape(json_name)}</code></span>" if json_name else ""
    )
    return f"""<!doctype html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>Agent 评测报告 · {html.escape(report.label)}</title>
<style>
:root {{ --ink:#18212f; --muted:#667085; --line:#e4e7ec; --bg:#f5f7fa; --card:#fff; --ok:#067647; --okbg:#ecfdf3; --bad:#b42318; --badbg:#fef3f2; --accent:#2854c5; }}
* {{ box-sizing:border-box; }}
body {{ margin:0; background:var(--bg); color:var(--ink); font:14px/1.6 -apple-system,BlinkMacSystemFont,"Segoe UI","Microsoft YaHei",sans-serif; }}
main {{ max-width:1280px; margin:0 auto; padding:32px 24px 64px; }}
header {{ display:flex; justify-content:space-between; gap:24px; align-items:flex-start; margin-bottom:24px; }}
h1 {{ font-size:26px; margin:0 0 8px; letter-spacing:-.02em; }}
h2 {{ font-size:17px; margin:30px 0 12px; }}
h3 {{ font-size:14px; margin:0 0 8px; }}
.meta {{ color:var(--muted); display:flex; flex-wrap:wrap; gap:8px 18px; font-size:13px; }}
.cards {{ display:grid; grid-template-columns:repeat(3,minmax(0,1fr)); gap:12px; }}
.card {{ background:var(--card); border:1px solid var(--line); border-radius:10px; padding:16px 18px; }}
.card .label {{ color:var(--muted); font-size:12px; }}
.card .value {{ font-size:25px; font-weight:700; line-height:1.25; margin:8px 0 4px; letter-spacing:-.02em; }}
.card .note {{ color:var(--muted); font-size:12px; }}
.panel {{ background:var(--card); border:1px solid var(--line); border-radius:10px; padding:16px 18px; }}
table {{ width:100%; border-collapse:collapse; background:var(--card); border:1px solid var(--line); border-radius:10px; overflow:hidden; }}
th,td {{ text-align:left; padding:10px 12px; border-bottom:1px solid var(--line); vertical-align:top; }}
th {{ background:#fafbfc; color:var(--muted); font-size:12px; font-weight:600; }}
tr:last-child td {{ border-bottom:0; }}
code,pre {{ font-family:ui-monospace,SFMono-Regular,Consolas,monospace; }}
pre {{ background:#0f172a; color:#e2e8f0; padding:14px; border-radius:8px; overflow:auto; font-size:12px; line-height:1.5; }}
.pill {{ display:inline-block; padding:2px 8px; border-radius:999px; font-weight:600; font-size:12px; }}
.pill.ok {{ color:var(--ok); background:var(--okbg); }}
.pill.bad {{ color:var(--bad); background:var(--badbg); }}
.muted {{ color:var(--muted); }}
.failure {{ margin-top:12px; }}
.failure summary {{ cursor:pointer; font-weight:600; padding:4px 0; }}
.grid2 {{ display:grid; grid-template-columns:1.15fr .85fr; gap:16px; align-items:start; }}
ul {{ margin:8px 0; padding-left:22px; }}
@media (max-width:900px) {{ .cards {{ grid-template-columns:repeat(2,minmax(0,1fr)); }} .grid2 {{ grid-template-columns:1fr; }} header {{ display:block; }} }}
</style>
</head>
<body>
<main>
<header>
  <div>
    <h1>Agent 评测报告</h1>
    <div class="meta">
      <span>标签：<strong>{html.escape(report.label)}</strong></span>
      <span>用例：{report.cases}</span>
      <span>每例尝试：{report.attempts_per_case}</span>
      <span>运行：{metrics.runs}（通过 {metrics.passed_runs}）</span>
      <span>生成：{html.escape(report.generated_at)}</span>
      {json_note}
    </div>
  </div>
</header>
<section class="cards">
{''.join(f"<div class='card'><div class='label'>{html.escape(label)}</div><div class='value'>{html.escape(value)}</div><div class='note'>{html.escape(note)}</div></div>" for label, value, note in cards)}
</section>
<h2>分类通过率</h2>
<div class="grid2">
  <div class="panel">
    <table><thead><tr><th>分类</th><th>通过率</th></tr></thead><tbody>{category_rows}</tbody></table>
  </div>
  <div class="panel">
    <h3>能力缺口</h3>
    {gap_items}
  </div>
</div>
<h2>用例结果</h2>
<table>
<thead><tr><th>ID</th><th>名称</th><th>分类</th><th>通过</th><th>状态</th><th>平均 Token</th><th>主观分</th><th>P95 耗时</th><th>能力缺口</th></tr></thead>
<tbody>{summary_rows}</tbody>
</table>
<h2>失败轨迹</h2>
{failure_blocks or "<div class='panel muted'>本批没有失败运行。</div>"}
</main>
</body>
</html>
"""


def _failure_block(run: RunRecord) -> str:
    failed_checks = [
        {
            "name": check.name,
            "expected": check.expected,
            "actual": check.actual,
            "detail": check.detail,
        }
        for check in run.checks
        if not check.passed
    ]
    tools = [
        {
            "turn": tool.turn,
            "name": tool.name,
            "arguments": tool.arguments,
            "status": tool.status,
            "duplicate": tool.duplicate,
        }
        for tool in run.tools
    ]
    payload = {
        "error": run.error,
        "log_dir": run.log_dir,
        "failed_checks": failed_checks,
        "reply": run.reply_text,
        "tools": tools,
        "actions": [action.model_dump(mode="json") for action in run.actions],
        "events": [event.model_dump(mode="json") for event in run.events],
    }
    title = f"{run.case_id} · 第 {run.attempt}/{run.repeat_total} 次"
    return (
        f"<details class='failure panel' open><summary>{html.escape(title)}"
        f" {'⚠️ 能力缺口：' + html.escape(run.capability_gap) if run.capability_gap else ''}</summary>"
        f"<pre>{html.escape(json.dumps(payload, ensure_ascii=False, indent=2, default=str))}</pre>"
        "</details>"
    )


def _percent(value: float) -> str:
    return f"{value * 100:.1f}%"


def _score_text(value: float | None) -> str:
    return "-" if value is None else f"{value:.1f}"
