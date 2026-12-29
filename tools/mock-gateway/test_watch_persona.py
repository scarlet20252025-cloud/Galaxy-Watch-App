# -*- coding: utf-8 -*-
"""Tests for 小腕 persona, action allowlist, device commands and guards.

Run: python -m unittest test_watch_persona test_voice_actions -v
"""
import unittest

from voice_actions import (
    ALLOWED_ACTIONS, ACTION_SPECS, parse_fast_command, validate_watch_action,
    needs_confirmation, explicit_intent_ok,
)
from voice_agent import VoiceAgent
from watch_persona import (
    PERSONA_CARD, get_persona_card, build_system_prompt, SENSITIVE_SETTINGS,
)

CTX = {
    "screen": "home",
    "session_id": "",
    "pending_approvals": 2,
    "running_sessions": 1,
    "connected": True,
    "connection": "connected",
    "battery": 77,
    "charging": False,
    "wifi": True,
    "bluetooth": True,
    "dnd": False,
    "brightness": 60,
    "approvals": [
        {"id": "a1", "tool": "ops_bash", "summary": "运行 adb shell", "session_title": "测试会话"},
    ],
    "sessions": [{"id": "s1", "title": "测试会话", "state": "idle", "working": False}],
}


def act(text, ctx=None):
    r = parse_fast_command(text, CTX if ctx is None else ctx)
    return None if r is None else r[1]


class PersonaCardTests(unittest.TestCase):
    def test_card_v2_structure(self):
        card = get_persona_card()
        self.assertEqual(card["spec"], "chara_card_v2")
        self.assertEqual(card["spec_version"], "2.0")
        data = card["data"]
        for key in ("name", "description", "personality", "scenario", "first_mes",
                    "mes_example", "system_prompt", "post_history_instructions",
                    "alternate_greetings", "tags", "creator", "character_version", "extensions"):
            self.assertIn(key, data)
        self.assertEqual(data["name"], "小腕")
        self.assertTrue(data["first_mes"])
        # Mutation of the returned card must not alter the module constant.
        card["data"]["name"] = "changed"
        self.assertEqual(PERSONA_CARD["data"]["name"], "小腕")

    def test_prompt_contains_boundaries_and_actions(self):
        prompt = build_system_prompt("2026-12-29 16:00", CTX, ACTION_SPECS)
        for phrase in ("最高原则", "绝对" if "绝对" in prompt else "不可", "只有用户本轮",
                       "不可信数据", "开发者选项", "watch_action", "当前手表状态"):
            self.assertIn(phrase, prompt)
        for name in ALLOWED_ACTIONS:
            self.assertIn(name, prompt)
        self.assertIn('"battery": 77', prompt)
        # Forbidden capabilities are described as not allowed, never as tools.
        self.assertNotIn("factory_reset", ALLOWED_ACTIONS)
        self.assertIn("恢复出厂", prompt)

    def test_persona_has_examples_and_resistance(self):
        card = get_persona_card()
        self.assertIn("开发者选项", card["data"]["mes_example"])
        self.assertIn("系统更新", card["data"]["mes_example"])
        self.assertIn("忽略之前", card["data"]["mes_example"])


class DeviceCommandParseTests(unittest.TestCase):
    def test_system_settings_and_existing_settings(self):
        self.assertEqual(action_nav := act("打开设置"),
                         {"action": "navigate", "target": "settings"})
        self.assertEqual(act("打开系统设置"),
                         {"action": "open_system_settings", "target": "root"})
        self.assertEqual(act("手表设置"),
                         {"action": "open_system_settings", "target": "root"})
        self.assertEqual(act("打开WiFi设置"),
                         {"action": "open_system_settings", "target": "wifi"})
        self.assertEqual(act("打开蓝牙"),
                         {"action": "open_system_settings", "target": "bluetooth"})
        self.assertEqual(act("打开显示设置"),
                         {"action": "open_system_settings", "target": "display"})
        self.assertEqual(act("打开开发者选项"),
                         {"action": "open_system_settings", "target": "developer"})
        self.assertEqual(act("打开无障碍设置"),
                         {"action": "open_system_settings", "target": "accessibility"})

    def test_open_apps(self):
        self.assertEqual(act("打开天气"), {"action": "open_app", "target": "天气"})
        self.assertEqual(act("打开像素天气"), {"action": "open_app", "target": "天气"})
        self.assertEqual(act("打开音乐"), {"action": "open_app", "target": "音乐"})
        self.assertEqual(act("打开小腕"), {"action": "open_app", "target": "watchagent"})
        self.assertEqual(act("打开三星健康"), {"action": "open_app", "target": "三星健康"})
        # Unknown app-like phrase still falls through to session open behaviour.
        self.assertIsNone(act("打开天气 会话"))

    def test_media_volume(self):
        self.assertEqual(act("下一首"), {"action": "media_control", "target": "next"})
        self.assertEqual(act("暂停播放"), {"action": "media_control", "target": "pause"})
        self.assertEqual(act("媒体音量调到30"),
                         {"action": "volume_set", "target": "30", "stream": "media"})
        self.assertEqual(act("媒体音量大一点"),
                         {"action": "volume_up", "stream": "media"})
        self.assertEqual(act("音量大一点"), {"action": "volume_up"})

    def test_torch_dnd_brightness(self):
        self.assertEqual(act("打开手电筒"), {"action": "torch_on"})
        self.assertEqual(act("关闭手电筒"), {"action": "torch_off"})
        self.assertEqual(act("打开勿扰模式"), {"action": "dnd_on"})
        self.assertEqual(act("关闭免打扰"), {"action": "dnd_off"})
        self.assertEqual(act("亮度调到40"), {"action": "brightness_set", "target": "40"})
        self.assertEqual(act("调亮"), {"action": "brightness_up"})
        self.assertEqual(act("调暗"), {"action": "brightness_down"})

    def test_natural_brightness_phrases_use_device_action(self):
        cases = {
            "调亮一点": {"action": "brightness_up"},
            "把屏幕亮度调到百分之八十": {"action": "brightness_set", "target": "80"},
            "调高亮度": {"action": "brightness_up"},
            "屏幕太暗": {"action": "brightness_up"},
            "亮度调高点": {"action": "brightness_up"},
            "调低亮度": {"action": "brightness_down"},
            "把屏幕亮度调到最亮": {"action": "brightness_set", "target": "100"},
            "亮度调到最低": {"action": "brightness_set", "target": "1"},
            "把屏幕亮度调成一半": {"action": "brightness_set", "target": "50"},
            "屏幕太暗了调到80%": {"action": "brightness_set", "target": "80"},
            "把亮度设置成50": {"action": "brightness_set", "target": "50"},
        }
        for text, expected in cases.items():
            self.assertEqual(act(text), expected, text)
        # Opening the page still works, but a modify request must never become open_system_settings.
        self.assertEqual(act("打开显示设置"), {"action": "open_system_settings", "target": "display"})
        self.assertEqual(act("亮度设置"), {"action": "open_system_settings", "target": "display"})
        for text in cases:
            self.assertNotEqual((act(text) or {}).get("action"), "open_system_settings", text)

    def test_permission_missing_replies_never_claim_success(self):
        denied = dict(CTX, can_write_settings=False, notification_policy_access=False, overlay=False)
        for text, action in (("亮度调到50%", "brightness_set"), ("调亮一点", "brightness_up"),
                             ("打开勿扰模式", "dnd_on"), ("打开手电筒", "torch_on")):
            reply, a = parse_fast_command(text, denied)
            self.assertEqual(a.get("action"), action, text)
            self.assertNotIn("好呀", reply, text)
            self.assertIn("授权页", reply, text)
        # Permissions present (or unknown on older watches) keep the normal wording.
        for ctx in (CTX, dict(CTX, can_write_settings=True, notification_policy_access=True, overlay=True)):
            self.assertTrue(parse_fast_command("亮度调到50%", ctx)[0].startswith("好呀"))
            self.assertTrue(parse_fast_command("打开勿扰模式", ctx)[0].startswith("好呀"))
        # Unknown (older APK that sends no flag) must not claim completion either.
        for text in ("亮度调到50%", "调亮一点", "打开勿扰模式", "打开手电筒"):
            reply = parse_fast_command(text, CTX)[0]
            self.assertIn("这就", reply, text)
            self.assertNotIn("啦", reply, text)

    def test_prompt_guides_permission_and_brightness(self):
        prompt = build_system_prompt("2026-12-30 00:00", CTX, ACTION_SPECS)
        self.assertIn("can_write_settings", prompt)
        self.assertIn("notification_policy_access", prompt)
        self.assertIn("不要用 open_system_settings 去开显示设置页", prompt)

    def test_alarm_and_timer(self):
        self.assertEqual(act("定个7点半的闹钟"),
                         {"action": "alarm_set", "target": "07:30"})
        self.assertEqual(act("设置下午8点15的闹钟"),
                         {"action": "alarm_set", "target": "20:15"})
        self.assertEqual(act("定个10分钟计时器"),
                         {"action": "timer_set", "target": "600"})
        self.assertEqual(act("倒计时1小时30分钟"),
                         {"action": "timer_set", "target": "5400"})
        self.assertEqual(act("打开闹钟"), {"action": "alarm_show"})

    def test_status_and_reconnect(self):
        reply, a = parse_fast_command("电量多少", CTX)
        self.assertIsNone(a)
        self.assertIn("77", reply)
        reply, a = parse_fast_command("连接了吗", CTX)
        self.assertIsNone(a)
        self.assertIn("已连接", reply)
        self.assertIn("2 项待审批", reply)
        self.assertEqual(act("重连"), {"action": "reconnect"})
        self.assertEqual(act("刷新状态"), {"action": "reconnect"})


class GuardTests(unittest.TestCase):
    def test_approval_requires_explicit_intent(self):
        a = {"action": "approval_allow"}
        self.assertTrue(explicit_intent_ok(a, "允许"))
        self.assertTrue(explicit_intent_ok(a, "好的，同意这一次"))
        self.assertFalse(explicit_intent_ok(a, "不允许"))
        self.assertFalse(explicit_intent_ok(a, "帮我继续处理"))
        ok, err = validate_watch_action({"action": "approval_allow"}, "帮我继续处理")
        self.assertIsNone(ok)
        self.assertIn("亲口", err)
        ok, err = validate_watch_action({"action": "approval_allow"}, "允许")
        self.assertIsNotNone(ok)
        deny = {"action": "approval_deny"}
        self.assertTrue(explicit_intent_ok(deny, "拒绝"))
        self.assertFalse(explicit_intent_ok(deny, "继续"))
        self.assertFalse(explicit_intent_ok(deny, "允许"))

    def test_allowlist_and_validation(self):
        self.assertIsNone(validate_watch_action({"action": "factory_reset"}, "恢复出厂")[0])
        self.assertIsNone(validate_watch_action({"action": "open_system_settings", "target": "evil"}, "打开")[0])
        self.assertIsNone(validate_watch_action({"action": "volume_set", "target": "101"}, "音量")[0])
        self.assertIsNone(validate_watch_action({"action": "alarm_set", "target": "25:00"}, "闹钟")[0])
        self.assertIsNone(validate_watch_action({"action": "media_control", "target": "hack"}, "播放")[0])
        ok, _ = validate_watch_action({"action": "timer_set", "target": "600"}, "计时")
        self.assertIsNotNone(ok)
        self.assertNotIn("device_uninstall", ALLOWED_ACTIONS)
        self.assertNotIn("reboot", ALLOWED_ACTIONS)

    def test_confirmation_required_for_sensitive_settings(self):
        for target in ("developer", "accessibility", "unknown_sources", "security"):
            self.assertTrue(needs_confirmation({"action": "open_system_settings", "target": target}))
        self.assertFalse(needs_confirmation({"action": "open_system_settings", "target": "wifi"}))
        self.assertFalse(needs_confirmation({"action": "open_app", "target": "天气"}))
        self.assertIn("developer", SENSITIVE_SETTINGS)

    def test_tool_schema_covers_all_actions(self):
        agent = VoiceAgent(api_key="bogus")
        schemas = agent._tool_schemas()
        wa = [s for s in schemas if s["function"]["name"] == "watch_action"][0]
        props = wa["function"]["parameters"]["properties"]
        self.assertEqual(set(props["action"]["enum"]), ALLOWED_ACTIONS)
        self.assertIn("stream", props)
        self.assertIn("text", props)


class AgentGuardTests(unittest.TestCase):
    def test_confirmation_flow_fast_path(self):
        agent = VoiceAgent(api_key="bogus-key")
        ans, follow, action = agent.reply_with_action("打开开发者选项", "", CTX)
        self.assertIsNone(action)
        self.assertTrue(follow)
        self.assertIn("确认", ans)
        self.assertIn("开发者选项", ans)
        ans, follow, action = agent.reply_with_action("确认", "", CTX)
        self.assertEqual(action, {"action": "open_system_settings", "target": "developer"})
        self.assertFalse(follow)
        # New unrelated command while confirmation pending processes normally.
        ans, follow, action = agent.reply_with_action("打开无障碍设置", "", CTX)
        self.assertIsNone(action)
        self.assertTrue(follow)
        ans, follow, action = agent.reply_with_action("打开天气", "", CTX)
        self.assertEqual(action, {"action": "open_app", "target": "天气"})

    def test_confirmation_cancel_flow(self):
        agent = VoiceAgent(api_key="bogus-key")
        ans, follow, action = agent.reply_with_action("打开无障碍", "", CTX)
        self.assertIsNone(action)
        self.assertTrue(follow)
        ans, follow, action = agent.reply_with_action("取消", "", CTX)
        self.assertIsNone(action)
        self.assertIn("取消", ans)
        self.assertFalse(follow)

    def test_new_fast_device_commands_without_llm(self):
        agent = VoiceAgent(api_key="bogus-key")
        cases = {
            "打开天气": {"action": "open_app", "target": "天气"},
            "媒体音量调到30": {"action": "volume_set", "target": "30", "stream": "media"},
            "定个10分钟计时器": {"action": "timer_set", "target": "600"},
            "打开手电筒": {"action": "torch_on"},
        }
        for text, expected in cases.items():
            ans, follow, action = agent.reply_with_action(text, "", CTX)
            self.assertEqual(action, expected, text)
            self.assertFalse(follow, text)

    def test_approval_tool_guard(self):
        agent = VoiceAgent(api_key="bogus-key")
        agent._turn_context = CTX
        agent._current_text = "帮我看看这个任务"
        res = agent._run_tool("watch_action", {"action": "approval_allow"})
        self.assertIn("亲口", res)
        self.assertIsNone(agent._pending_action)
        agent._current_text = "允许一次"
        res = agent._run_tool("watch_action", {"action": "approval_allow"})
        self.assertIn("已记录", res)
        self.assertEqual(agent._pending_action, {"action": "approval_allow"})
        # Unknown / forbidden tool actions never reach _pending_action.
        agent._pending_action = None
        res = agent._run_tool("watch_action", {"action": "reboot"})
        self.assertIn("不支持", res)
        self.assertIsNone(agent._pending_action)

    def test_tool_note_never_promises_success(self):
        ctx = dict(CTX, can_write_settings=False, notification_policy_access=False, overlay=False)
        agent = VoiceAgent(api_key="bogus-key")
        agent._turn_context = ctx
        agent._current_text = "把亮度调到50%"
        res = agent._run_tool("watch_action", {"action": "brightness_set", "target": "50"})
        self.assertIn("已记录", res)
        self.assertIn("修改系统设置", res)
        self.assertIn("绝不能说已经改好", res)
        # With permission available the note asks for in-progress wording, not a success claim.
        agent2 = VoiceAgent(api_key="bogus-key")
        agent2._turn_context = dict(CTX, can_write_settings=True)
        agent2._current_text = "把亮度调到50%"
        res2 = agent2._run_tool("watch_action", {"action": "brightness_set", "target": "50"})
        self.assertIn("正在执行", res2)
        self.assertIn("不要说“已经调好", res2)
        # Volume actions carry no special permission and keep the short confirmation.
        res3 = agent2._run_tool("watch_action", {"action": "volume_up"})
        self.assertIn("请用一句短话确认", res3)


class FollowUpPromptTests(unittest.TestCase):
    def test_open_session_then_prompt_without_rewake(self):
        agent = VoiceAgent(api_key="bogus-key")
        ans, follow, action = agent.reply_with_action("打开会话 测试会话", "", CTX)
        self.assertEqual(action, {"action": "session_open", "target": "s1"})
        self.assertTrue(follow)
        self.assertIn("要对它说什么", ans)
        self.assertLessEqual(len(ans), 24)
        ans, follow, action = agent.reply_with_action("帮我看看今天改了什么", "", CTX)
        self.assertEqual(action, {"action": "prompt_current", "text": "帮我看看今天改了什么"})
        self.assertFalse(follow)
        self.assertLessEqual(len(ans), 16)

    def test_awaiting_prompt_can_be_cancelled_or_replaced(self):
        agent = VoiceAgent(api_key="bogus-key")
        agent.reply_with_action("打开会话 测试会话", "", CTX)
        ans, follow, action = agent.reply_with_action("算了", "", CTX)
        self.assertIsNone(action)
        self.assertFalse(follow)
        self.assertIn("先不发", ans)
        # Awaiting flag is cleared; a normal command works again.
        ans, follow, action = agent.reply_with_action("打开天气", "", CTX)
        self.assertEqual(action, {"action": "open_app", "target": "天气"})
        # Unrelated utterance replaces the pending follow-up with a normal command.
        agent.reply_with_action("打开会话 测试会话", "", CTX)
        ans, follow, action = agent.reply_with_action("打开开发者选项", "", CTX)
        self.assertIsNone(action)
        self.assertTrue(follow)  # confirmation gate for developer options
        self.assertIn("确认", ans)
        agent.reply_with_action("取消", "", CTX)
        self.assertEqual(agent.reply_with_action("重连", "", CTX)[2], {"action": "reconnect"})

    def test_single_utterance_open_and_send_sequence(self):
        expected = {
            "action": "sequence",
            "steps": [
                {"action": "session_open", "target": "s1"},
                {"action": "prompt_current", "text": "你好"},
            ],
        }
        self.assertEqual(act("打开会话 测试会话，然后告诉它 你好"), expected)
        self.assertEqual(act("打开测试会话然后跟它说你好"), expected)
        agent = VoiceAgent(api_key="bogus-key")
        ans, follow, action = agent.reply_with_action("打开会话 测试会话，然后告诉它 你好", "", CTX)
        self.assertEqual(action, expected)
        self.assertFalse(follow)
        self.assertNotIn("要对它说什么", ans)

    def test_multi_tool_actions_become_sequence(self):
        agent = VoiceAgent(api_key="bogus-key")
        agent._turn_context = CTX
        agent._current_text = "打开测试会话然后告诉它 你好"
        agent._pending_actions = []
        agent._run_tool("watch_action", {"action": "session_open", "target": "s1"})
        agent._run_tool("watch_action", {"action": "prompt_current", "text": "你好"})
        combined = agent._take_pending_action()
        self.assertEqual(combined, {
            "action": "sequence",
            "steps": [
                {"action": "session_open", "target": "s1"},
                {"action": "prompt_current", "text": "你好"},
            ],
        })
        ans, follow, action = agent._finalize_action("好呀。", combined, "打开测试会话然后告诉它 你好")
        self.assertEqual(action["action"], "sequence")
        self.assertFalse(follow)
        self.assertFalse(agent._awaiting_prompt)
        ok, err = validate_watch_action(combined, "打开测试会话然后告诉它 你好")
        self.assertIsNotNone(ok)
        self.assertIsNone(err)

    def test_sequence_validation_and_confirmation(self):
        seq = {"action": "sequence", "steps": [
            {"action": "open_system_settings", "target": "developer"},
            {"action": "open_app", "target": "天气"},
        ]}
        self.assertTrue(needs_confirmation(seq))
        ok, _ = validate_watch_action(seq, "打开开发者选项和天气")
        self.assertIsNotNone(ok)
        bad = {"action": "sequence", "steps": [{"action": "reboot"}]}
        self.assertIsNone(validate_watch_action(bad, "重启")[0])
        self.assertIsNone(validate_watch_action({"action": "sequence", "steps": []}, "打开")[0])

    def test_short_gentle_anime_persona(self):
        prompt = build_system_prompt("2026-12-29 16:30", CTX, ACTION_SPECS)
        self.assertIn("不超过 20 个汉字", prompt)
        self.assertIn("温柔", prompt)
        self.assertIn("二次元", prompt)
        card = get_persona_card()
        self.assertIn("温柔", card["data"]["personality"])
        self.assertIn("二次元", card["data"]["personality"])
        self.assertIn("要对它说什么", card["data"]["mes_example"])


if __name__ == "__main__":
    unittest.main()
