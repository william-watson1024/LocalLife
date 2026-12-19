from __future__ import annotations

import os
from dataclasses import dataclass, field
from pathlib import Path


def _load_env_file(path: Path) -> None:
    """Load agent/.env without overriding variables already set by the shell."""
    if not path.is_file():
        return
    for raw in path.read_text(encoding="utf-8").splitlines():
        line = raw.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        key, value = line.split("=", 1)
        key = key.strip()
        value = value.strip()
        if len(value) >= 2 and value[0] == value[-1] and value[0] in {"'", '"'}:
            value = value[1:-1]
        os.environ.setdefault(key, value)


_AGENT_DIR = Path(__file__).resolve().parents[1]
_load_env_file(_AGENT_DIR / ".env")


def _env_bool(name: str, default: bool) -> bool:
    value = os.getenv(name)
    if value is None or value == "":
        return default
    return value.strip().lower() in {"1", "true", "yes", "on"}


def _env_int(name: str, default: int) -> int:
    try:
        return int(os.getenv(name, str(default)))
    except ValueError:
        return default


def _env_float(name: str, default: float) -> float:
    try:
        return float(os.getenv(name, str(default)))
    except ValueError:
        return default


@dataclass(frozen=True)
class Settings:
    enabled: bool
    llm_base_url: str
    llm_api_key: str = field(repr=False)
    llm_model: str
    llm_timeout_seconds: float
    llm_max_tokens: int
    turn_timeout_seconds: float
    tool_timeout_seconds: float
    tool_max_steps: int
    tool_max_calls: int
    backend_base_url: str
    backend_timeout_seconds: float
    jwt_secret: str = field(repr=False)
    # Java picks HS256/HS384/HS512 from key length; accept all HMAC variants.
    jwt_algorithms: tuple[str, ...]
    mysql_host: str
    mysql_port: int
    mysql_database: str
    mysql_user: str
    mysql_password: str = field(repr=False)
    redis_url: str
    rate_limit_per_hour: int
    max_input_chars: int
    # 0 = 不限制；只存 Redis，不落库
    daily_token_budget: int
    history_max_chars: int
    reference_ttl_seconds: int
    reference_max: int
    # 待确认动作：过期时间与确认接口的每分钟次数上限
    action_ttl_seconds: int
    action_confirm_per_minute: int
    prompt_version: str
    city: str
    cors_origins: tuple[str, ...]
    log_level: str
    # 仅评测启用：额外输出 trace SSE，供执行轨迹与成本统计使用
    eval_trace_enabled: bool = False

    @classmethod
    def load(cls) -> "Settings":
        origins = tuple(
            item.strip()
            for item in os.getenv(
                "CORS_ORIGINS", "http://127.0.0.1:5173,http://localhost:5173"
            ).split(",")
            if item.strip()
        )
        allowed_algorithms = {"HS256", "HS384", "HS512"}
        algorithms = tuple(
            item.strip().upper()
            for item in os.getenv("JWT_ALGORITHMS", "HS256,HS384,HS512").split(",")
            if item.strip().upper() in allowed_algorithms
        ) or ("HS256", "HS384", "HS512")
        return cls(
            enabled=_env_bool("AGENT_ENABLED", True),
            llm_base_url=os.getenv("AGENT_LLM_BASE_URL", "https://api.deepseek.com").rstrip("/"),
            llm_api_key=(os.getenv("DS_API_KEY") or os.getenv("AGENT_LLM_API_KEY") or "").strip(),
            llm_model=os.getenv("AGENT_LLM_MODEL", "deepseek-flash"),
            llm_timeout_seconds=max(1.0, _env_float("AGENT_LLM_TIMEOUT_SECONDS", 25.0)),
            llm_max_tokens=max(1, _env_int("AGENT_LLM_MAX_TOKENS", 800)),
            turn_timeout_seconds=max(1.0, _env_float("AGENT_TURN_TIMEOUT_SECONDS", 150.0)),
            tool_timeout_seconds=max(0.5, _env_float("AGENT_TOOL_TIMEOUT_SECONDS", 3.0)),
            tool_max_steps=max(1, _env_int("AGENT_TOOL_MAX_STEPS", 4)),
            tool_max_calls=max(0, _env_int("AGENT_TOOL_MAX_CALLS", 8)),
            backend_base_url=os.getenv(
                "AGENT_BACKEND_BASE_URL", "http://127.0.0.1:8080"
            ).rstrip("/"),
            backend_timeout_seconds=max(
                0.5, _env_float("AGENT_BACKEND_TIMEOUT_SECONDS", 3.0)
            ),
            jwt_secret=os.getenv(
                "JWT_SECRET", "locallife-dev-secret-key-change-in-production-2026"
            ),
            jwt_algorithms=algorithms,
            mysql_host=os.getenv("MYSQL_HOST", "127.0.0.1"),
            mysql_port=_env_int("MYSQL_PORT", 3306),
            mysql_database=os.getenv("MYSQL_DATABASE", "locallife"),
            mysql_user=os.getenv("MYSQL_USER", "ll"),
            mysql_password=os.getenv("MYSQL_PASSWORD", "ll123456"),
            redis_url=os.getenv("REDIS_URL", "redis://127.0.0.1:6379/0"),
            rate_limit_per_hour=max(0, _env_int("AGENT_RATE_LIMIT_PER_HOUR", 20)),
            max_input_chars=max(1, _env_int("AGENT_MAX_INPUT_CHARS", 500)),
            daily_token_budget=max(0, _env_int("AGENT_DAILY_TOKEN_BUDGET", 100000)),
            history_max_chars=max(200, _env_int("AGENT_HISTORY_MAX_CHARS", 6000)),
            reference_ttl_seconds=max(
                1, _env_int("AGENT_REFERENCE_TTL_SECONDS", 7200)
            ),
            reference_max=max(1, _env_int("AGENT_REFERENCE_MAX", 5)),
            action_ttl_seconds=max(1, _env_int("AGENT_ACTION_TTL_SECONDS", 900)),
            action_confirm_per_minute=max(
                0, _env_int("AGENT_ACTION_CONFIRM_PER_MINUTE", 10)
            ),
            prompt_version=os.getenv("AGENT_PROMPT_VERSION", "2026-11-21-voucher").strip()
            or "2026-11-21-voucher",
            city=os.getenv("AGENT_CITY", "北京").strip() or "北京",
            cors_origins=origins,
            log_level=os.getenv("AGENT_LOG_LEVEL", "INFO"),
            eval_trace_enabled=_env_bool("AGENT_EVAL_TRACE_ENABLED", False),
        )

    @property
    def has_api_key(self) -> bool:
        return bool(self.llm_api_key)
