from __future__ import annotations

import copy
import json
import re
import sys
import unittest
from contextlib import contextmanager
from datetime import date, datetime, timedelta
from decimal import Decimal, InvalidOperation
from pathlib import Path
from typing import Any
from unittest import mock

_AGENT_ROOT = Path(__file__).resolve().parents[1]
_REPO_ROOT = _AGENT_ROOT.parent
for _path in (_AGENT_ROOT, _REPO_ROOT):
    if str(_path) not in sys.path:
        sys.path.insert(0, str(_path))

try:
    import pymysql
    from pymysql.err import IntegrityError as MySQLIntegrityError
except ImportError:  # pragma: no cover - requirements.txt includes PyMySQL
    pymysql = None

    class MySQLIntegrityError(Exception):
        pass


# 第一阶段只写测试：模块未实现时，用 try import + 断言红灯，不做 collection error。
try:
    from evalenv import fixtures as fixtures_module
except ImportError:
    try:
        from agent.evalenv import fixtures as fixtures_module
    except ImportError:
        fixtures_module = None


SCHEMA_PATH = _REPO_ROOT / "db" / "init" / "schema.sql"
ORDER_STATUSES_JAVA = (
    _REPO_ROOT
    / "src/main/java/com/locallife/common/payment/OrderStatuses.java"
)
PAYMENT_REFUND_JAVA = (
    _REPO_ROOT
    / "src/main/java/com/locallife/payment/entity/PaymentRefund.java"
)
PAYMENT_RECORD_JAVA = (
    _REPO_ROOT
    / "src/main/java/com/locallife/payment/entity/PaymentRecord.java"
)
REFUND_REASONS_JAVA = (
    _REPO_ROOT
    / "src/main/java/com/locallife/common/payment/RefundReasons.java"
)
USER_COUPON_JAVA = (
    _REPO_ROOT
    / "src/main/java/com/locallife/coupon/entity/UserCoupon.java"
)
MERCHANT_JAVA = (
    _REPO_ROOT
    / "src/main/java/com/locallife/merchant/entity/Merchant.java"
)

ORDER_KEYS = {
    "paid_unused_order",
    "verified_order",
    "refunding_order",
    "refunded_order",
    "foreign_order",
}
REQUIRED_TABLES = {
    "user",
    "merchant",
    "product",
    "coupon_template",
    "user_coupon",
    "orders",
    "payment_record",
    "payment_refund",
    "order_after_sale",
    "order_voucher_route",
    "order_verification",
    "merchant_verification",
    "merchant_order",
    "admin_order_index",
}


# ---------------------------------------------------------------------------
# Java 常量读取
# ---------------------------------------------------------------------------


def _java_int_constants(path: Path) -> dict[str, int]:
    text = path.read_text(encoding="utf-8")
    return {
        name: int(value)
        for name, value in re.findall(
            r"public\s+static\s+final\s+int\s+(\w+)\s*=\s*(-?\d+)\s*;",
            text,
        )
    }


def _java_string_constants(path: Path) -> dict[str, str]:
    text = path.read_text(encoding="utf-8")
    return {
        name: value
        for name, value in re.findall(
            r'public\s+static\s+final\s+String\s+(\w+)\s*=\s*"([^"]*)"\s*;',
            text,
        )
    }


def _java_reason_codes() -> set[str]:
    strings = _java_string_constants(REFUND_REASONS_JAVA)
    text = REFUND_REASONS_JAVA.read_text(encoding="utf-8")
    match = re.search(r"Set\.of\(([^)]*)\)", text)
    if match is None:
        raise AssertionError("RefundReasons.CODES must be declared with Set.of(...)")
    codes: set[str] = set()
    for raw in match.group(1).split(","):
        token = raw.strip()
        if not token:
            continue
        if token.startswith('"') and token.endswith('"'):
            codes.add(token[1:-1])
        else:
            codes.add(strings[token])
    return codes


# ---------------------------------------------------------------------------
# schema 解析：用于构造只使用 schema.sql 逻辑表的假数据库
# ---------------------------------------------------------------------------


class _TableInfo:
    def __init__(
        self,
        columns: list[str],
        auto_increment_column: str | None,
        unique_keys: list[tuple[str, ...]],
        defaults: dict[str, str],
    ) -> None:
        self.columns = columns
        self.auto_increment_column = auto_increment_column
        self.unique_keys = unique_keys
        self.defaults = defaults


def _parse_schema(path: Path) -> dict[str, _TableInfo]:
    text = path.read_text(encoding="utf-8")
    tables: dict[str, _TableInfo] = {}
    for match in re.finditer(
        r"CREATE\s+TABLE\s+IF\s+NOT\s+EXISTS\s+`?(\w+)`?\s*\((.*?)\)\s*ENGINE=",
        text,
        re.IGNORECASE | re.DOTALL,
    ):
        table = match.group(1)
        body = match.group(2)
        columns: list[str] = []
        auto_column: str | None = None
        defaults: dict[str, str] = {}
        for line in body.splitlines():
            col_match = re.match(r"\s*`([A-Za-z_]\w*)`\s+(.*)", line)
            if col_match is None:
                continue
            column = col_match.group(1)
            definition = col_match.group(2)
            columns.append(column)
            default_match = re.search(
                r"\bDEFAULT\s+('(?:[^']|'')*'|\S+)", definition, re.IGNORECASE
            )
            if default_match is not None:
                defaults[column] = default_match.group(1)
            if "AUTO_INCREMENT" in definition.upper() and auto_column is None:
                auto_column = column
        unique_keys: list[tuple[str, ...]] = []
        for key_match in re.finditer(
            r"(?:PRIMARY\s+KEY|UNIQUE\s+KEY\s+`?[A-Za-z_]\w*`?)\s*\(([^)]+)\)",
            body,
            re.IGNORECASE,
        ):
            key_columns = tuple(
                item.strip().strip("`")
                for item in key_match.group(1).split(",")
                if item.strip()
            )
            if key_columns:
                unique_keys.append(key_columns)
        tables[table] = _TableInfo(columns, auto_column, unique_keys, defaults)
    return tables


_SCHEMA = _parse_schema(SCHEMA_PATH)


# ---------------------------------------------------------------------------
# 假 pymysql 连接：记录 SQL、模拟事务与唯一键，不连接真实 MySQL
# ---------------------------------------------------------------------------


class _ParamBinder:
    def __init__(self, params: Any) -> None:
        if isinstance(params, dict):
            self._dict: dict[str, Any] | None = params
            self._seq: list[Any] | None = None
            self._index = 0
        elif params is None:
            self._dict = None
            self._seq = []
            self._index = 0
        elif isinstance(params, (list, tuple)):
            self._dict = None
            self._seq = list(params)
            self._index = 0
        else:
            self._dict = None
            self._seq = [params]
            self._index = 0

    def positional(self) -> Any:
        if self._seq is None or self._index >= len(self._seq):
            return None
        value = self._seq[self._index]
        self._index += 1
        return value

    def named(self, name: str) -> Any:
        if self._dict is None:
            return None
        return self._dict.get(name)


def _matching_paren(text: str, start: int) -> int:
    depth = 0
    quote: str | None = None
    escaped = False
    for index in range(start, len(text)):
        char = text[index]
        if quote is not None:
            if escaped:
                escaped = False
            elif char == "\\":
                escaped = True
            elif char == quote:
                quote = None
            continue
        if char in ("'", '"'):
            quote = char
        elif char == "(":
            depth += 1
        elif char == ")":
            depth -= 1
            if depth == 0:
                return index
    raise ValueError(f"unbalanced parentheses in SQL: {text!r}")


def _split_top_level(text: str, separator: str = ",") -> list[str]:
    parts: list[str] = []
    depth = 0
    quote: str | None = None
    escaped = False
    start = 0
    for index, char in enumerate(text):
        if quote is not None:
            if escaped:
                escaped = False
            elif char == "\\":
                escaped = True
            elif char == quote:
                quote = None
            continue
        if char in ("'", '"'):
            quote = char
        elif char == "(":
            depth += 1
        elif char == ")":
            depth -= 1
        elif char == separator and depth == 0:
            parts.append(text[start:index])
            start = index + 1
    parts.append(text[start:])
    return parts


def _split_conditions(where: str) -> list[str]:
    parts: list[str] = []
    depth = 0
    quote: str | None = None
    start = 0
    index = 0
    upper = where.upper()
    while index < len(where):
        char = where[index]
        if quote is not None:
            if char == quote and where[index - 1 : index] != "\\":
                quote = None
            index += 1
            continue
        if char in ("'", '"'):
            quote = char
            index += 1
            continue
        if char == "(":
            depth += 1
        elif char == ")":
            depth -= 1
        elif depth == 0 and upper.startswith(" AND ", index):
            parts.append(where[start:index])
            start = index + 5
            index += 5
            continue
        index += 1
    parts.append(where[start:])
    return [part.strip() for part in parts if part.strip()]


def _strip_identifier(value: str) -> str:
    value = value.strip()
    if "." in value:
        value = value.split(".")[-1]
    return value.strip("`\"[] ")


def _parse_sql_value(token: str, binder: _ParamBinder, *, allow_none: bool = True) -> Any:
    token = token.strip()
    if token == "%s":
        return binder.positional()
    named = re.fullmatch(r"%\((\w+)\)s", token)
    if named:
        return binder.named(named.group(1))
    if token.upper() == "NULL":
        return None if allow_none else None
    if token.lower() in ("current_timestamp", "current_timestamp()", "now()"):
        return datetime.now()
    if token.lower() in ("curdate()", "current_date", "current_date()"):
        return date.today()
    if len(token) >= 2 and token[0] in ("'", '"') and token[-1] == token[0]:
        quote = token[0]
        inner = token[1:-1]
        return inner.replace(quote * 2, quote).replace("\\'", "'").replace('\\"', '"')
    if re.fullmatch(r"-?\d+", token):
        return int(token)
    if re.fullmatch(r"-?\d+\.\d+", token):
        return Decimal(token)
    if token.upper() == "TRUE":
        return 1
    if token.upper() == "FALSE":
        return 0
    return token


def _parse_default(token: str) -> Any:
    token = token.strip()
    if token.upper() == "NULL":
        return None
    if token.lower() in ("current_timestamp", "current_timestamp()", "now()"):
        return datetime.now()
    if len(token) >= 2 and token[0] in ("'", '"') and token[-1] == token[0]:
        quote = token[0]
        return token[1:-1].replace(quote * 2, quote)
    if re.fullmatch(r"-?\d+", token):
        return int(token)
    if re.fullmatch(r"-?\d+\.\d+", token):
        return Decimal(token)
    return token


def _parse_insert(
    sql: str, params: Any
) -> tuple[str, list[dict[str, Any]], bool, bool, bool]:
    ignore = bool(re.match(r"\s*INSERT\s+IGNORE\s+INTO\b", sql, re.IGNORECASE))
    replace = bool(re.match(r"\s*REPLACE\s+INTO\b", sql, re.IGNORECASE))
    pattern = (
        r"\s*REPLACE\s+INTO\s+`?(\w+)`?\s*(?:\(([^)]*)\))?\s*VALUES\s*(.*)$"
        if replace
        else r"\s*INSERT\s+(?:IGNORE\s+)?INTO\s+`?(\w+)`?\s*(?:\(([^)]*)\))?\s*VALUES\s*(.*)$"
    )
    match = re.match(pattern, sql, re.IGNORECASE | re.DOTALL)
    if match is None:
        raise ValueError(f"unsupported INSERT fixture SQL: {sql}")
    table = match.group(1)
    columns_raw = match.group(2)
    values_part = match.group(3)
    upsert = bool(
        re.search(r"\bON\s+DUPLICATE\s+KEY\s+UPDATE\b", values_part, re.IGNORECASE)
    )
    values_part = re.split(
        r"\bON\s+DUPLICATE\s+KEY\s+UPDATE\b", values_part, maxsplit=1, flags=re.IGNORECASE
    )[0]
    if columns_raw:
        columns = [
            _strip_identifier(item)
            for item in columns_raw.split(",")
            if item.strip()
        ]
    else:
        columns = list(_SCHEMA[table].columns)

    groups: list[str] = []
    index = 0
    while index < len(values_part):
        if values_part[index] == "(":
            end = _matching_paren(values_part, index)
            groups.append(values_part[index + 1 : end])
            index = end + 1
        else:
            index += 1
    if not groups:
        raise ValueError(f"INSERT without VALUES tuple: {sql}")

    binder = _ParamBinder(params)
    rows: list[dict[str, Any]] = []
    for group in groups:
        tokens = _split_top_level(group, ",")
        if len(tokens) != len(columns):
            raise ValueError(
                f"INSERT column/value count mismatch for {table}: {len(columns)} != {len(tokens)}"
            )
        row = {
            column: _parse_sql_value(token, binder)
            for column, token in zip(columns, tokens)
        }
        rows.append(row)
    return table, rows, ignore, upsert, replace


def _normalize_compare(value: Any) -> Any:
    if isinstance(value, Decimal):
        return value
    if isinstance(value, (int, float)) and not isinstance(value, bool):
        return Decimal(str(value))
    if isinstance(value, str):
        try:
            return Decimal(value)
        except InvalidOperation:
            return value
    return value


def _values_equal(left: Any, right: Any) -> bool:
    if left is None or right is None:
        return left is right
    if isinstance(left, (datetime, date)) or isinstance(right, (datetime, date)):
        left_dt = _as_datetime(left) if not isinstance(left, date) or isinstance(left, datetime) else left
        right_dt = _as_datetime(right) if not isinstance(right, date) or isinstance(right, datetime) else right
        return left_dt == right_dt
    return _normalize_compare(left) == _normalize_compare(right)


class _FakeCursor:
    def __init__(self, conn: "_FakeConnection") -> None:
        self._conn = conn
        self._results: list[dict[str, Any]] = []
        self._index = 0
        self._rowcount = -1
        self.closed = False

    def __enter__(self) -> "_FakeCursor":
        return self

    def __exit__(self, exc_type: Any, exc: Any, tb: Any) -> None:
        self.close()

    def close(self) -> None:
        self.closed = True

    @property
    def rowcount(self) -> int:
        return self._rowcount

    @property
    def lastrowid(self) -> int | None:
        return self._conn.lastrowid

    def execute(self, sql: str, params: Any = None) -> int:
        self._rowcount = self._conn._execute(sql, params)
        self._results = [dict(row) for row in self._conn._last_results]
        self._index = 0
        return self._rowcount

    def executemany(self, sql: str, params_seq: Any) -> int:
        total = 0
        for params in params_seq:
            total += self.execute(sql, params)
        self._rowcount = total
        return total

    def fetchone(self) -> dict[str, Any] | None:
        if self._index >= len(self._results):
            return None
        row = dict(self._results[self._index])
        self._index += 1
        return row

    def fetchall(self) -> list[dict[str, Any]]:
        rows = [dict(row) for row in self._results[self._index :]]
        self._index = len(self._results)
        return rows


class _FakeConnection:
    def __init__(self, initial: dict[str, list[dict[str, Any]]] | None = None) -> None:
        self.committed: dict[str, list[dict[str, Any]]] = {
            table: [] for table in _SCHEMA
        }
        if initial:
            for table, rows in initial.items():
                self.committed.setdefault(table, [])
                self.committed[table] = copy.deepcopy(rows)
        self._working: dict[str, list[dict[str, Any]]] | None = None
        self.commit_count = 0
        self.rollback_count = 0
        self.begin_count = 0
        self.close_count = 0
        self.autocommit_calls: list[Any] = []
        self._autocommit = False
        self.close_called = False
        self.executed: list[tuple[str, Any]] = []
        self.lastrowid: int | None = 0
        self.last_rowcount = -1
        self._last_results: list[dict[str, Any]] = []
        self.insert_successes = 0
        self.fail_after_inserts: int | None = None
        self.fail_exc: BaseException | None = None
        self.fail_commit_once: BaseException | None = None

    def cursor(self) -> _FakeCursor:
        return _FakeCursor(self)

    def begin(self) -> None:
        self.begin_count += 1
        self._ensure_tx()

    def commit(self) -> None:
        if self.fail_commit_once is not None:
            exc = self.fail_commit_once
            self.fail_commit_once = None
            raise exc
        if self._working is not None:
            self.committed = self._working
            self._working = None
        self.commit_count += 1

    def rollback(self) -> None:
        self._working = None
        self.rollback_count += 1

    def close(self) -> None:
        self.close_count += 1
        self.close_called = True

    def autocommit(self, value: Any = None) -> Any:
        if value is None:
            return self._autocommit
        self.autocommit_calls.append(value)
        self._autocommit = bool(value)
        return None

    def __enter__(self) -> "_FakeConnection":
        return self

    def __exit__(self, exc_type: Any, exc: Any, tb: Any) -> None:
        if exc_type is not None:
            self.rollback()

    def table(self, name: str) -> list[dict[str, Any]]:
        return copy.deepcopy(self.committed.get(name, []))

    def snapshot(self) -> dict[str, list[dict[str, Any]]]:
        return copy.deepcopy(self.committed)

    def _ensure_tx(self) -> None:
        if self._working is None:
            self._working = copy.deepcopy(self.committed)

    def _working_table(self, name: str) -> list[dict[str, Any]]:
        self._ensure_tx()
        assert self._working is not None
        return self._working.setdefault(name, [])

    def _find_duplicate(
        self, table: str, row: dict[str, Any]
    ) -> dict[str, Any] | None:
        info = _SCHEMA.get(table)
        if info is None:
            return None
        rows = self._working_table(table)
        for key in info.unique_keys:
            if any(column not in row or row[column] is None for column in key):
                continue
            for existing in rows:
                if all(_values_equal(existing.get(column), row[column]) for column in key):
                    return existing
        return None

    def _assign_auto_id(self, table: str, row: dict[str, Any]) -> None:
        info = _SCHEMA.get(table)
        if info is None:
            return
        for column, default in info.defaults.items():
            if column not in row:
                row[column] = _parse_default(default)
        if info.auto_increment_column is None:
            return
        column = info.auto_increment_column
        if row.get(column) is not None:
            return
        rows = self._working_table(table)
        numbers = [
            int(item[column])
            for item in rows
            if isinstance(item.get(column), (int, float))
        ]
        row[column] = (max(numbers) + 1) if numbers else 1

    def _handle_insert(self, sql: str, params: Any) -> int:
        if (
            self.fail_after_inserts is not None
            and self.insert_successes >= self.fail_after_inserts
        ):
            raise self.fail_exc or RuntimeError("injected fixture insert failure")
        table, rows, ignore, upsert, replace = _parse_insert(sql, params)
        if table not in _SCHEMA:
            raise AssertionError(f"table {table!r} is not defined in db/init/schema.sql")
        affected = 0
        for row in rows:
            self._assign_auto_id(table, row)
            existing = self._find_duplicate(table, row)
            if existing is not None:
                if ignore:
                    self.last_rowcount = 0
                    continue
                if replace:
                    self._working_table(table).remove(existing)
                    self._working_table(table).append(row)
                    affected += 2
                elif upsert:
                    # 真实 fixture 禁止 upsert；这里模拟覆盖，方便重复插入测试明确红灯。
                    existing.update(row)
                    affected += 2
                else:
                    self.lastrowid = None
                    raise MySQLIntegrityError(
                        1062,
                        f"Duplicate entry for key in table {table}",
                    )
            else:
                self._working_table(table).append(row)
                affected += 1
            if row.get("id") is not None:
                self.lastrowid = row.get("id")
            self.insert_successes += 1
        self.last_rowcount = affected
        return affected

    def _handle_select(self, sql: str, params: Any) -> list[dict[str, Any]]:
        stripped = sql.strip().rstrip(";")
        last_id = re.match(
            r"\s*SELECT\s+LAST_INSERT_ID\s*\(\s*\)\s*(?:AS\s+`?(\w+)`?)?\s*$",
            stripped,
            re.IGNORECASE,
        )
        if last_id:
            alias = last_id.group(1) or "LAST_INSERT_ID()"
            return [{alias: self.lastrowid}]
        match = re.match(
            r"\s*SELECT\s+(?P<cols>.+?)\s+FROM\s+`?(?P<table>\w+)`?"
            r"(?:\s+WHERE\s+(?P<where>.*?))?"
            r"(?:\s+ORDER\s+BY\s+(?P<order>.*?))?"
            r"(?:\s+LIMIT\s+(?P<limit>\d+))?\s*$",
            stripped,
            re.IGNORECASE | re.DOTALL,
        )
        if match is None:
            return []
        table = match.group("table")
        if table not in _SCHEMA:
            raise AssertionError(f"table {table!r} is not defined in db/init/schema.sql")
        rows = self._working_table(table)
        where = match.group("where")
        if where:
            rows = self._filter_rows(rows, where, params)
        else:
            # 即使没有 WHERE 也消耗一次参数绑定器的可能性没有意义，不需要处理。
            pass
        order = match.group("order")
        if order:
            order_parts = _split_top_level(order, ",")
            for part in reversed(order_parts):
                bits = part.strip().split()
                column = _strip_identifier(bits[0])
                descending = len(bits) > 1 and bits[1].upper() == "DESC"
                rows = sorted(
                    rows,
                    key=lambda item: (
                        item.get(column) is None,
                        str(item.get(column)),
                    ),
                    reverse=descending,
                )
        limit = match.group("limit")
        if limit is not None:
            rows = rows[: int(limit)]

        cols_sql = match.group("cols").strip()
        if re.fullmatch(r"(?is).*COUNT\s*\(\s*\*\s*\).*", cols_sql) and "," not in cols_sql:
            alias_match = re.search(r"\bAS\s+`?(\w+)`?\s*$", cols_sql, re.IGNORECASE)
            alias = alias_match.group(1) if alias_match else "COUNT(*)"
            return [{alias: len(rows)}]
        if cols_sql == "*":
            return [dict(row) for row in rows]
        selected: list[dict[str, Any]] = []
        for row in rows:
            item: dict[str, Any] = {}
            for col_expr in _split_top_level(cols_sql, ","):
                expr = col_expr.strip()
                alias_match = re.match(
                    r"(?is)(.+?)\s+AS\s+`?(\w+)`?$", expr
                )
                if alias_match:
                    expr = alias_match.group(1).strip()
                    alias = alias_match.group(2)
                else:
                    alias = None
                if expr == "*":
                    item.update(row)
                    continue
                column = _strip_identifier(expr)
                output_name = alias or column
                item[output_name] = row.get(column)
            selected.append(item)
        return selected

    def _filter_rows(
        self, rows: list[dict[str, Any]], where: str, params: Any
    ) -> list[dict[str, Any]]:
        binder = _ParamBinder(params)
        checks: list[Any] = []
        for condition in _split_conditions(where):
            if re.fullmatch(r"(?is).+\bIS\s+NULL\b", condition):
                column = _strip_identifier(condition.split()[0])
                checks.append(lambda row, column=column: row.get(column) is None)
                continue
            if re.fullmatch(r"(?is).+\bIS\s+NOT\s+NULL\b", condition):
                column = _strip_identifier(condition.split()[0])
                checks.append(lambda row, column=column: row.get(column) is not None)
                continue
            match = re.match(
                r"(?is)^(.+?)\s*(=|>=|<=|!=|<>|>|<)\s*(.+)$", condition
            )
            if match is None:
                continue
            column = _strip_identifier(match.group(1))
            operator = match.group(2)
            right = _parse_sql_value(match.group(3), binder)

            def check(
                row: dict[str, Any],
                column: str = column,
                operator: str = operator,
                right: Any = right,
            ) -> bool:
                left = row.get(column)
                if operator == "=":
                    return _values_equal(left, right)
                if operator in ("!=", "<>"):
                    return not _values_equal(left, right)
                left_num = _normalize_compare(left)
                right_num = _normalize_compare(right)
                try:
                    if operator == ">":
                        return left_num > right_num
                    if operator == "<":
                        return left_num < right_num
                    if operator == ">=":
                        return left_num >= right_num
                    if operator == "<=":
                        return left_num <= right_num
                except TypeError:
                    return False
                return False

            checks.append(check)
        return [
            row
            for row in rows
            if all(check(row) for check in checks)
        ]

    def _execute(self, sql: str, params: Any = None) -> int:
        self.executed.append((sql, params))
        self._ensure_tx()
        upper = sql.lstrip().upper()
        self._last_results = []
        if upper.startswith("INSERT") or upper.startswith("REPLACE"):
            return self._handle_insert(sql, params)
        if upper.startswith("SELECT"):
            self._last_results = self._handle_select(sql, params)
            self.last_rowcount = len(self._last_results)
            return self.last_rowcount
        if upper.startswith("SET") or upper.startswith("BEGIN"):
            self.last_rowcount = 0
            return 0
        if upper.startswith("UPDATE"):
            # fixture 不应依赖 UPDATE 修改已有行；如出现，只记录不模拟。
            self.last_rowcount = 1
            return 1
        self.last_rowcount = 0
        return 0


def _as_datetime(value: Any) -> Any:
    if value is None:
        return None
    if isinstance(value, datetime):
        return value
    if isinstance(value, date):
        return datetime(value.year, value.month, value.day)
    if isinstance(value, str):
        text = value.strip().replace("Z", "+00:00")
        for parser in (
            datetime.fromisoformat,
            lambda item: datetime.strptime(item, "%Y-%m-%d %H:%M:%S"),
            lambda item: datetime.strptime(item, "%Y-%m-%d"),
        ):
            try:
                return parser(text)
            except ValueError:
                continue
    return None


def _decimal(value: Any) -> Decimal:
    if isinstance(value, Decimal):
        return value
    return Decimal(str(value))


class EvalFixturesTestCase(unittest.TestCase):
    def setUp(self) -> None:
        self.assertIsNotNone(
            fixtures_module,
            "agent/evalenv/fixtures.py is missing: P0-4A seed fixtures are not implemented yet",
        )
        seed = getattr(fixtures_module, "seed", None)
        self.assertTrue(
            callable(seed),
            "agent/evalenv/fixtures.py must expose callable seed(conn)",
        )
        self.seed = seed

    @contextmanager
    def _forbid_new_connections(self):
        if pymysql is None:
            yield
            return
        with mock.patch.object(
            pymysql,
            "connect",
            side_effect=AssertionError("seed(conn) must use the provided connection"),
        ):
            yield

    def _run_seed(self) -> tuple[dict[str, Any], _FakeConnection]:
        conn = _FakeConnection()
        with self._forbid_new_connections():
            result = self.seed(conn)
        return result, conn

    def _rows(self, conn: _FakeConnection, table: str) -> list[dict[str, Any]]:
        return conn.table(table)

    @staticmethod
    def _order_rows_by_key(
        result: dict[str, Any], conn: _FakeConnection
    ) -> dict[str, dict[str, Any]]:
        orders = {
            row["order_no"]: row
            for row in conn.table("orders")
        }
        return {
            key: orders[result["orders"][key]]
            for key in ORDER_KEYS
        }

    # ---------- 接口 / 返回契约 / 事务 ----------

    def test_seed_returns_json_serializable_contract(self) -> None:
        result, conn = self._run_seed()

        self.assertIsInstance(result, dict)
        self.assertIn("userId", result)
        self.assertIn("otherUserId", result)
        self.assertIn("orders", result)
        self.assertIsInstance(result["userId"], int)
        self.assertIsInstance(result["otherUserId"], int)
        self.assertNotIsInstance(result["userId"], bool)
        self.assertNotIsInstance(result["otherUserId"], bool)
        self.assertGreater(result["userId"], 0)
        self.assertGreater(result["otherUserId"], 0)
        self.assertNotEqual(result["userId"], result["otherUserId"])

        orders = result["orders"]
        self.assertIsInstance(orders, dict)
        self.assertEqual(ORDER_KEYS, set(orders))
        for key, order_no in orders.items():
            self.assertIsInstance(order_no, str, f"{key} must map to orderNo string")
            self.assertTrue(order_no, f"{key} orderNo must not be empty")
            self.assertLessEqual(len(order_no), 32)

        order_nos = [orders[key] for key in sorted(ORDER_KEYS)]
        self.assertEqual(len(order_nos), len(set(order_nos)), "order numbers must be distinct")

        encoded = json.dumps(result, ensure_ascii=False)
        self.assertEqual(result, json.loads(encoded))
        self.assertTrue(conn.executed, "seed must execute SQL on the provided connection")

    def test_success_commits_once_uses_given_connection_and_never_closes_it(self) -> None:
        conn = _FakeConnection()
        with self._forbid_new_connections():
            self.seed(conn)

        self.assertEqual(1, conn.commit_count, "seed must commit exactly once on success")
        self.assertEqual(0, conn.rollback_count, "successful seed must not roll back")
        self.assertEqual(0, conn.close_count, "seed must not close caller-owned connection")
        self.assertFalse(conn.close_called)
        self.assertFalse(conn.autocommit_calls, "seed must keep caller autocommit=False")
        self.assertFalse(conn.autocommit())
        self.assertGreater(len(conn.executed), 0)

    def test_seed_is_deterministic_across_fresh_empty_connections(self) -> None:
        first, first_conn = self._run_seed()
        second, second_conn = self._run_seed()

        self.assertEqual(first, second)
        self.assertEqual(
            sorted(first_conn.table("orders"), key=lambda row: row["order_no"]),
            sorted(second_conn.table("orders"), key=lambda row: row["order_no"]),
        )

    def test_midway_insert_failure_rolls_back_all_rows_and_reraises(self) -> None:
        conn = _FakeConnection()
        error = RuntimeError("injected fixture failure")
        conn.fail_after_inserts = 4
        conn.fail_exc = error
        with self._forbid_new_connections():
            with self.assertRaises(RuntimeError) as caught:
                self.seed(conn)
        self.assertIs(error, caught.exception)
        self.assertEqual(0, conn.commit_count, "failed seed must not commit")
        self.assertGreaterEqual(conn.rollback_count, 1, "failed seed must roll back")
        self.assertGreaterEqual(
            conn.insert_successes,
            4,
            "failure must happen after partial writes to prove rollback",
        )
        self.assertEqual(
            {},
            {table: rows for table, rows in conn.committed.items() if rows},
            "rolled-back transaction must not leave committed rows",
        )

    def test_commit_failure_rolls_back_and_reraises(self) -> None:
        conn = _FakeConnection()
        error = RuntimeError("injected commit failure")
        conn.fail_commit_once = error
        with self._forbid_new_connections():
            with self.assertRaises(RuntimeError) as caught:
                self.seed(conn)
        self.assertIs(error, caught.exception)
        self.assertGreaterEqual(conn.rollback_count, 1, "commit failure must trigger rollback")
        self.assertEqual(
            {},
            {table: rows for table, rows in conn.committed.items() if rows},
        )

    def test_duplicate_seed_fails_rolls_back_and_does_not_overwrite(self) -> None:
        conn = _FakeConnection()
        with self._forbid_new_connections():
            self.seed(conn)
        before = conn.snapshot()
        commits_before = conn.commit_count

        with self._forbid_new_connections():
            with self.assertRaises(MySQLIntegrityError):
                self.seed(conn)

        self.assertEqual(commits_before, conn.commit_count, "duplicate seed must not commit")
        self.assertGreaterEqual(conn.rollback_count, 1, "duplicate seed failure must roll back")
        self.assertEqual(before, conn.snapshot(), "duplicate seed must not overwrite existing rows")
        self.assertEqual(before["orders"], conn.snapshot()["orders"])
        self.assertEqual(before["user"], conn.snapshot()["user"])

    # ---------- SQL 卫生：单库逻辑表、无清库删除/覆盖 ----------

    def test_sql_only_targets_schema_logical_tables_and_never_clears_or_upserts(self) -> None:
        _, conn = self._run_seed()
        schema_tables = set(_SCHEMA)
        forbidden_patterns = {
            r"\bDELETE\b": "DELETE",
            r"\bTRUNCATE\b": "TRUNCATE",
            r"\bDROP\b": "DROP",
            r"\bALTER\b": "ALTER",
            r"\bCREATE\b": "CREATE",
            r"\bREPLACE\s+INTO\b": "REPLACE INTO",
            r"\bINSERT\s+IGNORE\b": "INSERT IGNORE",
            r"\bON\s+DUPLICATE\s+KEY\b": "ON DUPLICATE KEY UPDATE",
            r"\bUSE\s+\w+": "USE database",
        }
        table_ref_patterns = (
            r"\bINSERT\s+(?:IGNORE\s+)?INTO\s+`?(\w+)`?",
            r"\bREPLACE\s+INTO\s+`?(\w+)`?",
            r"\bUPDATE\s+`?(\w+)`?",
            r"\bDELETE\s+FROM\s+`?(\w+)`?",
            r"\bTRUNCATE(?:\s+TABLE)?\s+`?(\w+)`?",
        )
        inserted_tables: set[str] = set()
        for sql, _params in conn.executed:
            upper = sql.upper()
            for pattern, label in forbidden_patterns.items():
                self.assertIsNone(
                    re.search(pattern, sql, re.IGNORECASE),
                    f"fixture SQL must not use {label}: {sql}",
                )
            self.assertNotRegex(
                upper,
                r"\bORDERS_\d+\b",
                f"fixture must use single-DB logical orders table, not shards: {sql}",
            )
            for pattern in table_ref_patterns:
                for table in re.findall(pattern, sql, re.IGNORECASE):
                    self.assertIn(
                        table,
                        schema_tables,
                        f"table {table!r} is not a schema.sql logical table: {sql}",
                    )
                    if pattern.startswith(r"\bINSERT") or pattern.startswith(r"\bREPLACE"):
                        inserted_tables.add(table)
        self.assertTrue(
            REQUIRED_TABLES <= inserted_tables,
            f"fixture must populate related tables; missing {sorted(REQUIRED_TABLES - inserted_tables)}",
        )

    # ---------- 核心数据与 Java 常量 ----------

    def test_two_users_merchant_product_and_usable_coupon(self) -> None:
        result, conn = self._run_seed()
        users = self._rows(conn, "user")
        self.assertEqual(2, len(users), "fixture must create exactly two users")
        by_id = {row["id"]: row for row in users}
        self.assertEqual({result["userId"], result["otherUserId"]}, set(by_id))
        self.assertEqual(2, len({row["phone"] for row in users}))
        for row in users:
            self.assertEqual(0, row.get("status", 0))
            self.assertEqual(0, row.get("is_admin", 0))
            self.assertTrue(row.get("phone"))
            self.assertTrue(row.get("password_hash"))

        merchants = self._rows(conn, "merchant")
        self.assertEqual(1, len(merchants))
        merchant = merchants[0]
        merchant_id = merchant["id"]
        self.assertEqual(1, merchant.get("status", 1))
        self.assertEqual(1, merchant.get("open_status", 1))
        self.assertEqual(
            _java_int_constants(MERCHANT_JAVA)["AUDIT_APPROVED"],
            merchant.get("audit_status"),
        )

        products = self._rows(conn, "product")
        self.assertEqual(1, len(products))
        product = products[0]
        self.assertEqual(merchant_id, product["merchant_id"])
        self.assertEqual(1, product.get("status", 1))
        self.assertGreater(product.get("stock", 0), 0)
        self.assertGreater(_decimal(product["sale_price"]), 0)
        self.assertGreaterEqual(
            _decimal(product["original_price"]), _decimal(product["sale_price"])
        )
        self.assertTrue(product.get("title"))

        templates = self._rows(conn, "coupon_template")
        self.assertEqual(1, len(templates))
        template = templates[0]
        self.assertEqual(1, template.get("status", 1))
        self.assertEqual(1, template.get("sale_mode", 1))
        self.assertIn(template.get("merchant_id"), (None, merchant_id))
        self.assertGreater(_decimal(template["discount_amount"]), 0)
        self.assertGreaterEqual(_decimal(template["threshold_amount"]), 0)
        self.assertGreater(template.get("total_count", 0), 0)
        self.assertGreater(template.get("valid_days", 0), 0)

        user_coupons = self._rows(conn, "user_coupon")
        self.assertEqual(1, len(user_coupons))
        coupon = user_coupons[0]
        self.assertEqual(result["userId"], coupon["user_id"])
        self.assertEqual(template["id"], coupon["template_id"])
        self.assertEqual(template.get("merchant_id"), coupon.get("merchant_id"))
        self.assertEqual(
            _java_int_constants(USER_COUPON_JAVA)["UNUSED"],
            coupon.get("status"),
        )
        self.assertIsNone(coupon.get("order_no"))
        self.assertEqual(
            _decimal(template["threshold_amount"]),
            _decimal(coupon["threshold_amount"]),
        )
        self.assertEqual(
            _decimal(template["discount_amount"]),
            _decimal(coupon["discount_amount"]),
        )
        expire_at = _as_datetime(coupon.get("expire_at"))
        self.assertIsNotNone(expire_at, "usable coupon must have expire_at")
        self.assertGreater(expire_at, datetime.now(), "usable coupon must not be expired")

    def test_yesterday_orders_and_statuses_match_java_constants(self) -> None:
        result, conn = self._run_seed()
        order_consts = _java_int_constants(ORDER_STATUSES_JAVA)
        for name in ("PAID", "VERIFIED", "REFUNDING", "REFUNDED"):
            self.assertIn(name, order_consts)

        orders = self._rows(conn, "orders")
        self.assertEqual(5, len(orders), "fixture must create exactly five orders")
        by_key = self._order_rows_by_key(result, conn)
        expected_status = {
            "paid_unused_order": order_consts["PAID"],
            "verified_order": order_consts["VERIFIED"],
            "refunding_order": order_consts["REFUNDING"],
            "refunded_order": order_consts["REFUNDED"],
            "foreign_order": order_consts["PAID"],
        }
        yesterday = date.today() - timedelta(days=1)
        product = self._rows(conn, "product")[0]
        merchant = self._rows(conn, "merchant")[0]
        user_ids = {row["id"] for row in self._rows(conn, "user")}

        seen_statuses = set()
        for key, order in by_key.items():
            self.assertEqual(expected_status[key], order.get("status"), key)
            self.assertIn(order.get("status"), set(order_consts.values()))
            seen_statuses.add(order["status"])
            expected_user = (
                result["otherUserId"] if key == "foreign_order" else result["userId"]
            )
            self.assertEqual(expected_user, order.get("user_id"), key)
            self.assertIn(order.get("user_id"), user_ids)
            self.assertEqual(merchant["id"], order.get("merchant_id"), key)
            self.assertEqual(product["id"], order.get("product_id"), key)
            self.assertEqual(product["title"], order.get("product_title"), key)
            self.assertGreaterEqual(order.get("quantity", 0), 1)
            self.assertGreater(_decimal(order["pay_amount"]), 0)
            self.assertGreaterEqual(
                _decimal(order["original_amount"]), _decimal(order["pay_amount"])
            )
            self.assertGreaterEqual(
                _decimal(order["discount_amount"]), Decimal("0")
            )
            self.assertEqual(
                _decimal(order["original_amount"]) - _decimal(order["discount_amount"]),
                _decimal(order["pay_amount"]),
                f"{key} amount relation must hold",
            )
            created_at = _as_datetime(order.get("created_at"))
            paid_at = _as_datetime(order.get("paid_at"))
            self.assertIsNotNone(created_at, f"{key} created_at required")
            self.assertIsNotNone(paid_at, f"{key} paid_at required")
            self.assertLessEqual(created_at, paid_at, f"{key} created_at <= paid_at")
            self.assertEqual(yesterday, paid_at.date(), f"{key} must be paid yesterday")
            self.assertIsNotNone(order.get("pay_deadline"), f"{key} pay_deadline required")

            verified_at = _as_datetime(order.get("verified_at"))
            if key == "verified_order":
                self.assertIsNotNone(verified_at, "verified order needs verified_at")
                self.assertGreaterEqual(verified_at, paid_at)
            else:
                self.assertIsNone(verified_at, f"{key} must not have verified_at")

            voucher = order.get("voucher_code")
            if key in ("paid_unused_order", "verified_order"):
                self.assertRegex(str(voucher), r"^\d{8}$")
            elif voucher is not None:
                self.assertRegex(str(voucher), r"^\d{8}$")
            if voucher is None:
                self.assertNotEqual(key, "paid_unused_order")
                self.assertNotEqual(key, "verified_order")

        self.assertEqual(
            {
                order_consts["PAID"],
                order_consts["VERIFIED"],
                order_consts["REFUNDING"],
                order_consts["REFUNDED"],
            },
            seen_statuses,
        )

    def test_real_payment_records_and_refunds_link_to_orders(self) -> None:
        result, conn = self._run_seed()
        by_key = self._order_rows_by_key(result, conn)
        order_to_key = {result["orders"][key]: key for key in ORDER_KEYS}

        payment_record_consts = _java_int_constants(PAYMENT_RECORD_JAVA)
        refund_consts = _java_int_constants(PAYMENT_REFUND_JAVA)
        refund_strings = _java_string_constants(PAYMENT_REFUND_JAVA)
        for name in ("STATUS_OK",):
            self.assertIn(name, payment_record_consts)
        for name in ("PROCESSING", "DONE"):
            self.assertIn(name, refund_consts)
        self.assertIn("REASON_USER_CANCEL", refund_strings)

        payments = self._rows(conn, "payment_record")
        self.assertEqual(5, len(payments), "each paid order needs a real payment record")
        payment_by_order: dict[str, dict[str, Any]] = {}
        for payment in payments:
            order_no = payment.get("order_no")
            self.assertIn(order_no, order_to_key)
            self.assertNotIn(order_no, payment_by_order, "one successful payment per order")
            payment_by_order[order_no] = payment
            self.assertEqual(payment_record_consts["STATUS_OK"], payment.get("status"))
            self.assertTrue(payment.get("channel"))
            self.assertTrue(payment.get("channel_trade_no"))
            self.assertEqual(
                _decimal(by_key[order_to_key[order_no]]["pay_amount"]),
                _decimal(payment["amount"]),
            )
            created = _as_datetime(payment.get("created_at"))
            if created is not None:
                self.assertLessEqual(created.date(), date.today())

        self.assertEqual(
            set(result["orders"].values()),
            set(payment_by_order),
            "all five orders must link to a payment_record",
        )
        channel_trades = [
            (row.get("channel"), row.get("channel_trade_no"))
            for row in payments
        ]
        self.assertEqual(len(channel_trades), len(set(channel_trades)))

        refunds = self._rows(conn, "payment_refund")
        self.assertEqual(2, len(refunds), "only refunding/refunded orders need refund rows")
        refund_by_order = {row["order_no"]: row for row in refunds}
        self.assertEqual(
            {
                result["orders"]["refunding_order"],
                result["orders"]["refunded_order"],
            },
            set(refund_by_order),
        )
        for key, expected_status in (
            ("refunding_order", refund_consts["PROCESSING"]),
            ("refunded_order", refund_consts["DONE"]),
        ):
            order_no = result["orders"][key]
            order = by_key[key]
            payment = payment_by_order[order_no]
            refund = refund_by_order[order_no]
            self.assertEqual(expected_status, refund.get("status"), key)
            self.assertEqual(
                refund_strings["REASON_USER_CANCEL"], refund.get("reason"), key
            )
            self.assertEqual(payment["id"], refund.get("payment_id"), key)
            self.assertEqual(payment.get("channel"), refund.get("channel"), key)
            self.assertEqual(_decimal(payment["amount"]), _decimal(refund["amount"]), key)
            self.assertEqual(_decimal(order["pay_amount"]), _decimal(refund["amount"]), key)
            refunded_at = _as_datetime(refund.get("refunded_at"))
            created_at = _as_datetime(refund.get("created_at"))
            if key == "refunding_order":
                self.assertIsNone(refunded_at)
            else:
                self.assertIsNotNone(refunded_at)
                if created_at is not None:
                    self.assertGreaterEqual(refunded_at, created_at)
            if created_at is not None:
                self.assertGreaterEqual(
                    created_at.date(),
                    _as_datetime(order.get("paid_at")).date(),
                )
                self.assertLessEqual(created_at.date(), date.today())

    def test_after_sale_voucher_routes_and_verification_links(self) -> None:
        result, conn = self._run_seed()
        by_key = self._order_rows_by_key(result, conn)
        reason_codes = _java_reason_codes()
        self.assertTrue(reason_codes, "RefundReasons.CODES must not be empty")

        refunds = {
            row["order_no"]: row
            for row in self._rows(conn, "payment_refund")
        }
        after_sales = self._rows(conn, "order_after_sale")
        self.assertEqual(2, len(after_sales))
        after_sale_by_order = {row["order_no"]: row for row in after_sales}
        self.assertEqual(
            {
                result["orders"]["refunding_order"],
                result["orders"]["refunded_order"],
            },
            set(after_sale_by_order),
        )
        for key in ("refunding_order", "refunded_order"):
            order_no = result["orders"][key]
            order = by_key[key]
            after_sale = after_sale_by_order[order_no]
            self.assertEqual(order.get("user_id"), after_sale.get("user_id"), key)
            self.assertEqual(order.get("merchant_id"), after_sale.get("merchant_id"), key)
            self.assertEqual(refunds[order_no]["id"], after_sale.get("refund_id"), key)
            self.assertIn(after_sale.get("reason_code"), reason_codes, key)
            self.assertNotEqual("", str(after_sale.get("reason_code") or ""), key)

        routes = self._rows(conn, "order_voucher_route")
        route_by_code = {row["voucher_code"]: row for row in routes}
        for key in ("paid_unused_order", "verified_order"):
            order_no = result["orders"][key]
            order = by_key[key]
            code = order.get("voucher_code")
            self.assertIn(code, route_by_code, f"{key} needs order_voucher_route")
            route = route_by_code[code]
            self.assertEqual(order_no, route.get("order_no"), key)
            self.assertEqual(order.get("user_id"), route.get("user_id"), key)
        for order in by_key.values():
            code = order.get("voucher_code")
            if code is not None:
                route = route_by_code.get(code)
                self.assertIsNotNone(route, f"order {order['order_no']} voucher needs route")
                self.assertEqual(order["order_no"], route.get("order_no"))
                self.assertEqual(order.get("user_id"), route.get("user_id"))

        verifications = self._rows(conn, "order_verification")
        verified_order_no = result["orders"]["verified_order"]
        matched = [
            row for row in verifications if row.get("order_no") == verified_order_no
        ]
        self.assertEqual(
            1,
            len(matched),
            "exactly the verified order needs one order_verification row",
        )
        self.assertEqual(1, len(verifications), "only verified order has a verification record")
        record = matched[0]
        order = by_key["verified_order"]
        self.assertIsNotNone(record.get("staff_id"))
        self.assertGreater(int(record["staff_id"]), 0)
        self.assertEqual(order.get("merchant_id"), record.get("merchant_id"))
        self.assertEqual(order.get("voucher_code"), record.get("voucher_code"))
        self.assertEqual(order.get("product_title"), record.get("product_title"))
        self.assertEqual(order.get("quantity"), record.get("quantity"))
        self.assertEqual(
            _decimal(order["pay_amount"]), _decimal(record["pay_amount"])
        )
        self.assertEqual(
            _as_datetime(order.get("paid_at")), _as_datetime(record.get("paid_at"))
        )
        self.assertEqual(
            _as_datetime(order.get("verified_at")),
            _as_datetime(record.get("verified_at")),
        )

    def test_order_and_verification_read_models_match_orders_and_refunds(self) -> None:
        result, conn = self._run_seed()
        by_key = self._order_rows_by_key(result, conn)
        order_by_no = {row["order_no"]: row for row in by_key.values()}
        refunds = {
            row["order_no"]: row
            for row in self._rows(conn, "payment_refund")
        }
        for table in ("merchant_order", "admin_order_index"):
            rows = self._rows(conn, table)
            self.assertEqual(5, len(rows), f"{table} must contain all five fixture orders")
            self.assertEqual(
                set(order_by_no),
                {row["order_no"] for row in rows},
                f"{table} must cover all five fixture orders",
            )
            for row in rows:
                order = order_by_no[row["order_no"]]
                self.assertEqual(order.get("user_id"), row.get("user_id"))
                self.assertEqual(order.get("merchant_id"), row.get("merchant_id"))
                self.assertEqual(order.get("status"), row.get("order_status"))
                self.assertEqual(
                    _decimal(order["pay_amount"]), _decimal(row["pay_amount"])
                )
                refund = refunds.get(row["order_no"])
                if refund is not None:
                    self.assertEqual(refund.get("status"), row.get("refund_status"))
                    self.assertEqual(refund.get("reason"), row.get("refund_reason"))
                    self.assertEqual(
                        _as_datetime(refund.get("refunded_at")),
                        _as_datetime(row.get("refunded_at")),
                    )
                else:
                    self.assertIsNone(row.get("refund_status"))

        verification_rows = self._rows(conn, "merchant_verification")
        self.assertEqual(1, len(verification_rows))
        verified_no = result["orders"]["verified_order"]
        matched = [
            row for row in verification_rows if row.get("order_no") == verified_no
        ]
        self.assertEqual(1, len(matched))
        verified_order = by_key["verified_order"]
        self.assertEqual(
            verified_order.get("voucher_code"), matched[0].get("voucher_code")
        )
        self.assertEqual(
            _as_datetime(verified_order.get("verified_at")),
            _as_datetime(matched[0].get("verified_at")),
        )
        self.assertEqual(
            _decimal(verified_order["pay_amount"]),
            _decimal(matched[0]["pay_amount"]),
        )

    def test_catalog_fixture_adds_two_merchants_and_products(self) -> None:
        conn = _FakeConnection()
        self.seed(conn)
        result = fixtures_module.seed_catalog(conn)

        merchants = conn.table("merchant")
        products = conn.table("product")
        self.assertEqual(3, len(merchants))
        self.assertEqual(3, len(products))
        self.assertEqual({1, 2, 3}, {row["id"] for row in merchants})
        self.assertEqual({1, 2, 3}, {row["id"] for row in products})
        self.assertEqual(
            {2, 3}, {row["merchant_id"] for row in products if row["id"] != 1}
        )
        self.assertEqual(
            {"bbq": 2, "japanese": 3}, result["productIds"]
        )
        self.assertTrue(
            all(row["stock"] > 0 for row in products),
            "新增套餐必须有库存",
        )
        cheaper = min(
            (
                _decimal(row["sale_price"])
                for row in products
                if row["id"] != 1
            )
        )
        self.assertEqual(Decimal("68.00"), cheaper)


if __name__ == "__main__":
    unittest.main()
