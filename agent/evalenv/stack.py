from __future__ import annotations

import os
import secrets
import subprocess
import uuid
from pathlib import Path

_COMPOSE_FILE = Path(__file__).resolve().with_name("compose.yaml")
_MYSQL_USER = "eval"
_MYSQL_DATABASE = "locallife"
_MYSQL_CONTAINER_PORT = "3306"
_REDIS_CONTAINER_PORT = "6379"


def _new_password() -> str:
    return secrets.token_urlsafe(24)


class EvalStack:
    """Isolated docker compose stack for one evaluation instance."""

    def __init__(self) -> None:
        self._project = f"ll-eval-{uuid.uuid4()}"
        self._mysql_root_password = _new_password()
        self._mysql_password = _new_password()
        self._mysql_port: int | None = None
        self._redis_port: int | None = None
        self.redis_url = ""

    @property
    def project(self) -> str:
        return self._project

    @property
    def mysql_host(self) -> str:
        return "127.0.0.1"

    @property
    def mysql_port(self) -> int | None:
        return self._mysql_port

    @property
    def mysql_user(self) -> str:
        return _MYSQL_USER

    @property
    def mysql_password(self) -> str:
        return self._mysql_password

    @property
    def mysql_database(self) -> str:
        return _MYSQL_DATABASE

    @property
    def redis_port(self) -> int | None:
        return self._redis_port

    def _env(self) -> dict[str, str]:
        env = os.environ.copy()
        env.pop("COMPOSE_ENV_FILES", None)
        env["COMPOSE_DISABLE_ENV_FILE"] = "1"
        env["LL_EVAL_MYSQL_ROOT_PASSWORD"] = self._mysql_root_password
        env["LL_EVAL_MYSQL_PASSWORD"] = self._mysql_password
        return env

    def _compose(
        self,
        *args: str,
        check: bool = True,
        env: dict[str, str] | None = None,
    ) -> subprocess.CompletedProcess[str]:
        return subprocess.run(
            [
                "docker",
                "compose",
                "-f",
                str(_COMPOSE_FILE),
                "-p",
                self._project,
                *args,
            ],
            check=check,
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
            env=env if env is not None else self._env(),
        )

    def _up(self) -> None:
        self._compose("up", "-d", "--wait", env=self._env())

    def _port(self, service: str, container_port: str) -> int:
        result = self._compose("port", service, container_port)
        address = (result.stdout or "").strip().splitlines()[-1]
        return int(address.rsplit(":", 1)[1])

    def _down(self) -> None:
        self._compose("down", "-v")

    def _clear_runtime_state(self) -> None:
        self._mysql_port = None
        self._redis_port = None
        self.redis_url = ""

    def __enter__(self) -> EvalStack:
        try:
            self._up()
            self._mysql_port = self._port("mysql", _MYSQL_CONTAINER_PORT)
            self._redis_port = self._port("redis", _REDIS_CONTAINER_PORT)
            self.redis_url = f"redis://127.0.0.1:{self._redis_port}/0"
        except BaseException:
            try:
                self._down()
            finally:
                self._clear_runtime_state()
            raise
        return self

    def __exit__(self, exc_type, exc, tb) -> bool:
        try:
            self._down()
        finally:
            self._clear_runtime_state()
        return False

    def connect(self):
        import pymysql

        if self._mysql_port is None:
            raise RuntimeError("EvalStack is not running")
        return pymysql.connect(
            host="127.0.0.1",
            port=self._mysql_port,
            user=_MYSQL_USER,
            password=self._mysql_password,
            database=_MYSQL_DATABASE,
            charset="utf8mb4",
            cursorclass=pymysql.cursors.DictCursor,
            autocommit=False,
        )
