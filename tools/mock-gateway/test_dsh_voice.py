#!/usr/bin/env python3
"""Stdlib-only tests for the DSH voice loop.

Run from tools/mock-gateway:
    python -m unittest test_dsh_voice -v

The tests start a local fake relay HTTP server that implements the relay
endpoints used by DshVoiceLoop (/api/sessions, /api/session, /api/send).
They never touch the real DSH relay or send a prompt to a real session.
"""
import asyncio
import copy
import http.server
import json
import os
import sys
import threading
import time
import types
import unittest
import urllib.parse

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from dsh_bridge import DshRelayClient
from dsh_voice import DshVoiceLoop
from voice_pipeline import is_usable_transcript


class FakeRelay:
    """Mutable fake relay state shared by the HTTP handler and the test."""

    def __init__(self, token="test-token"):
        self.token = token
        self.lock = threading.Lock()
        self.sessions = []
        self.details = {}
        self.sent = []
        self.get_sessions_calls = 0
        self.get_session_calls = 0
        self.fail_session_get = False
        self.session_hook = None
        self.last_auth = None


class _RelayHandler(http.server.BaseHTTPRequestHandler):
    def _json(self, obj, status=200):
        data = json.dumps(obj, ensure_ascii=False).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self):
        fake = self.server.fake
        fake.last_auth = self.headers.get("Authorization")
        parsed = urllib.parse.urlparse(self.path)
        if parsed.path == "/api/sessions":
            with fake.lock:
                fake.get_sessions_calls += 1
                sessions = copy.deepcopy(fake.sessions)
            self._json({"ok": True, "sessions": sessions})
            return
        if parsed.path == "/api/approvals":
            self._json({"ok": True, "approvals": []})
            return
        if parsed.path == "/api/session":
            qs = urllib.parse.parse_qs(parsed.query)
            sid = (qs.get("id") or [""])[0]
            with fake.lock:
                fake.get_session_calls += 1
                call_no = fake.get_session_calls
                fail = fake.fail_session_get
                detail = copy.deepcopy(fake.details.get(sid))
                hook = fake.session_hook
            if fail:
                self._json({"ok": False, "error": "simulated failure"}, status=500)
                return
            if detail is None:
                self._json({"ok": False, "error": "session not found"}, status=404)
                return
            if hook is not None:
                hooked = hook(sid, call_no, detail)
                if hooked is not None:
                    detail = hooked
            self._json(detail)
            return
        self._json({"ok": False, "error": "not found"}, status=404)

    def do_POST(self):
        fake = self.server.fake
        fake.last_auth = self.headers.get("Authorization")
        parsed = urllib.parse.urlparse(self.path)
        if parsed.path != "/api/send":
            self._json({"ok": False, "error": "not found"}, status=404)
            return
        length = int(self.headers.get("Content-Length", "0"))
        try:
            body = json.loads(self.rfile.read(length).decode("utf-8"))
        except Exception:
            body = {}
        sid = str(body.get("sessionId") or "")
        text = str(body.get("text") or "")
        with fake.lock:
            fake.sent.append((sid, text))
        self._json({"ok": True})

    def log_message(self, fmt, *args):
        pass


class DshVoiceTests(unittest.TestCase):
    def setUp(self):
        self.fake = FakeRelay()
        self.server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), _RelayHandler)
        self.server.fake = self.fake
        self.thread = threading.Thread(
            target=self.server.serve_forever, kwargs={"poll_interval": 0.05}, daemon=True)
        self.thread.start()
        base = "http://127.0.0.1:%d" % self.server.server_address[1]
        self.client = DshRelayClient(base, "test-token")
        self.gateway = types.SimpleNamespace(sessions=[], messages=[])
        self.logs = []
        self.loop = DshVoiceLoop(
            self.gateway, self.client, reply_timeout=0.5, poll_interval=0.02,
            log=self.logs.append,
        )

    def tearDown(self):
        self.server.shutdown()
        self.server.server_close()
        self.thread.join(timeout=2)

    def _set_session(self, sid, messages=None):
        self.gateway.sessions.append({"id": sid, "title": sid})
        with self.fake.lock:
            self.fake.sessions.append({"id": sid, "title": sid, "subagent": False, "blank": False})
            self.fake.details[sid] = {"ok": True, "sessionId": sid, "messages": list(messages or [])}

    def _reply_after_send_hook(self, reply_text, reply_seq=9):
        def hook(sid, call_no, detail):
            if self.fake.sent:
                detail = copy.deepcopy(detail)
                detail.setdefault("messages", []).append(
                    {"seq": reply_seq, "role": "assistant", "text": reply_text, "time": 9000})
                return detail
            return None
        return hook

    def test_maps_exact_session_id_and_sends(self):
        self._set_session("session-a", [
            {"seq": 3, "role": "assistant", "text": "旧回复", "time": 1000},
        ])
        self.fake.session_hook = self._reply_after_send_hook("真实助手回复", reply_seq=4)
        self.assertEqual(self.loop.resolve_session("session-a"), ("session-a", "exact"))
        reply = self.loop.turn("session-a", "打开设置")
        self.assertEqual(reply, "真实助手回复")
        self.assertEqual(self.fake.sent, [("session-a", "打开设置")])
        self.assertEqual(self.fake.last_auth, "Bearer test-token")

    def test_maps_bridge_message_id_to_real_session(self):
        self.gateway.sessions = [{"id": "session-other", "title": "other"}]
        self.gateway.messages = [
            {"id": "dsh-session-b-7", "session_id": "session-b", "role": "assistant", "text": "旧"},
        ]
        self.fake.sessions = [{"id": "session-b", "title": "b", "subagent": False, "blank": False}]
        self.fake.details["session-b"] = {
            "ok": True,
            "sessionId": "session-b",
            "messages": [{"seq": 1, "role": "assistant", "text": "旧", "time": 1}],
        }
        self.fake.session_hook = self._reply_after_send_hook("映射成功回复", reply_seq=2)
        self.assertEqual(self.loop.resolve_session("dsh-session-b-7"), ("session-b", "message"))
        self.assertEqual(self.loop.resolve_session("dsh-session-b-999"), ("session-b", "message-prefix"))
        reply = self.loop.turn("dsh-session-b-7", "你好")
        self.assertEqual(reply, "映射成功回复")
        self.assertEqual(self.fake.sent, [("session-b", "你好")])

    def test_unknown_session_falls_back_to_available_session(self):
        self._set_session("session-first", [])
        self.fake.sessions.insert(0, {"id": "session-blank", "blank": True, "subagent": False})
        self.fake.session_hook = self._reply_after_send_hook("回退后的回复", reply_seq=1)
        self.assertEqual(self.loop.resolve_session("s1"), ("session-first", "fallback"))
        reply = self.loop.turn("s1", "你好")
        self.assertEqual(reply, "回退后的回复")
        self.assertEqual(self.fake.sent, [("session-first", "你好")])
        self.assertTrue(any("fallback" in line for line in self.logs))

    def test_fallback_uses_relay_list_when_bridge_snapshot_empty(self):
        self.gateway.sessions = []
        self.fake.sessions = [
            {"id": "blank", "blank": True, "subagent": False},
            {"id": "sub", "blank": False, "subagent": True},
            {"id": "real", "blank": False, "subagent": False},
        ]
        self.fake.details["real"] = {"ok": True, "sessionId": "real", "messages": []}
        self.fake.session_hook = self._reply_after_send_hook("列表回退回复", reply_seq=1)
        self.assertEqual(self.loop.resolve_session("missing"), ("real", "fallback"))
        reply = self.loop.turn("missing", "你好")
        self.assertEqual(reply, "列表回退回复")
        self.assertEqual(self.fake.sent, [("real", "你好")])

    def test_waits_for_new_reply_and_ignores_old_messages(self):
        old = {"seq": 5, "role": "assistant", "text": "旧回复", "time": 1000}
        self._set_session("session-a", [old])
        polls_after_send = {"n": 0}

        def hook(sid, call_no, detail):
            if not self.fake.sent:
                return None
            polls_after_send["n"] += 1
            if polls_after_send["n"] == 1:
                return detail  # still only the old assistant message
            return {
                "ok": True,
                "messages": [old, {"seq": 7, "role": "assistant", "text": "新回复", "time": 2000}],
            }

        self.fake.session_hook = hook
        reply = self.loop.turn("session-a", "打开设置")
        self.assertEqual(reply, "新回复")
        self.assertEqual(self.fake.sent, [("session-a", "打开设置")])
        self.assertEqual(polls_after_send["n"], 2)
        self.assertGreaterEqual(self.fake.get_session_calls, 3)  # baseline + 2 polls

    def test_reply_without_seq_uses_fingerprint(self):
        old = {"role": "assistant", "text": "旧回复", "time": 1000}
        self._set_session("session-a", [old])

        def hook(sid, call_no, detail):
            if self.fake.sent:
                return {
                    "ok": True,
                    "messages": [old, {"role": "assistant", "text": "新回复", "time": 2000}],
                }
            return None

        self.fake.session_hook = hook
        self.assertEqual(self.loop.turn("session-a", "你好"), "新回复")

    def test_timeout_returns_fallback_reply(self):
        self._set_session("session-a", [
            {"seq": 5, "role": "assistant", "text": "旧回复", "time": 1000},
        ])
        self.loop.reply_timeout = 0.15
        self.loop.poll_interval = 0.02
        started = time.monotonic()
        reply = self.loop.turn("session-a", "这句没人回")
        elapsed = time.monotonic() - started
        self.assertIn("秒内没收到助手回复", reply)
        self.assertGreaterEqual(elapsed, 0.12)
        self.assertEqual(self.fake.sent, [("session-a", "这句没人回")])
        self.assertNotEqual(reply, "旧回复")
        self.assertTrue(any("timeout waiting for reply" in line for line in self.logs))

    def test_same_session_concurrent_turn_is_rejected(self):
        old = {"seq": 5, "role": "assistant", "text": "旧回复", "time": 1000}
        self._set_session("session-a", [old])
        polled = threading.Event()
        release = threading.Event()

        def hook(sid, call_no, detail):
            if not self.fake.sent:
                return None
            if not release.is_set():
                polled.set()
                return detail  # keep returning only the old message
            return {
                "ok": True,
                "messages": [old, {"seq": 6, "role": "assistant", "text": "第一轮的回复", "time": 2000}],
            }

        self.fake.session_hook = hook
        self.loop.reply_timeout = 2.0
        self.loop.poll_interval = 0.01
        results = {}

        def first():
            results["first"] = self.loop.turn("session-a", "第一句")

        thread = threading.Thread(target=first)
        thread.start()
        try:
            self.assertTrue(polled.wait(2.0), "first turn never reached a post-send poll")
            busy = self.loop.turn("session-a", "第二句")
            self.assertIn("还在等待 DSH 回复", busy)
            self.assertEqual(len(self.fake.sent), 1)
        finally:
            release.set()
            thread.join(timeout=3)
        self.assertFalse(thread.is_alive())
        self.assertEqual(results.get("first"), "第一轮的回复")
        self.assertEqual(self.fake.sent, [("session-a", "第一句")])

    def test_baseline_failure_does_not_send(self):
        self.gateway.sessions.append({"id": "session-a", "title": "a"})
        self.fake.fail_session_get = True
        reply = self.loop.turn("session-a", "不要发")
        self.assertIn("无法读取 DSH 会话状态", reply)
        self.assertEqual(self.fake.sent, [])
        self.assertEqual(self.fake.get_session_calls, 2)  # one retry

    def test_no_available_session_returns_fallback(self):
        self.gateway.sessions = []
        self.fake.sessions = [{"id": "blank", "blank": True}, {"id": "sub", "subagent": True}]
        reply = self.loop.turn("s1", "你好")
        self.assertEqual(reply, "没有可用的 DSH 会话，语音未发送。")
        self.assertEqual(self.fake.sent, [])

    def test_usable_transcript_rejects_placeholders(self):
        self.assertFalse(is_usable_transcript("（未配置 ASR，收到 1.0 秒音频）", "fallback"))
        self.assertFalse(is_usable_transcript("（Vosk 未识别到有效语音）", "vosk"))
        self.assertFalse(is_usable_transcript("（ASR 失败：boom）", "error"))
        self.assertFalse(is_usable_transcript("", "vosk"))
        self.assertFalse(is_usable_transcript("。，？", "sensevoice"))
        self.assertFalse(is_usable_transcript("嗯", "sensevoice"))
        self.assertFalse(is_usable_transcript("嗯嗯嗯", "sensevoice"))
        self.assertFalse(is_usable_transcript("啊啊啊", "sensevoice"))
        self.assertTrue(is_usable_transcript("打开设置", "vosk"))
        self.assertTrue(is_usable_transcript("你好", "sensevoice"))

    def test_dsh_gateway_creates_voice_loop(self):
        import server as gateway_server
        gateway = gateway_server.Gateway(
            dsh_relay="http://127.0.0.1:9", dsh_token="dummy",
            dsh_reply_timeout=12.5, dsh_reply_poll=0.25,
        )
        self.assertIsNotNone(gateway.dsh)
        self.assertIsNotNone(gateway.dsh_voice)
        self.assertEqual(gateway.dsh_voice.reply_timeout, 12.5)
        self.assertEqual(gateway.dsh_voice.poll_interval, 0.25)

    def test_non_dsh_gateway_keeps_mock_flow(self):
        import server as gateway_server
        gateway = gateway_server.Gateway(voice_mode="tts", tts_backend="none")
        self.assertIsNone(gateway.dsh)
        self.assertIsNone(gateway.dsh_voice)
        before = len(gateway.messages)
        asyncio.run(gateway.add_voice_messages("s1", "你好", "回复"))
        self.assertEqual(len(gateway.messages), before + 2)
        self.assertEqual(gateway.session("s1")["preview"], "回复")


if __name__ == "__main__":
    unittest.main()
