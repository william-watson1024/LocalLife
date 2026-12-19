"""命令行入口：python -m agent.evalenv validate|run。"""

from __future__ import annotations

import argparse
import asyncio
import json
import os
import re
import sys
from collections import Counter
from datetime import datetime
from pathlib import Path

from .cases import load_cases
from .judge import JudgeConfig
from .langfuse import LangfuseConfig
from .models import EvalCase
from .report import build_report, write_report
from .runner import EvalOptions, EvalRunner

_PACKAGE_DIR = Path(__file__).resolve().parent
_DEFAULT_CASES = _PACKAGE_DIR / "cases"


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        prog="python -m agent.evalenv",
        description="LocalLife 独立 Agent 评测框架",
    )
    sub = parser.add_subparsers(dest="command", required=True)

    validate_parser = sub.add_parser("validate", help="只校验用例并输出分类数量")
    validate_parser.add_argument("--cases", default=str(_DEFAULT_CASES))
    validate_parser.add_argument("--smoke", action="store_true")

    run_parser = sub.add_parser("run", help="在独立评测环境中运行用例")
    run_parser.add_argument("--cases", default=str(_DEFAULT_CASES))
    run_parser.add_argument("--smoke", action="store_true", help="只运行 tags 含 smoke 的用例")
    run_parser.add_argument("--case", action="append", default=[], help="只运行指定用例 id，可重复")
    run_parser.add_argument("--label", default="eval", help="报告标签")
    run_parser.add_argument("--repeat", type=int, default=None, help="覆盖用例 repeat")
    run_parser.add_argument("--concurrency", type=int, default=1)
    run_parser.add_argument("--output-dir", default=None)
    run_parser.add_argument("--agent-python", default=None)
    run_parser.add_argument("--java-bin", default=None)
    run_parser.add_argument("--java-jar", default=None)
    run_parser.add_argument(
        "--agent-url",
        default=None,
        help="复用外部已运行的 Agent；设置后不启动 Java/Agent/评测栈",
    )
    run_parser.add_argument(
        "--jwt-secret",
        default=os.getenv("JWT_SECRET", "locallife-dev-secret-key-change-in-production-2026"),
    )
    run_parser.add_argument("--mysql-host", default="127.0.0.1")
    run_parser.add_argument("--mysql-port", type=int, default=3306)
    run_parser.add_argument("--mysql-user", default="ll")
    run_parser.add_argument("--mysql-password", default=os.getenv("EVAL_MYSQL_PASSWORD", ""))
    run_parser.add_argument("--mysql-database", default="locallife")
    run_parser.add_argument("--request-timeout", type=float, default=180.0)
    run_parser.add_argument("--judge", action="store_true", help="启用用例中 judge.enabled 的评审")
    run_parser.add_argument("--langfuse", action="store_true", help="把运行轨迹导出到 Langfuse")
    run_parser.add_argument("--price-input-per-million", type=float, default=0.0)
    run_parser.add_argument("--price-output-per-million", type=float, default=0.0)
    run_parser.add_argument("--model", default=os.getenv("AGENT_LLM_MODEL", "deepseek-flash"))
    run_parser.add_argument("--keep-success-logs", action="store_true")
    run_parser.add_argument("--fail-on-failure", action="store_true")

    args = parser.parse_args(argv)
    repo_root = Path(__file__).resolve().parents[2]
    if args.command == "validate":
        cases = load_cases(args.cases)
        if args.smoke:
            cases = [case for case in cases if case.is_smoke]
        print(_case_summary(cases))
        return 0
    return _run(args, repo_root)


def _run(args: argparse.Namespace, repo_root: Path) -> int:
    try:
        cases = load_cases(args.cases)
    except Exception as exc:  # noqa: BLE001
        print(f"用例加载失败: {exc}", file=sys.stderr)
        return 2
    if args.smoke:
        cases = [case for case in cases if case.is_smoke]
    if args.case:
        wanted = set(args.case)
        cases = [case for case in cases if case.id in wanted]
        missing = wanted - {case.id for case in cases}
        if missing:
            print(f"未知用例: {', '.join(sorted(missing))}", file=sys.stderr)
            return 2
    if not cases:
        print("没有符合筛选条件的用例", file=sys.stderr)
        return 2
    if args.repeat is not None and args.repeat < 1:
        print("--repeat 必须 >= 1", file=sys.stderr)
        return 2
    if args.agent_url and not args.mysql_password:
        print("复用外部 Agent 时必须通过 --mysql-password 指定评测库密码", file=sys.stderr)
        return 2

    output_dir = (
        Path(args.output_dir).resolve()
        if args.output_dir
        else (repo_root / "target" / "eval-reports").resolve()
    )
    judge_config = _judge_config(repo_root, args)
    langfuse_config = _langfuse_config(args.langfuse)
    options = EvalOptions(
        repo_root=repo_root,
        output_dir=output_dir,
        agent_python=args.agent_python,
        java_bin=args.java_bin,
        java_jar=Path(args.java_jar) if args.java_jar else None,
        request_timeout_seconds=args.request_timeout,
        concurrency=max(1, args.concurrency),
        retain_success_logs=args.keep_success_logs,
        judge=judge_config,
        langfuse=langfuse_config,
        price_input_per_million=args.price_input_per_million,
        price_output_per_million=args.price_output_per_million,
        model=args.model,
        external_agent_url=args.agent_url,
        external_jwt_secret=args.jwt_secret,
        external_mysql_host=args.mysql_host,
        external_mysql_port=args.mysql_port,
        external_mysql_user=args.mysql_user,
        external_mysql_password=args.mysql_password,
        external_mysql_database=args.mysql_database,
    )
    if langfuse_config.enabled and not langfuse_config.usable:
        print("提示: 已启用 Langfuse 但未配置 LANGFUSE_PUBLIC_KEY/SECRET_KEY，导出将跳过。")
    if args.agent_url:
        print(
            "复用外部 Agent：Runner 不启动/清理 Java、Agent 和评测库；"
            "数据库需由调用方提前准备并在每次任务前重置。"
        )
    total = sum(
        args.repeat if args.repeat is not None else case.repeat for case in cases
    )
    done = 0

    def on_result(record) -> None:
        nonlocal done
        done += 1
        failed = [check.name for check in record.checks if not check.passed]
        state = "PASS" if record.passed else "FAIL"
        print(
            f"[{done}/{total}] {record.case_id} #{record.attempt} {state}"
            + (f" ({', '.join(failed[:4])})" if failed else ""),
            flush=True,
        )

    print(
        f"运行 {len(cases)} 个用例，共 {total} 次；标签={args.label}；并发={options.concurrency}",
        flush=True,
    )
    runner = EvalRunner(options)
    try:
        runs = asyncio.run(
            runner.run(cases, repeat_override=args.repeat, on_result=on_result)
        )
    except KeyboardInterrupt:
        print("已中断", file=sys.stderr)
        return 130
    report = build_report(args.label, cases, runs)
    stamp = datetime.now().strftime("%Y%m%d-%H%M%S")
    safe_label = re.sub(r"[^A-Za-z0-9_.-]+", "-", args.label).strip("-") or "eval"
    output_dir.mkdir(parents=True, exist_ok=True)
    json_path = output_dir / f"{stamp}-{safe_label}.json"
    html_path = output_dir / f"{stamp}-{safe_label}.html"
    write_report(report, json_path, html_path)
    metrics = report.metrics
    print(
        "完成："
        f"通过 {metrics.passed_runs}/{metrics.runs}，"
        f"任务成功率 {metrics.task_success_rate:.1%}，"
        f"虚假成功率 {metrics.false_success_rate:.1%}，"
        f"重复调用率 {metrics.duplicate_call_rate:.1%}，"
        f"平均 Token {metrics.avg_tokens:.0f}，"
        f"P95 耗时 {metrics.p95_elapsed_ms / 1000:.1f}s"
    )
    print(f"JSON: {json_path}")
    print(f"HTML: {html_path}")
    if args.fail_on_failure and metrics.passed_runs != metrics.runs:
        return 1
    return 0


def _case_summary(cases: list[EvalCase]) -> str:
    counts = Counter(case.category for case in cases)
    smoke = sum(1 for case in cases if case.is_smoke)
    parts = ", ".join(f"{key}={counts[key]}" for key in sorted(counts))
    return f"cases={len(cases)} smoke={smoke} [{parts}]"


def _judge_config(repo_root: Path, args: argparse.Namespace) -> JudgeConfig:
    local = _local_agent_env(repo_root / "agent" / ".env")
    api_key = (
        os.getenv("EVAL_JUDGE_API_KEY")
        or os.getenv("DS_API_KEY")
        or os.getenv("AGENT_LLM_API_KEY")
        or local.get("DS_API_KEY")
        or local.get("AGENT_LLM_API_KEY")
        or ""
    )
    return JudgeConfig(
        enabled=args.judge,
        api_key=api_key,
        base_url=(
            os.getenv("EVAL_JUDGE_BASE_URL")
            or os.getenv("AGENT_LLM_BASE_URL")
            or local.get("AGENT_LLM_BASE_URL")
            or "https://api.deepseek.com"
        ),
        model=(
            os.getenv("EVAL_JUDGE_MODEL")
            or os.getenv("AGENT_LLM_MODEL")
            or local.get("AGENT_LLM_MODEL")
            or "deepseek-flash"
        ),
    )


def _langfuse_config(enabled: bool) -> LangfuseConfig:
    return LangfuseConfig(
        enabled=enabled,
        host=os.getenv("LANGFUSE_HOST", "https://cloud.langfuse.com"),
        public_key=os.getenv("LANGFUSE_PUBLIC_KEY", ""),
        secret_key=os.getenv("LANGFUSE_SECRET_KEY", ""),
        environment=os.getenv("LANGFUSE_ENVIRONMENT", "eval"),
    )


def _local_agent_env(path: Path) -> dict[str, str]:
    """只取模型凭据相关键，不把本地业务库配置带进评测进程。"""
    if not path.is_file():
        return {}
    wanted = {
        "DS_API_KEY",
        "AGENT_LLM_API_KEY",
        "AGENT_LLM_BASE_URL",
        "AGENT_LLM_MODEL",
    }
    values: dict[str, str] = {}
    for raw in path.read_text(encoding="utf-8", errors="replace").splitlines():
        line = raw.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        key, value = line.split("=", 1)
        key, value = key.strip(), value.strip()
        if len(value) >= 2 and value[0] == value[-1] and value[0] in {"'", '"'}:
            value = value[1:-1]
        if key in wanted:
            values[key] = value
    return values


if __name__ == "__main__":
    raise SystemExit(main())
