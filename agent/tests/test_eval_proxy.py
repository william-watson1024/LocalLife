from __future__ import annotations

import sys
import threading
import unittest
from contextlib import contextmanager
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from typing import Iterator

import httpx

_AGENT_ROOT = Path(__file__).resolve().parents[1]
if str(_AGENT_ROOT) not in sys.path:
    sys.path.insert(0, str(_AGENT_ROOT))

from evalenv.models import FaultRule
from evalenv.proxy import FaultProxy


class _TargetServer(ThreadingHTTPServer):
    daemon_threads = True
    calls: list[dict]


class _TargetHandler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, format: str, *args) -> None:  # noqa: A002
        return

    def do_POST(self) -> None:
        length = int(self.headers.get("Content-Length", "0") or "0")
        body = self.rfile.read(length).decode("utf-8")
        self.server.calls.append({"path": self.path, "body": body})
        payload = b'{"ok":true}'
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(payload)))
        self.end_headers()
        self.wfile.write(payload)


@contextmanager
def target_server() -> Iterator[tuple[str, _TargetServer]]:
    server = _TargetServer(("127.0.0.1", 0), _TargetHandler)
    server.calls = []
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()
    try:
        yield f"http://127.0.0.1:{server.server_address[1]}", server
    finally:
        server.shutdown()
        server.server_close()
        thread.join(timeout=5)


class FaultProxyTest(unittest.TestCase):
    def test_normal_request_is_forwarded_and_recorded(self) -> None:
        with target_server() as (target, server):
            with FaultProxy(target) as proxy:
                response = httpx.post(
                    f"{proxy.base_url}/api/echo", json={"a": 1}, trust_env=False
                )
                self.assertEqual(200, response.status_code)
                self.assertEqual([{"path": "/api/echo", "body": '{"a":1}'}], server.calls)
                self.assertEqual(1, len(proxy.calls))
                call = proxy.calls[0]
                self.assertEqual("POST", call.method)
                self.assertEqual(200, call.status)
                self.assertIsNone(call.fault)
                self.assertEqual({"a": 1}, call.body)

    def test_unavailable_is_consumed_once_and_does_not_reach_target(self) -> None:
        rules = [FaultRule(path="/api/echo", action="unavailable", status_code=503, times=1)]
        with target_server() as (target, server):
            with FaultProxy(target, rules) as proxy:
                first = httpx.post(
                    f"{proxy.base_url}/api/echo", json={}, trust_env=False
                )
                second = httpx.post(
                    f"{proxy.base_url}/api/echo", json={}, trust_env=False
                )
                self.assertEqual(503, first.status_code)
                self.assertEqual(200, second.status_code)
                self.assertEqual(1, len(server.calls))
                self.assertEqual("unavailable", proxy.calls[0].fault)
                self.assertIsNone(proxy.calls[1].fault)

    def test_timeout_returns_configured_status_without_forwarding(self) -> None:
        rules = [
            FaultRule(
                path="/api/echo",
                action="timeout",
                delay_ms=30,
                status_code=504,
                times=1,
            )
        ]
        with target_server() as (target, server):
            with FaultProxy(target, rules) as proxy:
                response = httpx.post(
                    f"{proxy.base_url}/api/echo", json={}, trust_env=False, timeout=5
                )
                self.assertEqual(504, response.status_code)
                self.assertEqual([], server.calls)
                self.assertEqual("timeout", proxy.calls[0].fault)

    def test_drop_after_forward_still_reaches_target(self) -> None:
        rules = [
            FaultRule(path="/api/echo", action="drop_after_forward", times=1)
        ]
        with target_server() as (target, server):
            with FaultProxy(target, rules) as proxy:
                with self.assertRaises(httpx.HTTPError):
                    httpx.post(
                        f"{proxy.base_url}/api/echo",
                        json={"sideEffect": True},
                        trust_env=False,
                        timeout=5,
                    )
                self.assertEqual(1, len(server.calls))
                self.assertEqual("drop_after_forward", proxy.calls[0].fault)
                self.assertEqual(200, proxy.calls[0].status)

    def test_method_and_regex_filters_are_respected(self) -> None:
        rules = [
            FaultRule(
                method="GET",
                path_regex=r"^/api/echo$",
                action="unavailable",
                times=1,
            )
        ]
        with target_server() as (target, server):
            with FaultProxy(target, rules) as proxy:
                response = httpx.post(
                    f"{proxy.base_url}/api/echo", json={}, trust_env=False
                )
                self.assertEqual(200, response.status_code)
                call = httpx.get(f"{proxy.base_url}/api/echo", trust_env=False)
                self.assertEqual(503, call.status_code)
                self.assertEqual(1, len(server.calls))


if __name__ == "__main__":
    unittest.main()
