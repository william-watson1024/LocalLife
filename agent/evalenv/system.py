"""评测运行时：独立 MySQL/Redis + 故障代理 + Java 后端 + Python Agent。"""

from __future__ import annotations

import os
import secrets
import shutil
import socket
import subprocess
import sys
import tempfile
import time
from pathlib import Path
from typing import Any

import httpx

from .fixtures import (
    DEFAULT_ORDER_NUMBERS,
    OTHER_USER_ID,
    USER_ID,
    seed,
    seed_catalog,
    seed_distinct_orders,
)
from .models import EvalCase
from .proxy import FaultProxy, ProxyCall
from .stack import EvalStack

DEFAULT_JWT_SECRET = "locallife-dev-secret-key-change-in-production-2026"
EVAL_FIXTURES = {
    "base": seed,
    "catalog": seed_catalog,
    "distinct_orders": seed_distinct_orders,
}


def resolve_java(java_bin: str | None = None) -> str:
    if java_bin:
        return java_bin
    java_home = os.getenv("JAVA_HOME")
    if java_home:
        candidate = Path(java_home) / "bin" / ("java.exe" if os.name == "nt" else "java")
        if candidate.is_file() and _is_jdk21(Path(java_home)):
            return str(candidate)
    jdks = Path.home() / ".jdks"
    if jdks.is_dir():
        for candidate in sorted(jdks.iterdir(), reverse=True):
            if _is_jdk21(candidate):
                binary = candidate / "bin" / ("java.exe" if os.name == "nt" else "java")
                if binary.is_file():
                    return str(binary)
    return shutil.which("java") or "java"


def _is_jdk21(path: Path) -> bool:
    release = path / "release"
    if not release.is_file():
        return False
    try:
        for line in release.read_text(encoding="utf-8", errors="replace").splitlines():
            if line.startswith("JAVA_VERSION="):
                return line.split("=", 1)[1].strip('"').startswith("21.")
    except OSError:
        return False
    return False


def resolve_agent_python(repo_root: Path, explicit: str | None = None) -> str:
    if explicit:
        return explicit
    venv = repo_root / "agent" / ".venv" / ("Scripts/python.exe" if os.name == "nt" else "bin/python")
    if venv.is_file():
        return str(venv)
    return sys.executable


def free_port() -> int:
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as sock:
        sock.bind(("127.0.0.1", 0))
        return int(sock.getsockname()[1])


def _terminate(process: subprocess.Popen[str] | None) -> None:
    if process is None:
        return
    if process.poll() is None:
        process.terminate()
        try:
            process.wait(timeout=15)
        except subprocess.TimeoutExpired:
            process.kill()
            process.wait(timeout=10)


def _tail(path: Path, limit: int = 4000) -> str:
    try:
        text = path.read_text(encoding="utf-8", errors="replace")
    except OSError:
        return ""
    return text[-limit:]


class ManagedSystem:
    """每轮评测使用全新的数据集、容器和被测服务。"""

    def __init__(
        self,
        case: EvalCase,
        *,
        repo_root: Path,
        agent_python: str | None = None,
        java_bin: str | None = None,
        java_jar: Path | None = None,
        log_dir: Path | None = None,
        java_start_timeout: float = 120.0,
        agent_start_timeout: float = 60.0,
        jwt_secret: str = DEFAULT_JWT_SECRET,
    ) -> None:
        self.case = case
        self.repo_root = repo_root
        self.agent_python = resolve_agent_python(repo_root, agent_python)
        self.java_bin = resolve_java(java_bin)
        self.java_jar = java_jar or repo_root / "target" / "locallife-server-0.1.0.jar"
        self._temp_log_dir = log_dir is None
        self.log_dir = log_dir or Path(tempfile.mkdtemp(prefix="eval-run-"))
        self.log_dir.mkdir(parents=True, exist_ok=True)
        self.java_start_timeout = java_start_timeout
        self.agent_start_timeout = agent_start_timeout
        self.jwt_secret = jwt_secret
        self.stack: EvalStack | None = None
        self._proxy: FaultProxy | None = None
        self.java_process: subprocess.Popen[str] | None = None
        self.agent_process: subprocess.Popen[str] | None = None
        self._java_log: Any = None
        self._agent_log: Any = None
        self._backend_url: str | None = None
        self._agent_url: str | None = None
        self.handles: dict[str, Any] = {}
        self.log_paths: dict[str, Path] = {}

    @property
    def agent_url(self) -> str:
        if not self._agent_url:
            raise RuntimeError("Agent is not running")
        return self._agent_url

    @property
    def backend_url(self) -> str:
        if not self._backend_url:
            raise RuntimeError("Java backend is not running")
        return self._backend_url

    @property
    def proxy(self) -> FaultProxy:
        if self._proxy is None:
            raise RuntimeError("fault proxy is not running")
        return self._proxy

    @property
    def proxy_calls(self) -> list[ProxyCall]:
        return self.proxy.calls

    @property
    def proxy_available(self) -> bool:
        return True

    @property
    def project(self) -> str | None:
        return self.stack.project if self.stack else None

    def connect(self):
        if self.stack is None:
            raise RuntimeError("eval stack is not running")
        return self.stack.connect()

    def start(self) -> "ManagedSystem":
        try:
            self.stack = EvalStack().__enter__()
            self._seed()
            backend_port = free_port()
            backend_url = f"http://127.0.0.1:{backend_port}"
            self._proxy = FaultProxy(backend_url, self.case.setup.faults).start()
            self._start_java(backend_port)
            self._start_agent()
            self._backend_url = backend_url
            return self
        except BaseException:
            self.stop()
            raise

    def stop(self) -> None:
        _terminate(self.agent_process)
        self.agent_process = None
        _terminate(self.java_process)
        self.java_process = None
        if self._agent_log is not None:
            self._agent_log.close()
            self._agent_log = None
        if self._java_log is not None:
            self._java_log.close()
            self._java_log = None
        if self._proxy is not None:
            self.proxy.stop()
            self._proxy = None
        if self.stack is not None:
            try:
                self.stack.__exit__(None, None, None)
            finally:
                self.stack = None
        if self._temp_log_dir:
            shutil.rmtree(self.log_dir, ignore_errors=True)

    def __enter__(self) -> "ManagedSystem":
        return self.start()

    def __exit__(self, exc_type, exc, tb) -> bool:
        self.stop()
        return False

    def _seed(self) -> None:
        if self.stack is None:
            raise RuntimeError("eval stack is not running")
        conn = self.stack.connect()
        try:
            for name in self.case.setup.fixtures:
                fixture = EVAL_FIXTURES.get(name)
                if fixture is None:
                    raise ValueError(f"unknown fixture: {name}")
                result = fixture(conn)
                if isinstance(result, dict):
                    _merge_handles(self.handles, result)
        finally:
            conn.close()
        if "userId" not in self.handles:
            raise RuntimeError("base fixture was not seeded")
        if self.case.setup.order_ref is not None:
            self.handles["targetOrderNo"] = self.handles["orders"][
                self.case.setup.order_ref
            ]

    def _start_java(self, port: int) -> None:
        if self.stack is None or self.proxy is None:
            raise RuntimeError("eval stack is not ready")
        jar = self.java_jar
        if not jar.is_file():
            raise RuntimeError(f"Java jar not found: {jar}; build it first")
        assert self.stack.mysql_port is not None and self.stack.redis_port is not None
        args = [
            self.java_bin,
            "-Dstdout.encoding=UTF-8",
            "-Dstderr.encoding=UTF-8",
            "-jar",
            str(jar),
            f"--server.port={port}",
            "--spring.profiles.active=eval",
            "--spring.autoconfigure.exclude=org.apache.rocketmq.spring.autoconfigure.RocketMQAutoConfiguration",
            "--spring.datasource.driver-class-name=com.mysql.cj.jdbc.Driver",
            (
                f"--spring.datasource.url=jdbc:mysql://{self.stack.mysql_host}:"
                f"{self.stack.mysql_port}/{self.stack.mysql_database}"
                "?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai"
                "&useSSL=false&allowPublicKeyRetrieval=true"
            ),
            f"--spring.datasource.username={self.stack.mysql_user}",
            f"--spring.datasource.password={self.stack.mysql_password}",
            "--spring.data.redis.host=127.0.0.1",
            f"--spring.data.redis.port={self.stack.redis_port}",
            f"--jwt.secret={self.jwt_secret}",
            "--rocketmq.publish-enabled=false",
            "--payment.refund.enabled=false",
            "--payment.recon.enabled=false",
            "--coupon.expire.enabled=false",
            "--coupon.task.enabled=false",
            "--coupon.seckill.enabled=false",
            "--order.close-scan.enabled=false",
            "--settlement.export-task.enabled=false",
            "--settlement.job.enabled=false",
            "--merchant.verify.sync.enabled=false",
            "--merchant.order.sync.enabled=false",
            "--spring.datasource.hikari.maximum-pool-size=4",
            "--spring.datasource.hikari.minimum-idle=1",
        ]
        log_path = self.log_dir / "java.log"
        self.log_paths["java"] = log_path
        self._java_log = log_path.open("w", encoding="utf-8")
        self.java_process = subprocess.Popen(
            args,
            cwd=str(self.repo_root),
            env=os.environ.copy(),
            stdout=self._java_log,
            stderr=subprocess.STDOUT,
            text=True,
            encoding="utf-8",
            errors="replace",
        )
        self._wait_http(
            f"http://127.0.0.1:{port}/api/health",
            self.java_process,
            log_path,
            self.java_start_timeout,
            "Java backend",
        )

    def _start_agent(self) -> None:
        if self.stack is None or self.proxy is None or self.proxy.base_url is None:
            raise RuntimeError("eval stack is not ready")
        assert self.stack.mysql_port is not None and self.stack.redis_port is not None
        port = free_port()
        env = os.environ.copy()
        env.update(
            {
                "MYSQL_HOST": self.stack.mysql_host,
                "MYSQL_PORT": str(self.stack.mysql_port),
                "MYSQL_DATABASE": self.stack.mysql_database,
                "MYSQL_USER": self.stack.mysql_user,
                "MYSQL_PASSWORD": self.stack.mysql_password,
                "REDIS_URL": self.stack.redis_url,
                "AGENT_BACKEND_BASE_URL": self.proxy.base_url,
                "AGENT_EVAL_TRACE_ENABLED": "1",
                "AGENT_RATE_LIMIT_PER_HOUR": "0",
                "AGENT_DAILY_TOKEN_BUDGET": "0",
                "AGENT_ACTION_CONFIRM_PER_MINUTE": "0",
                "JWT_SECRET": self.jwt_secret,
                "PYTHONUNBUFFERED": "1",
            }
        )
        args = [
            self.agent_python,
            "-m",
            "uvicorn",
            "app.main:app",
            "--host",
            "127.0.0.1",
            "--port",
            str(port),
        ]
        log_path = self.log_dir / "agent.log"
        self.log_paths["agent"] = log_path
        self._agent_log = log_path.open("w", encoding="utf-8")
        self.agent_process = subprocess.Popen(
            args,
            cwd=str(self.repo_root / "agent"),
            env=env,
            stdout=self._agent_log,
            stderr=subprocess.STDOUT,
            text=True,
            encoding="utf-8",
            errors="replace",
        )
        self._agent_url = f"http://127.0.0.1:{port}"
        self._wait_http(
            f"{self._agent_url}/api/agent/health",
            self.agent_process,
            log_path,
            self.agent_start_timeout,
            "Agent",
        )

    def _wait_http(
        self,
        url: str,
        process: subprocess.Popen[str],
        log_path: Path,
        timeout: float,
        label: str,
    ) -> None:
        deadline = time.monotonic() + timeout
        with httpx.Client(timeout=2, trust_env=False) as client:
            while time.monotonic() < deadline:
                if process.poll() is not None:
                    raise RuntimeError(
                        f"{label} exited early code={process.returncode}\n{_tail(log_path)}"
                    )
                try:
                    response = client.get(url)
                    if response.status_code == 200:
                        return
                except httpx.HTTPError:
                    pass
                time.sleep(0.5)
        raise RuntimeError(f"{label} health timeout\n{_tail(log_path)}")

    def token_for(self, user_id: int | None = None) -> str:
        uid = self.handles["userId"] if user_id is None else user_id
        return _encode_user_token(self.jwt_secret, uid)


def _merge_handles(target: dict[str, Any], source: dict[str, Any]) -> None:
    for key, value in source.items():
        if isinstance(value, dict) and isinstance(target.get(key), dict):
            target[key].update(value)
        else:
            target[key] = value


def _encode_user_token(jwt_secret: str, user_id: int) -> str:
    import jwt

    algorithm = "HS384" if len(jwt_secret.encode("utf-8")) >= 48 else "HS256"
    return jwt.encode(
        {"sub": str(user_id), "phone": str(user_id), "type": "user"},
        jwt_secret,
        algorithm=algorithm,
    )


class ExternalSystem:
    """复用外部已运行的 Agent 与评测库；Runner 不启动、不清理被测服务。"""

    def __init__(
        self,
        case: EvalCase,
        *,
        agent_url: str,
        mysql_host: str,
        mysql_port: int,
        mysql_user: str,
        mysql_password: str,
        mysql_database: str,
        jwt_secret: str = DEFAULT_JWT_SECRET,
        request_timeout: float = 5.0,
    ) -> None:
        if case.setup.faults:
            raise ValueError("fault injection requires managed SUT mode")
        if not agent_url:
            raise ValueError("external agent_url is required")
        if not mysql_password:
            raise ValueError("external mysql_password is required")
        self.case = case
        self._agent_url = agent_url.rstrip("/")
        self._mysql = {
            "host": mysql_host,
            "port": int(mysql_port),
            "user": mysql_user,
            "password": mysql_password,
            "database": mysql_database,
        }
        self.jwt_secret = jwt_secret
        self.request_timeout = request_timeout
        self.handles: dict[str, Any] = {
            "userId": USER_ID,
            "otherUserId": OTHER_USER_ID,
            "orders": dict(DEFAULT_ORDER_NUMBERS),
        }
        if case.setup.order_ref is not None:
            self.handles["targetOrderNo"] = self.handles["orders"][
                case.setup.order_ref
            ]
        self.log_paths: dict[str, Path] = {}

    @property
    def agent_url(self) -> str:
        return self._agent_url

    @property
    def proxy_available(self) -> bool:
        return False

    @property
    def proxy_calls(self) -> list[ProxyCall]:
        return []

    def connect(self):
        import pymysql
        from pymysql.cursors import DictCursor

        return pymysql.connect(
            **self._mysql,
            charset="utf8mb4",
            cursorclass=DictCursor,
            autocommit=False,
            connect_timeout=3,
            read_timeout=10,
            write_timeout=10,
        )

    def start(self) -> "ExternalSystem":
        with httpx.Client(timeout=self.request_timeout, trust_env=False) as client:
            response = client.get(f"{self._agent_url}/api/agent/health")
            if response.status_code != 200:
                raise RuntimeError(f"external Agent health HTTP {response.status_code}")
        conn = self.connect()
        try:
            with conn.cursor() as cursor:
                cursor.execute("SELECT 1 AS ok")
                cursor.fetchone()
        finally:
            conn.close()
        return self

    def stop(self) -> None:
        return None

    def __enter__(self) -> "ExternalSystem":
        return self.start()

    def __exit__(self, exc_type, exc, tb) -> bool:
        self.stop()
        return False

    def token_for(self, user_id: int | None = None) -> str:
        uid = self.handles["userId"] if user_id is None else user_id
        return _encode_user_token(self.jwt_secret, uid)
