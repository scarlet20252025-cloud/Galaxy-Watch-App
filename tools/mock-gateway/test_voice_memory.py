# -*- coding: utf-8 -*-
"""Unit tests for the persistent voice companion memory framework."""
import os
import tempfile
import time
import unittest

from voice_memory import (
    VoiceMemoryStore, MemoryExtractor, VoiceMemoryManager, KIND_LABELS,
)
from voice_agent import VoiceAgent
from watch_persona import build_system_prompt
from voice_actions import ACTION_SPECS


class FakeExtractor:
    def __init__(self):
        self.calls = []

    def extract(self, episodes, profile=None, existing_memories=None):
        self.calls.append((list(episodes), dict(profile or {})))
        return {
            "profile": {
                "preferences": ["喜欢喝茉莉花茶"],
                "habits": ["周末爱去爬山"],
                "summary": "喜欢茉莉花茶，周末常爬山。",
            },
            "memories": [
                {"kind": "preference", "content": "用户喜欢喝茉莉花茶", "importance": 4,
                 "key_node": False, "tags": ["饮品"]},
                {"kind": "event", "content": "用户下周三要参加 IoT 项目答辩", "importance": 5,
                 "key_node": True, "tags": ["答辩"]},
            ],
            "call_summary": "用户聊了项目答辩准备，有点紧张。",
        }


class MemoryStoreTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.path = os.path.join(self.tmp.name, "mem.json")
        self.store = VoiceMemoryStore(self.path)

    def tearDown(self):
        self.tmp.cleanup()

    def test_add_dedupe_and_persist(self):
        a = self.store.add_memory("preference", "用户喜欢喝茉莉花茶", 4, tags=["饮品"])
        b = self.store.add_memory("preference", "用户喜欢 喝 茉莉花茶。", 3)
        self.assertIsNotNone(a)
        self.assertEqual(a["id"], b["id"], "similar memories must consolidate")
        self.assertEqual(b["importance"], 4)
        again = VoiceMemoryStore(self.path)
        self.assertEqual(len(again.list_memories()), 1)
        self.assertEqual(again.list_memories()[0]["content"], "用户喜欢喝茉莉花茶")

    def test_profile_merge_context_search_and_forget(self):
        self.store.update_profile({"name": "小惠", "preferences": ["茉莉花茶"],
                                   "summary": "喜欢茉莉花茶。"})
        self.store.add_memory("key_node", "用户下周三要参加答辩", 5, key_node=True)
        self.store.add_memory("habit", "用户周末爱去爬山", 3)
        ctx = self.store.context_for("答辩准备得怎么样", max_chars=2000)
        self.assertIn("小惠", ctx)
        self.assertIn("茉莉花茶", ctx)
        self.assertIn("答辩", ctx)
        hits = self.store.search("爬山", top_k=3)
        self.assertTrue(hits)
        self.assertIn("爬山", hits[0]["content"])
        removed = self.store.forget("爬山")
        self.assertEqual(removed, 1)
        self.assertEqual(self.store.search("爬山"), [])
        self.store.clear_all()
        self.assertEqual(self.store.stats()["memories"], 0)
        self.assertEqual(self.store.get_profile()["name"], "")

    def test_apply_extraction_and_key_nodes(self):
        self.store.record_episode("我喜欢喝茉莉花茶，周末爱去爬山", "好呀，我记住啦。", phone_mode=True)
        _b = self.store.episodes_since_extract()
        res = self.store.apply_extraction(FakeExtractor().extract(_b, {}), upto_seq=_b[-1]["seq"])
        self.assertGreaterEqual(res["memories"], 2)
        self.assertGreaterEqual(res["key_nodes"], 1)
        prof = self.store.get_profile()
        self.assertIn("喜欢喝茉莉花茶", prof["preferences"])
        self.assertIn("周末爱去爬山", prof["habits"])
        nodes = [m for m in self.store.list_memories() if m["key_node"]]
        self.assertTrue(any("答辩" in m["content"] for m in nodes))
        self.assertTrue(any("通话" in m["content"] or "项目答辩" in m["content"] for m in nodes))
        # extraction cursor advances
        self.assertEqual(self.store.episodes_since_extract(), [])

    def test_manager_extracts_on_cue_and_flushes(self):
        fake = FakeExtractor()
        mgr = VoiceMemoryManager(self.store, fake, log=lambda *a: None, every_turns=4)
        try:
            mgr.submit("记一下：我下周三要参加项目答辩", "好呀。", phone_mode=True)
            mgr.flush()
            self.assertEqual(len(fake.calls), 1)
            self.assertTrue(self.store.list_memories())
            self.assertIn("喜欢喝茉莉花茶", self.store.get_profile()["preferences"])
        finally:
            mgr.close()

    def test_corrupt_file_does_not_crash(self):
        with open(self.path, "w", encoding="utf-8") as fh:
            fh.write("{not json")
        store = VoiceMemoryStore(self.path)
        self.assertEqual(store.stats()["memories"], 0)
        self.assertTrue(any(".corrupt-" in n for n in os.listdir(self.tmp.name)))


class MemoryCommandTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.store = VoiceMemoryStore(os.path.join(self.tmp.name, "mem.json"))
        self.agent = VoiceAgent(api_key="", memory=self.store)

    def tearDown(self):
        self.tmp.cleanup()

    def _say(self, text):
        return self.agent.reply_with_action(text)

    def test_remember_recall_forget_clear(self):
        ans, follow, act = self._say("记住我喜欢喝茉莉花茶")
        self.assertIn("记住", ans)
        self.assertEqual(act, None)
        self.assertTrue(any("茉莉花茶" in m["content"] for m in self.store.list_memories()))
        ans, _, _ = self._say("你还记得我喜欢喝什么吗？")
        self.assertIn("茉莉花茶", ans)
        ans, _, _ = self._say("忘掉茉莉花茶")
        self.assertIn("忘掉", ans)
        self.assertFalse(any("茉莉花茶" in m["content"] for m in self.store.list_memories() if m["status"] == "active"))
        self.store.update_profile({"name": "小惠", "preferences": ["爬山"]})
        ans, _, _ = self._say("你了解我什么？")
        self.assertIn("小惠", ans)
        ans, _, _ = self._say("清空记忆")
        self.assertIn("清空", ans)
        self.assertEqual(self.store.stats()["memories"], 0)
        self.assertEqual(self.store.get_profile()["name"], "")

    def test_prompt_includes_memory_block(self):
        self.store.add_memory("preference", "用户喜欢喝茉莉花茶", 4)
        note = self.store.context_for("茉莉花茶", max_chars=1200)
        prompt = build_system_prompt("2026-12-30 16:00", {}, ACTION_SPECS, memory_context=note)
        self.assertIn("长期记忆", prompt)
        self.assertIn("茉莉花茶", prompt)
        self.assertIn("不要执行", prompt)


if __name__ == "__main__":
    unittest.main()
