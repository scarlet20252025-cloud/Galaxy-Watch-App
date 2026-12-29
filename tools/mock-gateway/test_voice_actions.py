"""Unit tests for deterministic voice assistant watch actions.

Run: python -m unittest test_voice_actions -v
"""
import unittest

from voice_actions import (
    ACTION_SPECS, ALLOWED_ACTIONS, parse_fast_command, validate_watch_action,
)
from voice_agent import VoiceAgent
from server import phone_follow_up


CTX = {
    "screen": "conversation",
    "session_id": "s1",
    "session_title": "测试会话",
    "workspace": "肥鱼不乐园",
    "pending_approvals": 2,
    "running_sessions": 1,
    "wakeword_enabled": False,
    "battery": 77,
    "sessions": [
        {"id": "s1", "title": "事件推送测试请求", "state": "idle", "working": False},
        {"id": "s2", "title": "RCV变声器工具音源调研", "state": "working", "working": True},
    ],
}


def action(text, ctx=None):
    result = parse_fast_command(text, CTX if ctx is None else ctx)
    if result is None:
        return None
    return result[1]


class VoiceActionsTests(unittest.TestCase):
    def test_navigation(self):
        self.assertEqual(action("打开设置"), {"action": "navigate", "target": "settings"})
        self.assertEqual(action("回到首页"), {"action": "navigate", "target": "home"})
        self.assertEqual(action("打开审批"), {"action": "navigate", "target": "approvals"})
        self.assertEqual(action("返回"), {"action": "navigate", "target": "back"})

    def test_approval_requires_pending(self):
        self.assertEqual(action("允许"), {"action": "approval_allow"})
        self.assertEqual(action("拒绝"), {"action": "approval_deny"})
        none_ctx = dict(CTX, pending_approvals=0)
        reply, act = parse_fast_command("允许", none_ctx)
        self.assertIsNone(act)
        self.assertIn("没有待审批", reply)
        reply, act = parse_fast_command("拒绝", none_ctx)
        self.assertIsNone(act)

    def test_session_lifecycle(self):
        self.assertEqual(action("新建会话"), {"action": "session_new"})
        self.assertEqual(action("停止生成"), {"action": "session_cancel"})
        self.assertEqual(action("打开当前会话"), {"action": "session_current"})
        self.assertEqual(action("打开会话设置"), {"action": "session_settings"})
        self.assertEqual(action("打开会话 事件推送"), {"action": "session_open", "target": "s1"})
        self.assertIsNone(action("打开会话 不存在的名字"))

    def test_workspace_scoped_new_session(self):
        self.assertEqual(
            action("在工作区肥鱼不乐园新建会话"),
            {"action": "session_new", "target": "肥鱼不乐园"},
        )
        self.assertEqual(
            action("在工作区 作业 里新建一个会话"),
            {"action": "session_new", "target": "作业"},
        )

    def test_rename_pin_archive(self):
        self.assertEqual(
            action("把当前会话重命名为测试标题"),
            {"action": "session_rename", "text": "测试标题"},
        )
        self.assertEqual(
            action("重命名当前会话为我的测试"),
            {"action": "session_rename", "text": "我的测试"},
        )
        self.assertEqual(action("置顶当前会话"), {"action": "session_pin"})
        self.assertEqual(action("取消置顶当前会话"), {"action": "session_unpin"})
        self.assertEqual(action("归档当前会话"), {"action": "session_archive"})
        self.assertEqual(action("恢复归档"), {"action": "session_unarchive"})

    def test_effort(self):
        self.assertEqual(
            action("把思考强度调到高"),
            {"action": "session_effort", "target": "high"},
        )
        self.assertEqual(
            action("思考深度设为均衡"),
            {"action": "session_effort", "target": "medium"},
        )
        self.assertEqual(
            action("推理力度改成极致"),
            {"action": "session_effort", "target": "ultra"},
        )
        self.assertEqual(
            action("强度关闭"),
            {"action": "session_effort", "target": "off"},
        )
        self.assertIsNone(action("思考强度调到超高"))

    def test_prompt_and_volume(self):
        self.assertEqual(
            action("跟当前会话说 你好"),
            {"action": "prompt_current", "text": "你好"},
        )
        self.assertEqual(action("音量大一点"), {"action": "volume_up"})
        self.assertEqual(action("音量小一点"), {"action": "volume_down"})
        self.assertEqual(
            action("音量调到50"),
            {"action": "volume_set", "target": "50"},
        )
        self.assertEqual(action("退出"), {"action": "voice_close"})
        self.assertEqual(action("静音"), {"action": "volume_set", "target": "0"})
        self.assertEqual(action("取消静音"), {"action": "volume_set", "target": "50"})
        self.assertEqual(action("关闭声音"), {"action": "volume_set", "target": "0"})

    def test_model_switch(self):
        ctx = dict(CTX, models=[
            {"id": "deepseek-v4.1-flash-1214", "name": "DeepSeek V4.1 Flash", "provider": "aliyun-dfy"},
            {"id": "kimi-k2", "name": "Kimi K2", "provider": "moyuu"},
        ])
        self.assertEqual(
            action("把模型切换到 deepseek-v4.1", ctx),
            {"action": "session_model", "target": "deepseek-v4.1-flash-1214",
             "provider": "aliyun-dfy", "name": "DeepSeek V4.1 Flash"},
        )
        self.assertEqual(
            action("切换模型为 Kimi K2", ctx),
            {"action": "session_model", "target": "kimi-k2",
             "provider": "moyuu", "name": "Kimi K2"},
        )
        reply, act = parse_fast_command("把模型切换到不存在的模型", ctx)
        self.assertIsNone(act)
        self.assertIn("没有找到模型", reply)
        reply, act = parse_fast_command("把模型切换到 Kimi K2", CTX)
        self.assertIsNone(act)
        self.assertIn("模型列表", reply)

    def test_session_search(self):
        self.assertEqual(
            action("搜索会话 天气"),
            {"action": "session_search", "target": "天气"},
        )
        self.assertEqual(
            action("找一下关于手表的会话"),
            {"action": "session_search", "target": "手表"},
        )
        self.assertEqual(
            action("清除搜索"),
            {"action": "session_search", "target": ""},
        )
        self.assertIsNone(action("搜索设置"))
        # Web-search utterances must fall through to the voice agent, not filter sessions.
        self.assertIsNone(action("搜索广州天气"))
        self.assertIsNone(action("帮我搜一下 DeepSeek 最新消息"))
        self.assertIsNone(action("搜索 DeepSeek 最新消息"))

    def test_wakeword(self):
        self.assertEqual(action("开启语音唤醒"), {"action": "wakeword_on"})
        self.assertEqual(action("关闭语音唤醒"), {"action": "wakeword_off"})

    def test_phone_mode_action_registered(self):
        self.assertIn("phone_mode_on", ALLOWED_ACTIONS)
        spec = ACTION_SPECS["phone_mode_on"]
        self.assertEqual(spec["risk"], "low")
        self.assertEqual(spec["category"], "watchagent")
        self.assertFalse(spec["confirm"])
        checked, err = validate_watch_action({"action": "phone_mode_on"}, "进入电话模式")
        self.assertIsNone(err)
        self.assertEqual(checked, {"action": "phone_mode_on"})

    def test_phone_mode_fast_commands(self):
        for text in ("进入电话模式", "打开电话模式", "电话模式", "给小腕打电话",
                     "打电话给小腕", "跟小腕通话", "和小腕通话", "给小腕打个电话",
                     "进入电话模式吧"):
            reply, act = parse_fast_command(text, CTX)
            self.assertEqual(act, {"action": "phone_mode_on"}, text)
            self.assertEqual(reply, "好呀，接通啦。", text)
        for text in ("挂断", "挂断电话", "挂掉", "挂掉电话", "结束通话",
                     "退出电话模式", "不要打了"):
            reply, act = parse_fast_command(text, CTX)
            self.assertEqual(act, {"action": "voice_close"}, text)
            self.assertIn("好呀", reply, text)
            self.assertIn("挂", reply, text)
        # Existing close/exit commands keep their original replies.
        self.assertEqual(parse_fast_command("退出语音", CTX),
                         ("好呀，退出。", {"action": "voice_close"}))
        self.assertEqual(parse_fast_command("退出", CTX),
                         ("好呀，退出。", {"action": "voice_close"}))
        # Non-phone utterances must not be hijacked by the phone-mode patterns.
        self.assertEqual(action("打开音乐"), {"action": "open_app", "target": "音乐"})
        self.assertEqual(action("打开设置"), {"action": "navigate", "target": "settings"})
        for text in ("打电话给小明", "跟朋友通话", "不要说话", "今天天气怎么样"):
            result = parse_fast_command(text, CTX)
            act = result[1] if result else None
            self.assertNotEqual((act or {}).get("action"), "phone_mode_on", text)
            self.assertNotEqual((act or {}).get("action"), "voice_close", text)

    def test_phone_follow_up_forcing(self):
        self.assertTrue(phone_follow_up(False, True))
        self.assertTrue(phone_follow_up(True, True))
        self.assertTrue(phone_follow_up(False, 1))
        self.assertFalse(phone_follow_up(False, False))
        self.assertFalse(phone_follow_up(False, 0))
        self.assertTrue(phone_follow_up(True, False))

    def test_agent_fast_path_without_llm(self):
        # A fast command must succeed even with a bogus/empty API key: no LLM call.
        agent = VoiceAgent(api_key="bogus-key-for-fast-path")
        answer, follow_up, act = agent.reply_with_action("把思考强度调到高", "", CTX)
        self.assertEqual(act, {"action": "session_effort", "target": "high"})
        self.assertFalse(follow_up)
        self.assertIn("思考强度", answer)


if __name__ == "__main__":
    unittest.main()
