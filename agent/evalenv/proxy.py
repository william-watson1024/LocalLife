"""评测用可控故障代理：转发 Agent 到 Java 的 HTTP 请求并注入网络故障。"""

from __future__ import annotations

import http.client
import json
import re
import threading
import time
from dataclasses import dataclass, field
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Any
from urllib.parse import urlsplit

from .models import FaultRule

_HOP_HEADERS = {
    "connection",
    "keep-alive",
    "proxy-authenticate",
    "proxy-authorization",
    "te",
    "trailers",
    "transfer-encoding",
    "upgrade",
    "host",
    "content-length",
}


@dataclass
class ProxyCall:
    method: str
    path: str
    status: int | None
    fault: str | None
    timestamp: float
    body: Any = None
    duration_ms: int = 0


@dataclass
class _RuleState:
    rule: FaultRule
    remaining: int


@dataclass
class _ProxyState:
    target_host: str
    target_port: int
    rules: list[_RuleState]
    lock: threading.Lock = field(default_factory=threading.Lock)
    calls: list[ProxyCall] = field(default_factory=list)

    def match(self, method: str, path: str) -> FaultRule | None:
        with self.lock:
            for item in self.rules:
                if item.remaining <= 0:
                    continue
                rule = item.rule
                if rule.method and rule.method.upper() != method.upper():
                    continue
                if rule.path is not None and urlsplit(path).path != rule.path:
                    continue
                if rule.path_regex is not None:
                    if re.search(rule.path_regex, path) is None:
                        continue
                item.remaining -= 1
                return rule
        return None

    def add_call(self, call: ProxyCall) -> None:
        with self.lock:
            self.calls.append(call)


class _ProxyHandler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    server_version = "EvalFaultProxy/1.0"

    def log_message(self, format: str, *args: Any) -> None:  # noqa: A002
        return

    @property
    def state(self) -> _ProxyState:
        return self.server.proxy_state  # type: ignore[attr-defined]

    def do_GET(self) -> None:
        self._handle()

    def do_POST(self) -> None:
        self._handle()

    def do_PUT(self) -> None:
        self._handle()

    def do_PATCH(self) -> None:
        self._handle()

    def do_DELETE(self) -> None:
        self._handle()

    def _handle(self) -> None:
        started = time.time()
        length = int(self.headers.get("Content-Length", "0") or "0")
        raw_body = self.rfile.read(length) if length > 0 else b""
        body_for_log = _parse_body(raw_body)
        rule = self.state.match(self.command, self.path)
        action = rule.action if rule else None

        if action in {"unavailable", "http_error"}:
            status = rule.status_code if rule else 503
            self._send_json(status, {"code": status, "message": "评测故障注入"})
            self._record(status, action, started, body_for_log)
            return
        if action == "drop_before_forward":
            self.close_connection = True
            self._record(None, action, started, body_for_log)
            return
        if action == "timeout":
            delay_ms = (rule.delay_ms if rule else 0) or 4500
            time.sleep(delay_ms / 1000)
            if rule and rule.status_code >= 400:
                self._send_json(rule.status_code, {"code": rule.status_code, "message": "评测超时注入"})
                self._record(rule.status_code, action, started, body_for_log)
            else:
                self.close_connection = True
                self._record(None, action, started, body_for_log)
            return

        dropped = action == "drop_after_forward"
        try:
            response = self._forward(raw_body)
        except Exception:
            self._send_json(502, {"code": 502, "message": "评测代理上游不可用"})
            self._record(502, "upstream_error", started, body_for_log)
            return
        status, headers, raw_response = response
        if dropped:
            self.close_connection = True
            self._record(status, action, started, body_for_log)
            return
        self.send_response(status)
        for name, value in headers:
            if name.lower() in _HOP_HEADERS:
                continue
            self.send_header(name, value)
        self.send_header("Content-Length", str(len(raw_response)))
        self.end_headers()
        if raw_response:
            self.wfile.write(raw_response)
        self._record(status, action, started, body_for_log)

    def _forward(self, raw_body: bytes) -> tuple[int, list[tuple[str, str]], bytes]:
        headers: dict[str, str] = {}
        for name, value in self.headers.items():
            if name.lower() in _HOP_HEADERS:
                continue
            headers[name] = value
        if raw_body:
            headers["Content-Length"] = str(len(raw_body))
        connection = http.client.HTTPConnection(
            self.state.target_host, self.state.target_port, timeout=30
        )
        try:
            connection.request(self.command, self.path, body=raw_body or None, headers=headers)
            response = connection.getresponse()
            payload = response.read()
            response_headers = [(name, value) for name, value in response.getheaders()]
            return response.status, response_headers, payload
        finally:
            connection.close()

    def _send_json(self, status: int, payload: dict[str, Any]) -> None:
        body = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def _record(
        self, status: int | None, fault: str | None, started: float, body: Any
    ) -> None:
        self.state.add_call(
            ProxyCall(
                method=self.command,
                path=self.path,
                status=status,
                fault=fault,
                timestamp=started,
                body=body,
                duration_ms=int((time.time() - started) * 1000),
            )
        )


def _parse_body(raw: bytes) -> Any:
    if not raw:
        return None
    try:
        return json.loads(raw.decode("utf-8"))
    except (UnicodeDecodeError, json.JSONDecodeError):
        text = raw.decode("utf-8", errors="replace")
        return text if len(text) <= 2000 else text[:2000] + "…"


class FaultProxy:
    """在 127.0.0.1 随机端口运行，按规则扣减次数注入故障。"""

    def __init__(self, target_base_url: str, rules: list[FaultRule] | None = None) -> None:
        parsed = urlsplit(target_base_url)
        if parsed.scheme != "http" or not parsed.hostname:
            raise ValueError("target_base_url must be http://host:port")
        self._target_host = parsed.hostname
        self._target_port = parsed.port or 80
        self._rules = [_RuleState(rule, rule.times) for rule in (rules or [])]
        self._state = _ProxyState(self._target_host, self._target_port, self._rules)
        self._server: ThreadingHTTPServer | None = None
        self._thread: threading.Thread | None = None
        self.base_url: str | None = None

    @property
    def calls(self) -> list[ProxyCall]:
        with self._state.lock:
            return list(self._state.calls)

    def start(self) -> "FaultProxy":
        server = ThreadingHTTPServer(("127.0.0.1", 0), _ProxyHandler)
        server.daemon_threads = True
        server.proxy_state = self._state  # type: ignore[attr-defined]
        self._server = server
        self._thread = threading.Thread(
            target=server.serve_forever,
            name="eval-fault-proxy",
            daemon=True,
        )
        self._thread.start()
        self.base_url = f"http://127.0.0.1:{server.server_address[1]}"
        return self

    def stop(self) -> None:
        server, thread = self._server, self._thread
        self._server = None
        self._thread = None
        if server is not None:
            server.shutdown()
            server.server_close()
        if thread is not None:
            thread.join(timeout=5)

    def __enter__(self) -> "FaultProxy":
        return self.start()

    def __exit__(self, exc_type, exc, tb) -> bool:
        self.stop()
        return False
