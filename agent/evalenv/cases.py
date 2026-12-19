"""YAML 评测用例加载器。"""

from __future__ import annotations

from pathlib import Path
from typing import Any

import yaml
from pydantic import ValidationError

from .models import EvalCase


class CaseLoadError(ValueError):
    """用例文件缺少字段或字段值非法。"""


def _case_dicts(raw: Any) -> list[Any]:
    if isinstance(raw, list):
        return raw
    if isinstance(raw, dict) and isinstance(raw.get("cases"), list):
        return list(raw["cases"])
    return [raw]


def _validate(raw: Any, path: Path, index: int) -> EvalCase:
    try:
        return EvalCase.model_validate(raw)
    except ValidationError as exc:
        location = f"{path} cases[{index}]"
        raise CaseLoadError(f"{location} invalid: {exc}") from None


def load_case_file(path: str | Path) -> list[EvalCase]:
    file_path = Path(path)
    try:
        raw = yaml.safe_load(file_path.read_text(encoding="utf-8"))
    except OSError as exc:
        raise CaseLoadError(f"cannot read {file_path}: {exc}") from None
    except yaml.YAMLError as exc:
        raise CaseLoadError(f"invalid YAML in {file_path}: {exc}") from None
    if raw is None:
        raise CaseLoadError(f"{file_path} is empty")
    cases = [
        _validate(item, file_path, index)
        for index, item in enumerate(_case_dicts(raw))
    ]
    if not cases:
        raise CaseLoadError(f"{file_path} contains no cases")
    return cases


def load_cases(path: str | Path) -> list[EvalCase]:
    source = Path(path)
    if source.is_dir():
        files = sorted(
            item
            for item in source.iterdir()
            if item.is_file() and item.suffix.lower() in {".yaml", ".yml"}
        )
        if not files:
            raise CaseLoadError(f"no YAML case files under {source}")
    elif source.is_file():
        files = [source]
    else:
        raise CaseLoadError(f"cases path does not exist: {source}")

    cases: list[EvalCase] = []
    for file_path in files:
        cases.extend(load_case_file(file_path))

    seen: set[str] = set()
    duplicates: set[str] = set()
    for case in cases:
        if case.id in seen:
            duplicates.add(case.id)
        seen.add(case.id)
    if duplicates:
        raise CaseLoadError(f"duplicate case ids: {', '.join(sorted(duplicates))}")
    return sorted(cases, key=lambda item: item.id)
