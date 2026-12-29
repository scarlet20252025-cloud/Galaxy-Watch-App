#!/usr/bin/env python3
"""Unit tests for the sherpa-onnx ASR wrapper (no model files required).

Run:  python tools/mock-gateway/test_sherpa_asr.py
"""
import os
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import sherpa_asr  # noqa: E402


class NormalizeTranscriptTest(unittest.TestCase):
    def check(self, raw, expected):
        self.assertEqual(sherpa_asr.normalize_transcript(raw), expected)

    def test_deepseek_variants(self):
        for raw in (
            "帮我搜一下deep seek最新消息",
            "帮我搜一下DeepSeek最新消息",
            "帮我搜一下deep sick最新消息。",
            "帮我搜一下deept最新消息。",
            "帮我搜一下deep sea最新消息。",
            "Deepsec最近有什么新消息？",
            "Deep Sick 和维特鲁姆是什么关系？",
            "Deep C 最新消息",
        ):
            got = sherpa_asr.normalize_transcript(raw)
            self.assertIn("DeepSeek", got, raw)
            self.assertNotIn("DeepSeekSeek", got, raw)
        self.check("帮我搜一下deep seek最新消息", "帮我搜一下DeepSeek最新消息")
        self.check("帮我搜一下deept最新消息。", "帮我搜一下DeepSeek最新消息。")

    def test_deepseek_does_not_touch_plain_deep(self):
        self.check("deep learning 是什么", "deep learning 是什么")
        self.check("deep water 是什么意思", "deep water 是什么意思")

    def test_watch_name(self):
        self.check("给小万发一条消息", "给小腕发一条消息")
        self.check("小万，帮我打开勿扰模式", "小腕，帮我打开勿扰模式")
        self.check("小万，我晚点回家", "小腕，我晚点回家")
        self.check("小万同学今天来不来", "小万同学今天来不来")
        self.check("小腕帮我打开手电筒", "小腕帮我打开手电筒")

    def test_proper_nouns(self):
        self.check("韦特罗姆的智能原子的原理是什么？", "维特鲁姆的智能原子的原理是什么？")
        self.check("维特如姆的智囊原子的原理是什么", "维特鲁姆的智能原子的原理是什么")
        self.check("心际拓荒丸什么的，我只看过视频", "星际拓荒玩什么的，我只看过视频")
        self.check("星际拓荒丸什么的", "星际拓荒玩什么的")
        self.check("在说什么猫鸟", "在说什么猫鸟")
        self.check("你是一只猫鸟", "你是一只猫娘")
        self.check("变成猫粮", "变成猫娘")
        self.check("这是猫粮", "这是猫粮")

    def test_watch_commands(self):
        self.check("打开污染模式。", "打开勿扰模式。")
        self.check("打开误扰模式", "打开勿扰模式")
        self.check("打开绘画列表", "打开会话列表")
        self.check("打开混外列表", "打开会话列表")
        self.check("我要新建一个绘画，名字叫项目讨论", "我要新建一个会话，名字叫项目讨论")
        self.check("把定时期设成十分钟", "把定时器设成十分钟")
        self.check("规定时期不得更改", "规定时期不得更改")
        self.check("全小班VS5敌少侠，谁会赢？", "田小班VS无敌少侠，谁会赢？")
        self.check("音量传到最小", "音量传到最小")

    def test_empty_and_unchanged(self):
        self.check("", "")
        self.check(None, "")
        self.check("今天天气怎么样？", "今天天气怎么样？")
        self.check("DeepSeek和维特鲁姆是什么关系？", "DeepSeek和维特鲁姆是什么关系？")


class DetectModelKindTest(unittest.TestCase):
    def test_x_asr_layout(self):
        with tempfile.TemporaryDirectory() as d:
            for name in (
                "encoder-epoch-99-avg-1.int8.onnx",
                "decoder-epoch-99-avg-1.onnx",
                "joiner-epoch-99-avg-1.int8.onnx",
                "tokens.txt",
            ):
                open(os.path.join(d, name), "wb").close()
            self.assertEqual(sherpa_asr.detect_model_kind(d), "x-asr")

    def test_sensevoice_layout(self):
        with tempfile.TemporaryDirectory() as d:
            for name in ("model.int8.onnx", "tokens.txt"):
                open(os.path.join(d, name), "wb").close()
            self.assertEqual(sherpa_asr.detect_model_kind(d), "sensevoice")

    def test_missing_model(self):
        with tempfile.TemporaryDirectory() as d:
            with self.assertRaises(FileNotFoundError):
                sherpa_asr.detect_model_kind(d)

    def test_transducer_needs_decoder(self):
        with tempfile.TemporaryDirectory() as d:
            for name in ("encoder-epoch-99-avg-1.int8.onnx", "joiner-epoch-99-avg-1.int8.onnx", "tokens.txt"):
                open(os.path.join(d, name), "wb").close()
            with self.assertRaises(FileNotFoundError):
                sherpa_asr.detect_model_kind(d)


class RecognizerIntegrationTest(unittest.TestCase):
    """Runs only when sherpa_onnx and a model directory are available."""

    def test_sensevoice_transcribe(self):
        try:
            import sherpa_onnx  # noqa: F401
        except Exception:
            self.skipTest("sherpa_onnx not installed")
        model_dir = os.environ.get("WATCH_ASR_MODEL_DIR", "")
        if not model_dir or not os.path.isdir(model_dir):
            self.skipTest("set WATCH_ASR_MODEL_DIR to a model directory")
        asr = sherpa_asr.SenseVoiceAsr(model_dir, num_threads=2)
        text, engine = asr.transcribe(b"\x00\x00" * 1600)
        self.assertIsInstance(text, str)
        self.assertIn(engine, ("sensevoice", "x-asr"))


if __name__ == "__main__":
    unittest.main(verbosity=2)
