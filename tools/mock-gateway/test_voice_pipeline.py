#!/usr/bin/env python3
"""Stdlib-only tests for voice_pipeline helpers.

Run: python -m unittest test_voice_pipeline -v
"""
import http.server
import json
import os
import sys
import tempfile
import threading
import unittest
import wave

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import voice_pipeline as vp


class _MockLLM(http.server.BaseHTTPRequestHandler):
    def do_POST(self):
        length = int(self.headers.get("Content-Length", "0"))
        body = self.rfile.read(length)
        try:
            req = json.loads(body.decode("utf-8"))
            user_text = req["messages"][-1]["content"]
        except Exception:
            user_text = ""
        resp = {"choices": [{"message": {"role": "assistant", "content": "LLM回复：" + user_text}}]}
        data = json.dumps(resp, ensure_ascii=False).encode("utf-8")
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def log_message(self, fmt, *args):
        pass


class VoicePipelineTests(unittest.TestCase):
    def test_wav_to_pcm16k_downsamples_mono(self):
        with tempfile.TemporaryDirectory() as d:
            path = os.path.join(d, "t.wav")
            with wave.open(path, "wb") as w:
                w.setnchannels(1)
                w.setsampwidth(2)
                w.setframerate(8000)
                w.writeframes(b"\x00\x00" * 8000)  # 1 second silence
            pcm = vp.wav_to_pcm16k(path)
            self.assertEqual(len(pcm), 32000)

    def test_make_reply_placeholder(self):
        text = vp.make_reply("你好")
        self.assertIn("你好", text)

    def test_make_reply_openai_compatible(self):
        server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), _MockLLM)
        port = server.server_address[1]
        t = threading.Thread(target=server.serve_forever, daemon=True)
        t.start()
        try:
            reply = vp.make_reply("打开设置", llm_url="http://127.0.0.1:%d/v1" % port, llm_api_key="x", llm_model="mock")
            self.assertEqual(reply, "LLM回复：打开设置")
        finally:
            server.shutdown()
            server.server_close()

    def test_make_reply_llm_failure_falls_back(self):
        reply = vp.make_reply("你好", llm_url="http://127.0.0.1:9/v1", llm_api_key="x", llm_model="mock")
        self.assertIn("你好", reply)
        self.assertIn("本地服务器生成的回复", reply)

    def test_transcribe_without_model_fallback(self):
        text, engine = vp.transcribe(b"\x00\x00" * 16000, "")
        self.assertEqual(engine, "fallback")
        self.assertIn("1.0", text)

    def test_clean_for_tts_strips_markdown(self):
        raw = "**重点**\n- 第一项\n`code` [链接](https://example.com)\n```py\nprint(1)\n```"
        out = vp.clean_for_tts(raw)
        self.assertNotIn("**", out)
        self.assertNotIn("`", out)
        self.assertNotIn("```", out)
        self.assertIn("第一项", out)
        self.assertIn("链接", out)
        self.assertIn("代码已显示在屏幕上", out)

    def test_strip_wake_prefix(self):
        self.assertEqual(vp.strip_wake_prefix("你好小智，今天天气怎么样"), "今天天气怎么样")
        self.assertEqual(vp.strip_wake_prefix("你好，小智，现在几点了？"), "现在几点了？")
        self.assertEqual(vp.strip_wake_prefix("你好 小智 现在几点"), "现在几点")
        self.assertEqual(vp.strip_wake_prefix("小智小智 现在几点"), "现在几点")
        self.assertEqual(vp.strip_wake_prefix("你好肥鱼"), "")
        self.assertEqual(vp.strip_wake_prefix("今天天气怎么样"), "今天天气怎么样")


if __name__ == "__main__":
    unittest.main()
