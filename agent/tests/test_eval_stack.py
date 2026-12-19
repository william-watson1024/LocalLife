from __future__ import annotations

import os
import re
import subprocess
import sys
import unittest
import urllib.parse
import uuid
from contextlib import ExitStack, contextmanager
from pathlib import Path
from unittest import mock

# 允许从仓库根目录或 agent 目录运行 unittest
_AGENT_ROOT = Path(__file__).resolve().parents[1]
if str(_AGENT_ROOT) not in sys.path:
    sys.path.insert(0, str(_AGENT_ROOT))

_REPO_ROOT = _AGENT_ROOT.parent
_COMPOSE_PATH = _AGENT_ROOT / "evalenv" / "compose.yaml"
_SCHEMA_PATH = _REPO_ROOT / "db" / "init" / "schema.sql"
_MYSQL_PORT = 49152
_REDIS_PORT = 49153
_PROJECT_RE = re.compile(
    r"^ll-eval-([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-"
    r"[0-9a-fA-F]{4}-[0-9a-fA-F]{12})$"
)
_ENV_VAR_RE = re.compile(r"\$\{([A-Za-z_][A-Za-z0-9_]*)")

_IMPORT_ERROR: ImportError | None = None
try:
    import evalenv
    from evalenv import EvalStack
    import evalenv.stack as evalenv_stack
except ImportError as exc:
    _IMPORT_ERROR = exc
    evalenv = None
    EvalStack = None
    evalenv_stack = None


class ComposeCall:
    __slots__ = ("args", "kwargs")

    def __init__(self, args: list[str], kwargs: dict) -> None:
        self.args = args
        self.kwargs = kwargs


class FakeCompose:
    """只模拟 docker compose 子进程，不启动任何真实容器。"""

    def __init__(self, fail_phase: str | None = None) -> None:
        self.fail_phase = fail_phase
        self.ports = {"mysql": str(_MYSQL_PORT), "redis": str(_REDIS_PORT)}
        self.calls: list[ComposeCall] = []

    def run(self, args, *unused, **kwargs):
        if isinstance(args, (str, bytes)):
            raise AssertionError("docker compose 必须使用参数列表，禁止 shell 字符串")
        argv = [str(arg) for arg in args]
        self.calls.append(ComposeCall(argv, kwargs))
        command = next(
            (name for name in ("up", "down", "port", "ps") if name in argv),
            "",
        )
        if command == self.fail_phase:
            if kwargs.get("check"):
                raise subprocess.CalledProcessError(1, argv)
            return subprocess.CompletedProcess(
                argv, 1, stdout="", stderr="compose failed"
            )
        if command == "port":
            index = argv.index("port")
            service = argv[index + 1] if index + 1 < len(argv) else ""
            if service in self.ports:
                return subprocess.CompletedProcess(
                    argv,
                    0,
                    stdout=f"127.0.0.1:{self.ports[service]}\n",
                    stderr="",
                )
            return subprocess.CompletedProcess(
                argv, 1, stdout="", stderr="unknown service"
            )
        return subprocess.CompletedProcess(argv, 0, stdout="", stderr="")


@contextmanager
def mocked_compose(fake: FakeCompose):
    with ExitStack() as stack:
        stack.enter_context(
            mock.patch.object(subprocess, "run", side_effect=fake.run)
        )
        stack.enter_context(
            mock.patch.object(
                subprocess,
                "Popen",
                side_effect=AssertionError("单测禁止启动真实子进程"),
            )
        )
        if evalenv_stack is not None and "run" in vars(evalenv_stack):
            stack.enter_context(
                mock.patch.object(evalenv_stack, "run", side_effect=fake.run)
            )
        yield


class EvalStackTest(unittest.TestCase):
    def setUp(self) -> None:
        if EvalStack is None:
            self.fail(f"缺少 evalenv.EvalStack 实现/导出: {_IMPORT_ERROR}")

    # ---------- 辅助 ----------

    def _compose_text(self) -> str:
        self.assertTrue(
            _COMPOSE_PATH.is_file(),
            f"缺少 {_COMPOSE_PATH}",
        )
        return _COMPOSE_PATH.read_text(encoding="utf-8")

    def _password_env_names(self) -> list[str]:
        text = self._compose_text()
        names = {
            name
            for name in _ENV_VAR_RE.findall(text)
            if "PASSWORD" in name.upper()
        }
        self.assertGreaterEqual(
            len(names),
            2,
            "compose 必须通过进程环境变量注入至少两个随机密码",
        )
        return sorted(names)

    @staticmethod
    def _option(args: list[str], *flags: str) -> str | None:
        for flag in flags:
            if flag in args:
                index = args.index(flag)
                if index + 1 < len(args):
                    return args[index + 1]
        return None

    @staticmethod
    def _contains_sequence(args: list[str], sequence: list[str]) -> bool:
        size = len(sequence)
        return any(
            args[index : index + size] == sequence
            for index in range(len(args) - size + 1)
        )

    @staticmethod
    def _find_calls(fake: FakeCompose, command: str) -> list[ComposeCall]:
        return [call for call in fake.calls if command in call.args]

    def _service_block(self, service: str) -> str:
        text = self._compose_text()
        match = re.search(
            rf"(?ms)^  {re.escape(service)}:[ \t]*\n(.*?)"
            r"(?=^  [A-Za-z0-9_.-]+:[ \t]*$|\Z)",
            text,
        )
        self.assertIsNotNone(match, f"compose 缺少服务 {service}")
        assert match is not None
        return match.group(1)

    def _healthcheck_block(self, service: str) -> str:
        block = self._service_block(service)
        match = re.search(
            r"(?ms)^    healthcheck:[ \t]*\n(.*?)"
            r"(?=^    [A-Za-z0-9_.-]+:[ \t]*$|\Z)",
            block,
        )
        self.assertIsNotNone(match, f"{service} 服务缺少 healthcheck")
        assert match is not None
        return match.group(1)

    def _assert_safe_call(self, call: ComposeCall) -> None:
        self.assertFalse(
            call.kwargs.get("shell", False),
            f"docker compose 禁止 shell=True: {call.args}",
        )
        self.assertNotIn(
            "--env-file",
            call.args,
            "不得通过 --env-file 读取 .env",
        )

    def _assert_safe_calls(self, fake: FakeCompose) -> None:
        for call in fake.calls:
            self._assert_safe_call(call)

    def _assert_project(self, project: str | None) -> str:
        self.assertIsNotNone(project, "docker compose 必须显式指定专属 -p 项目名")
        assert project is not None
        match = _PROJECT_RE.fullmatch(project)
        self.assertIsNotNone(
            match,
            f"compose 项目名必须是 ll-eval-<uuid>: {project!r}",
        )
        assert match is not None
        self.assertEqual(
            uuid.UUID(match.group(1)).version,
            4,
            "项目名中的 uuid 必须是随机 uuid4",
        )
        return project

    def _assert_up_call(
        self, call: ComposeCall, project: str | None = None
    ) -> str:
        args = call.args
        self._assert_safe_call(call)
        self.assertEqual(args[:2], ["docker", "compose"])
        compose_file = self._option(args, "-f", "--file")
        self.assertIsNotNone(compose_file, "必须通过 -f 指定 compose 文件")
        assert compose_file is not None
        self.assertTrue(
            Path(compose_file).is_absolute(),
            f"compose 文件路径必须是绝对路径: {compose_file!r}",
        )
        self.assertEqual(Path(compose_file).resolve(), _COMPOSE_PATH.resolve())
        project_arg = self._assert_project(
            self._option(args, "-p", "--project-name")
        )
        if project is not None:
            self.assertEqual(project_arg, project)
        self.assertTrue(
            self._contains_sequence(args, ["up", "-d", "--wait"]),
            f"启动命令必须包含 up -d --wait: {args}",
        )
        return project_arg

    def _assert_down_call(
        self, call: ComposeCall, project: str | None = None
    ) -> str:
        args = call.args
        self._assert_safe_call(call)
        self.assertEqual(args[:2], ["docker", "compose"])
        compose_file = self._option(args, "-f", "--file")
        self.assertIsNotNone(compose_file, "清理也必须指定 compose 文件")
        assert compose_file is not None
        self.assertTrue(
            Path(compose_file).is_absolute(),
            f"compose 文件路径必须是绝对路径: {compose_file!r}",
        )
        self.assertEqual(Path(compose_file).resolve(), _COMPOSE_PATH.resolve())
        project_arg = self._assert_project(
            self._option(args, "-p", "--project-name")
        )
        if project is not None:
            self.assertEqual(project_arg, project)
        self.assertTrue(
            self._contains_sequence(args, ["down", "-v"]),
            f"清理命令必须包含 down -v: {args}",
        )
        return project_arg

    def _captured_passwords(
        self, up_call: ComposeCall, names: list[str]
    ) -> list[str]:
        env = up_call.kwargs.get("env")
        self.assertIsInstance(
            env,
            dict,
            "随机密码必须通过 docker compose 子进程 env 传入",
        )
        assert isinstance(env, dict)
        compose_text = self._compose_text()
        command_line = " ".join(up_call.args)
        parent_env_values = list(os.environ.values())
        values: list[str] = []
        for name in names:
            value = env.get(name)
            self.assertIsInstance(
                value, str, f"子进程环境缺少随机密码变量 {name}"
            )
            assert isinstance(value, str)
            self.assertGreaterEqual(
                len(value), 16, f"{name} 必须是足够长的随机密码"
            )
            self.assertNotIn(
                value,
                parent_env_values,
                "密码必须是新生成值，不得读取或写回父进程环境/.env",
            )
            self.assertNotIn(value, compose_text, "密码不得写入 compose 文件")
            self.assertNotIn(value, command_line, "密码不得出现在命令行参数中")
            values.append(value)
        self.assertEqual(
            len(values),
            len(set(values)),
            "同一次启动的数据库各密码必须互不相同",
        )
        return values

    def _assert_secrets_not_on_disk(self, secrets: list[str]) -> None:
        env_dir = _AGENT_ROOT / "evalenv"
        for path in env_dir.iterdir():
            if not path.is_file():
                continue
            if path.suffix.lower() not in {
                ".py",
                ".yaml",
                ".yml",
                ".env",
                ".json",
                ".txt",
            }:
                continue
            content = path.read_text(encoding="utf-8", errors="ignore")
            for secret in secrets:
                self.assertNotIn(
                    secret,
                    content,
                    f"随机密码不得落盘到 {path.name}",
                )

    # ---------- 测试 ----------

    def test_compose_definition_is_isolated_and_single_database(self) -> None:
        text = self._compose_text()

        self.assertRegex(text, r"(?m)^\s{2}mysql:\s*$")
        self.assertRegex(text, r"(?m)^\s{2}redis:\s*$")
        self.assertRegex(
            text, r"(?m)^\s*image:\s*[\"']?mysql:8\.0[\"']?\s*$"
        )
        self.assertRegex(
            text, r"(?m)^\s*image:\s*[\"']?redis:7\.2-alpine[\"']?\s*$"
        )

        # 端口只绑定 127.0.0.1 且主机端口动态分配。
        self.assertRegex(
            text, r"(?m)^\s*-\s*[\"']?127\.0\.0\.1::3306[\"']?\s*$"
        )
        self.assertRegex(
            text, r"(?m)^\s*-\s*[\"']?127\.0\.0\.1::6379[\"']?\s*$"
        )
        self.assertNotRegex(
            text,
            r"(?m)^\s*-\s*[\"']?(?:0\.0\.0\.0:)?\d+:(?:3306|6379)[\"']?\s*$",
        )

        # 每个实例独立项目/容器，不能绑定开发环境资源。
        self.assertNotRegex(text, r"(?m)^name\s*:")
        self.assertNotRegex(text, r"(?m)^\s*container_name\s*:")
        for forbidden in (
            "ll-mysql",
            "ll-redis",
            "root123",
            "ll123456",
        ):
            self.assertNotIn(forbidden, text)

        # 时区、单库逻辑表，只读挂载仓库 schema.sql 自动初始化。
        self.assertGreaterEqual(
            len(
                re.findall(
                    r"(?m)^\s*TZ:\s*[\"']?Asia/Shanghai[\"']?\s*$",
                    text,
                )
            ),
            2,
            "mysql 与 redis 均需设置 TZ=Asia/Shanghai",
        )
        self.assertRegex(
            text,
            r"(?m)^\s*MYSQL_DATABASE:\s*[\"']?locallife[\"']?\s*$",
        )
        for forbidden in (
            "seed.sql",
            "schema-shards.sql",
            "db/sharding",
            "locallife_0",
            "locallife_1",
        ):
            self.assertNotIn(forbidden, text)

        mounts = re.findall(
            r"(?m)^\s*-\s*[\"']?([^\s\"']*db/init/schema\.sql):"
            r"([^\s\"']+):ro[\"']?\s*$",
            text,
        )
        self.assertEqual(
            len(mounts),
            1,
            "必须只读挂载仓库 db/init/schema.sql",
        )
        source, target = mounts[0]
        self.assertEqual(
            (_COMPOSE_PATH.parent / source).resolve(),
            _SCHEMA_PATH.resolve(),
        )
        self.assertEqual(target, "/docker-entrypoint-initdb.d/schema.sql")

        # 密码全部来自环境变量占位符，不写死、不读 .env。
        self.assertRegex(
            text,
            r"(?m)^\s*MYSQL_ROOT_PASSWORD:\s*[\"']?\$\{[A-Za-z_][A-Za-z0-9_]*",
        )
        self.assertRegex(
            text,
            r"(?m)^\s*MYSQL_PASSWORD:\s*[\"']?\$\{[A-Za-z_][A-Za-z0-9_]*",
        )
        self.assertNotRegex(text, r"(?m)^\s*env_file\s*:")
        self.assertGreaterEqual(len(self._password_env_names()), 2)

    def test_compose_has_two_healthchecks_and_mysql_queries_orders_over_tcp(
        self,
    ) -> None:
        for service in ("mysql", "redis"):
            healthcheck = self._healthcheck_block(service)
            self.assertRegex(
                healthcheck,
                r"(?m)^      test:",
                f"{service} healthcheck 必须配置 test",
            )

        mysql_healthcheck = self._healthcheck_block("mysql")
        self.assertRegex(
            mysql_healthcheck,
            r"(?is)\bselect\b.*?\bfrom\s+`?orders`?\b",
            "mysql healthcheck 必须查询 orders 表以确认初始化完成",
        )
        self.assertRegex(
            mysql_healthcheck,
            r"(?i)(?:--protocol(?:=|[ \t]+)TCP\b|"
            r"(?:--host(?:=|[ \t]+)|-h[ \t]*)['\"]?127\.0\.0\.1\b)",
            "mysql healthcheck 必须通过 TCP 连接（127.0.0.1 或 --protocol=TCP）",
        )

    def test_compose_disables_dotenv_and_removes_compose_env_files(self) -> None:
        fake = FakeCompose()
        parent_env = {
            "COMPOSE_ENV_FILES": str(_AGENT_ROOT / "evalenv" / ".env"),
            "COMPOSE_DISABLE_ENV_FILE": "0",
        }
        with mock.patch.dict(os.environ, parent_env, clear=False):
            with mocked_compose(fake):
                with EvalStack() as stack:
                    self.assertTrue(stack.redis_url)

        self.assertGreaterEqual(len(fake.calls), 4)
        for call in fake.calls:
            env = call.kwargs.get("env")
            self.assertIsInstance(
                env,
                dict,
                f"compose 调用必须显式传入子进程环境: {call.args}",
            )
            assert isinstance(env, dict)
            self.assertEqual(
                env.get("COMPOSE_DISABLE_ENV_FILE"),
                "1",
                f"必须设置 COMPOSE_DISABLE_ENV_FILE=1: {call.args}",
            )
            self.assertNotIn(
                "COMPOSE_ENV_FILES",
                env,
                f"必须移除 COMPOSE_ENV_FILES，禁止 Compose 自动读取 .env: {call.args}",
            )

    def test_port_queries_specify_service_container_port(self) -> None:
        fake = FakeCompose()
        with mocked_compose(fake):
            with EvalStack() as stack:
                self.assertTrue(stack.redis_url)

        port_calls = self._find_calls(fake, "port")
        for service, container_port in (("mysql", "3306"), ("redis", "6379")):
            self.assertTrue(
                any(
                    self._contains_sequence(
                        call.args, ["port", service, container_port]
                    )
                    for call in port_calls
                ),
                f"必须执行 docker compose port {service} {container_port}: "
                f"{[call.args for call in port_calls]}",
            )

    def test_context_starts_isolated_project_and_exit_cleans_it(self) -> None:
        names = self._password_env_names()
        fake = FakeCompose()
        with mocked_compose(fake):
            stack = EvalStack()
            self.assertEqual(
                fake.calls,
                [],
                "构造 EvalStack 时不应立即启动容器",
            )
            with stack as entered:
                self.assertIs(entered, stack)
                up_calls = self._find_calls(fake, "up")
                self.assertEqual(len(up_calls), 1)
                project = self._assert_up_call(up_calls[0])
                passwords = self._captured_passwords(up_calls[0], names)
                self._assert_secrets_not_on_disk(passwords)

                parsed = urllib.parse.urlparse(stack.redis_url)
                self.assertEqual(parsed.scheme, "redis")
                self.assertEqual(parsed.hostname, "127.0.0.1")
                self.assertEqual(parsed.port, _REDIS_PORT)

            down_calls = self._find_calls(fake, "down")
            self.assertEqual(len(down_calls), 1)
            self._assert_down_call(down_calls[0], project)
            self._assert_safe_calls(fake)

    def test_each_instance_gets_unique_project_and_passwords(self) -> None:
        names = self._password_env_names()
        fake = FakeCompose()
        with mocked_compose(fake):
            for _ in range(2):
                with EvalStack() as stack:
                    self.assertTrue(stack.redis_url)

        up_calls = self._find_calls(fake, "up")
        down_calls = self._find_calls(fake, "down")
        self.assertEqual(len(up_calls), 2)
        self.assertEqual(len(down_calls), 2)

        projects = [self._assert_up_call(call) for call in up_calls]
        self.assertEqual(
            len(set(projects)),
            2,
            "每个实例必须使用互不相同的专属 compose 项目",
        )

        all_passwords: list[str] = []
        for up_call, down_call, project in zip(up_calls, down_calls, projects):
            self.assertEqual(self._assert_down_call(down_call), project)
            values = self._captured_passwords(up_call, names)
            all_passwords.extend(values)
        self.assertEqual(
            len(all_passwords),
            len(set(all_passwords)),
            "不同实例不得复用密码",
        )
        self._assert_safe_calls(fake)

    def test_body_exception_still_cleans_own_project(self) -> None:
        class BodyFailure(RuntimeError):
            pass

        fake = FakeCompose()
        with mocked_compose(fake):
            with self.assertRaises(BodyFailure):
                with EvalStack():
                    raise BodyFailure("body failed")

        up_calls = self._find_calls(fake, "up")
        down_calls = self._find_calls(fake, "down")
        self.assertEqual(len(up_calls), 1)
        self.assertEqual(len(down_calls), 1)
        project = self._assert_up_call(up_calls[0])
        self._assert_down_call(down_calls[0], project)
        self._assert_safe_calls(fake)

    def test_startup_failure_cleans_own_project_and_raises(self) -> None:
        fake = FakeCompose(fail_phase="up")
        entered = False
        with mocked_compose(fake):
            with self.assertRaises(Exception):
                with EvalStack():
                    entered = True

        self.assertFalse(entered, "启动失败时不得进入 with 语句体")
        up_calls = self._find_calls(fake, "up")
        down_calls = self._find_calls(fake, "down")
        self.assertEqual(len(up_calls), 1)
        self.assertEqual(
            len(down_calls),
            1,
            "启动失败后必须对本次专属项目执行 down -v",
        )
        project = self._assert_up_call(up_calls[0])
        self._assert_down_call(down_calls[0], project)
        self._assert_safe_calls(fake)

    def test_down_failure_is_visible_not_silently_ignored(self) -> None:
        fake = FakeCompose(fail_phase="down")
        with mocked_compose(fake):
            with self.assertRaises(Exception):
                with EvalStack():
                    pass

        down_calls = self._find_calls(fake, "down")
        self.assertEqual(len(down_calls), 1)
        self._assert_down_call(down_calls[0])

    def test_connect_unavailable_after_exit(self) -> None:
        fake = FakeCompose()
        with mocked_compose(fake):
            with EvalStack() as stack:
                self.assertTrue(stack.redis_url)

            try:
                import pymysql
            except ImportError as exc:
                self.fail(f"PyMySQL 未安装: {exc}")

            with mock.patch.object(pymysql, "connect") as connect_mock:
                with self.assertRaises(Exception):
                    stack.connect()
            connect_mock.assert_not_called()

    def test_public_connection_settings_are_exposed_while_running(self) -> None:
        names = self._password_env_names()
        fake = FakeCompose()
        with mocked_compose(fake):
            with EvalStack() as stack:
                passwords = self._captured_passwords(
                    self._find_calls(fake, "up")[0], names
                )
                self.assertEqual(_MYSQL_PORT, stack.mysql_port)
                self.assertEqual(_REDIS_PORT, stack.redis_port)
                self.assertEqual("127.0.0.1", stack.mysql_host)
                self.assertEqual("eval", stack.mysql_user)
                self.assertEqual("locallife", stack.mysql_database)
                self.assertIn(stack.mysql_password, passwords)
                self.assertTrue(stack.redis_url)
            self.assertIsNone(stack.mysql_port)
            self.assertIsNone(stack.redis_port)
            self.assertEqual("", stack.redis_url)

    def test_connect_returns_pymysql_dictcursor_connection_without_autocommit(
        self,
    ) -> None:
        names = self._password_env_names()
        fake = FakeCompose()
        with mocked_compose(fake):
            with EvalStack() as stack:
                up_calls = self._find_calls(fake, "up")
                self.assertEqual(len(up_calls), 1)
                passwords = self._captured_passwords(up_calls[0], names)

                try:
                    import pymysql
                except ImportError as exc:
                    self.fail(f"PyMySQL 未安装: {exc}")

                conn = mock.Mock()
                conn.autocommit = mock.Mock()
                with mock.patch.object(
                    pymysql, "connect", return_value=conn
                ) as connect_mock:
                    result = stack.connect()

                self.assertIs(result, conn)
                connect_mock.assert_called_once()
                kwargs = connect_mock.call_args.kwargs
                self.assertEqual(kwargs.get("host"), "127.0.0.1")
                self.assertEqual(kwargs.get("port"), _MYSQL_PORT)
                database = kwargs.get("database", kwargs.get("db"))
                self.assertEqual(database, "locallife")
                self.assertTrue(kwargs.get("user"), "必须指定非空数据库用户")
                password = kwargs.get("password", kwargs.get("passwd"))
                self.assertIn(password, passwords)
                self.assertIs(
                    kwargs.get("cursorclass"),
                    pymysql.cursors.DictCursor,
                )
                if "autocommit" in kwargs:
                    self.assertIs(kwargs["autocommit"], False)
                else:
                    conn.autocommit.assert_called_with(False)
            self._assert_safe_calls(fake)


if __name__ == "__main__":
    unittest.main()
