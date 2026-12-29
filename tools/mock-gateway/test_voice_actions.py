"""Unit tests for deterministic voice assistant watch actions.

Run: python -m unittest test_voice_actions -v
"""
import unittest

from voice_actions import (
    ACTION_SPECS, ALLOWED_ACTIONS, VOLUME_STREAMS, parse_fast_command,
    validate_watch_action, _clean_session_query, _find_sessions,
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
        self.assertEqual(action("音量最大"), {"action": "volume_set", "target": "100"})
        self.assertEqual(action("音量最小"), {"action": "volume_set", "target": "0"})
        self.assertEqual(action("音量调到一半"), {"action": "volume_set", "target": "50"})
        self.assertEqual(action("音量调到百分之五十"), {"action": "volume_set", "target": "50"})

    def test_per_stream_volume_set(self):
        cases = {
            "语音助手音量调到25": ("25", "assistant"),
            "助手音量调到50": ("50", "assistant"),
            "小腕音量调到50": ("50", "assistant"),
            "播报音量调到25": ("25", "assistant"),
            "TTS音量调到25": ("25", "assistant"),
            "媒体音量调到25": ("25", "media"),
            "音乐音量调到50": ("50", "media"),
            "播放音量调到25": ("25", "media"),
            "系统音量调到25": ("25", "system"),
            "提示音调到50": ("50", "system"),
            "按键音调到25": ("25", "system"),
            "铃声音量调到25": ("25", "ring"),
            "来电铃声调到50": ("50", "ring"),
            "通知音量调到25": ("25", "notification"),
            "闹钟音量调到25": ("25", "alarm"),
            "设置闹钟音量调到50": ("50", "alarm"),
            "通话音量调到25": ("25", "voice_call"),
            "电话音量调到50": ("50", "voice_call"),
        }
        for text, (target, stream) in cases.items():
            self.assertEqual(
                action(text),
                {"action": "volume_set", "target": target, "stream": stream},
                text,
            )

    def test_channel_volume_direction_and_absolute_values(self):
        cases = {
            "系统音量大一点": {"action": "volume_up", "stream": "system"},
            "系统音量小一点": {"action": "volume_down", "stream": "system"},
            "语音助手音量小一点": {"action": "volume_down", "stream": "assistant"},
            "语音助手音量大一点": {"action": "volume_up", "stream": "assistant"},
            "媒体音量大一点": {"action": "volume_up", "stream": "media"},
            "音乐音量大": {"action": "volume_up", "stream": "media"},
            "媒体音量小": {"action": "volume_down", "stream": "media"},
            "把媒体音量静音": {"action": "volume_set", "target": "0", "stream": "media"},
            "媒体音量静音": {"action": "volume_set", "target": "0", "stream": "media"},
            "关闭媒体声音": {"action": "volume_set", "target": "0", "stream": "media"},
            "取消媒体静音": {"action": "volume_set", "target": "50", "stream": "media"},
            "媒体音量调到百分之20": {"action": "volume_set", "target": "20", "stream": "media"},
            "媒体音量调到百分之五十": {"action": "volume_set", "target": "50", "stream": "media"},
            "媒体音量最大": {"action": "volume_set", "target": "100", "stream": "media"},
            "系统音量最小": {"action": "volume_set", "target": "0", "stream": "system"},
            "铃声音量一半": {"action": "volume_set", "target": "50", "stream": "ring"},
            "通知音量静音": {"action": "volume_set", "target": "0", "stream": "notification"},
            "通话音量小一点": {"action": "volume_down", "stream": "voice_call"},
            "把系统音量调到50%": {"action": "volume_set", "target": "50", "stream": "system"},
            "系统音量调到50格": {"action": "volume_set", "target": "50", "stream": "system"},
        }
        for text, expected in cases.items():
            self.assertEqual(action(text), expected, text)
        reply, act = parse_fast_command("系统音量调到25", CTX)
        self.assertEqual(act, {"action": "volume_set", "target": "25", "stream": "system"})
        self.assertEqual(reply, "好呀，系统音量调到百分之25。")
        reply, act = parse_fast_command("语音助手音量小一点", CTX)
        self.assertEqual(act, {"action": "volume_down", "stream": "assistant"})
        self.assertEqual(reply, "好呀，语音助手音量调小啦。")
        reply, act = parse_fast_command("把媒体音量静音", CTX)
        self.assertEqual(act, {"action": "volume_set", "target": "0", "stream": "media"})
        self.assertEqual(reply, "好呀，媒体音量已静音。")

    def test_assistant_speech_volume_phrases(self):
        up_phrases = (
            "说话大声一点", "说大声点", "你说话大声一点", "大声说话", "说话大点声",
            "你声音大一点", "声音大点", "说话声音大一点", "把声音调大",
        )
        for text in up_phrases:
            self.assertEqual(
                action(text), {"action": "volume_up", "stream": "assistant"}, text)
        down_phrases = (
            "说话小声一点", "说小声点", "你说话小声一点", "说话小声一点", "小声说话",
            "你声音小一点", "声音小点", "说话声音小一点", "把声音调小",
        )
        for text in down_phrases:
            self.assertEqual(
                action(text), {"action": "volume_down", "stream": "assistant"}, text)
        reply, act = parse_fast_command("说话大声一点", CTX)
        self.assertEqual(act, {"action": "volume_up", "stream": "assistant"})
        self.assertEqual(reply, "好呀，语音助手音量调大啦。")
        # Generic "音量" phrases keep their legacy payload (watch defaults to assistant).
        self.assertEqual(action("音量大一点"), {"action": "volume_up"})
        self.assertEqual(action("音量小一点"), {"action": "volume_down"})

    def test_volume_stream_validation(self):
        for stream in VOLUME_STREAMS:
            for name in ("volume_up", "volume_down"):
                checked, err = validate_watch_action({"action": name, "stream": stream})
                self.assertIsNone(err, (name, stream))
                self.assertEqual(checked, {"action": name, "stream": stream})
            checked, err = validate_watch_action(
                {"action": "volume_set", "target": "50", "stream": stream})
            self.assertIsNone(err, stream)
            self.assertEqual(
                checked, {"action": "volume_set", "target": "50", "stream": stream})
        for name in ("volume_up", "volume_down", "volume_set"):
            payload = {"action": name, "stream": "bogus"}
            if name == "volume_set":
                payload["target"] = "50"
            checked, err = validate_watch_action(payload)
            self.assertIsNone(checked, name)
            self.assertEqual(
                err,
                "音量通道只能是 assistant、media、system、ring、notification、alarm 或 voice_call。",
            )
        checked, err = validate_watch_action({"action": "volume_up", "stream": " Media "})
        self.assertIsNone(err)
        self.assertEqual(checked, {"action": "volume_up", "stream": "media"})
        checked, err = validate_watch_action(
            {"action": "volume_set", "target": "50", "stream": ""})
        self.assertIsNone(err)
        self.assertEqual(checked, {"action": "volume_set", "target": "50"})
        # target range validation still applies to volume_set.
        checked, err = validate_watch_action(
            {"action": "volume_set", "target": "101", "stream": "media"})
        self.assertIsNone(checked)
        self.assertIn("0 到 100", err)

    def test_volume_commands_do_not_steal_other_commands(self):
        self.assertEqual(action("打开系统设置"),
                         {"action": "open_system_settings", "target": "root"})
        self.assertEqual(action("声音设置"),
                         {"action": "open_system_settings", "target": "sound"})
        self.assertEqual(action("打开系统设置里的声音"),
                         {"action": "open_system_settings", "target": "sound"})
        self.assertIsNone(action("语音助手音量"))
        self.assertEqual(action("播放音乐"), {"action": "media_control", "target": "play"})
        self.assertEqual(action("打开音乐"), {"action": "open_app", "target": "音乐"})
        self.assertEqual(action("定个7点半的闹钟"),
                         {"action": "alarm_set", "target": "07:30"})
        self.assertEqual(action("打开闹钟"), {"action": "alarm_show"})
        self.assertEqual(action("跟当前会话说 音量调到50"),
                         {"action": "prompt_current", "text": "音量调到50"})
        # Session sends whose body mentions 音量 must not become device volume commands.
        self.assertEqual(action("跟他说 音量调到50"),
                         {"action": "prompt_current", "text": "音量调到50"})
        self.assertEqual(action("打开会话 测试会话，告诉它 音量调到50"), {
            "action": "sequence",
            "steps": [
                {"action": "session_open", "target": "s1"},
                {"action": "prompt_current", "text": "音量调到50"},
            ],
        })
        self.assertEqual(action("把当前会话重命名为系统音量50"),
                         {"action": "session_rename", "text": "系统音量50"})
        self.assertIsNone(action("怎么把音量调大"))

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
        # Older watch builds send no directory: keep filtering the list page.
        legacy = dict(CTX, sessions=[])
        self.assertEqual(
            action("搜索会话 天气", legacy),
            {"action": "session_search", "target": "天气"},
        )
        self.assertEqual(
            action("找一下关于手表的会话", legacy),
            {"action": "session_search", "target": "手表"},
        )
        self.assertEqual(
            action("清除搜索", legacy),
            {"action": "session_search", "target": ""},
        )
        self.assertEqual(
            action("清除搜索", CTX),
            {"action": "session_search", "target": ""},
        )
        self.assertIsNone(action("搜索设置"))
        # Web-search utterances must fall through to the voice agent, not filter sessions.
        self.assertIsNone(action("搜索广州天气"))
        self.assertIsNone(action("帮我搜一下 DeepSeek 最新消息"))
        self.assertIsNone(action("搜索 DeepSeek 最新消息"))
        # With the full directory the search is answered locally: no
        # session_search action that would clear the current conversation page.
        reply, act = parse_fast_command("找一下变声器的会话", CTX)
        self.assertIsNone(act)
        self.assertIn("RCV变声器工具音源调研", reply)
        self.assertIn("要打开它吗", reply)
        reply, act = parse_fast_command("搜索会话 天气", CTX)
        self.assertIsNone(act)
        self.assertIn("没找到", reply)
        reply, act = parse_fast_command("找一下完全不存在的主题的会话", CTX)
        self.assertIsNone(act)
        self.assertIn("没找到", reply)

    def test_search_session_candidates_and_no_match(self):
        ctx = dict(CTX, sessions=[
            {"id": "a", "title": "变声器教程记录", "workspace": "作业"},
            {"id": "b", "title": "变声器工具调研", "workspace": "肥鱼不乐园"},
        ])
        reply, act = parse_fast_command("找一下变声器的会话", ctx)
        self.assertIsNone(act)
        self.assertIn("找到这几个会话", reply)
        self.assertIn("变声器教程记录", reply)
        self.assertIn("变声器工具调研", reply)
        self.assertIn("你要打开哪一个", reply)
        reply, act = parse_fast_command("找一下完全不存在主题的会话", ctx)
        self.assertIsNone(act)
        self.assertIn("没找到", reply)

    def test_open_session_with_spaced_acronym_and_pronoun(self):
        sessions = [
            {"id": "s2", "title": "RCV变声器工具音源调研", "workspace": "肥鱼不乐园",
             "state": "working", "working": True},
            {"id": "s3", "title": "记录语音训练与手表接入工作", "workspace": "肥鱼不乐园",
             "state": "idle", "working": False},
        ]
        ctx = dict(CTX, sessions=sessions)
        # The logged utterance: ASR spaces inside RVC and "跟他说" (not 跟它说).
        text = ("打开 R V C 模型训练的那一个会话，跟他说，"
                "把这次关于语音训练和手表接入的那一些工作好好记忆好。")
        self.assertEqual(_clean_session_query("RVC模型训练的那一个会话"), "RVC模型训练")
        self.assertNotIn("跟他", _clean_session_query("RVC模型训练的那一个"))
        reply, act = parse_fast_command(text, ctx)
        # Both directory entries match one keyword each -> ask, never send.
        self.assertIsNone(act)
        self.assertIn("RVC模型训练", reply)
        self.assertNotIn("跟他", reply)
        self.assertIn("RCV变声器工具音源调研", reply)
        self.assertIn("记录语音训练与手表接入工作", reply)
        self.assertTrue(reply.endswith("是哪一个？"), reply)
        # Candidates are ranked, de-duplicated and bounded.
        names = [s["title"] for s in _find_sessions("RVC模型训练", ctx)]
        self.assertEqual(len(names), 2)
        self.assertEqual(len(set(names)), 2)
        # A unique directory match opens by exact id; body never includes 跟他.
        one = dict(CTX, sessions=[
            {"id": "s2", "title": "RVC模型训练记录", "workspace": "肥鱼不乐园"},
        ])
        reply, act = parse_fast_command(
            "打开 R V C 模型训练的那一个会话，跟他说，把这次的内容记好。", one)
        self.assertEqual(act, {
            "action": "sequence",
            "steps": [
                {"action": "session_open", "target": "s2"},
                {"action": "prompt_current", "text": "把这次的内容记好"},
            ],
        })
        self.assertIn("RVC模型训练记录", reply)

    def test_open_session_and_send_variants(self):
        expected = (
            "打开 RCV变声器工具音源调研会话，告诉他 测试一下",
            "打开 RCV变声器工具音源调研会话，跟他说 测试一下",
            "打开RCV变声器工具音源调研会话，告诉她测试一下",
            "打开会话 RCV变声器工具音源调研，告诉它 测试一下",
            "打开会话 RCV变声器工具音源调研 并告诉它 测试一下",
            "打开RCV变声器工具音源调研会话后告诉它 测试一下",
            "在RCV变声器工具音源调研会话里跟它说 测试一下",
            "给RCV变声器工具音源调研会话发消息说 测试一下",
            "给RCV变声器工具音源调研会话发消息，说 测试一下",
            "告诉RCV变声器工具音源调研会话 测试一下",
            "去RCV变声器工具音源调研会话说 测试一下",
            "跟RCV变声器工具音源调研会话说 测试一下",
            "对RCV变声器工具音源调研会话说 测试一下",
            "打开RCV变声器工具音源调研会话，给他 测试一下",
            "打开RCV变声器工具音源调研会话，通知他 测试一下",
            "打开RCV变声器工具音源调研会话，跟她说，测试一下",
            "打开RCV变声器工具音源调研会话，发消息给他说 测试一下",
            "打开RCV变声器工具音源调研会话，发送 测试一下",
            # The same send forms without the word 会话 (lead-reported).
            "打开 RCV变声器工具音源调研，跟它说 测试一下",
            "打开 RCV变声器工具音源调研，然后告诉它 测试一下",
            "进入RCV变声器工具音源调研并告诉它 测试一下",
            "打开 RCV变声器工具音源调研，跟他说 测试一下",
            "打开 RCV变声器工具音源调研，通知她 测试一下",
            "打开 RCV变声器工具音源调研发送 测试一下",
            "打开 RCV变声器工具音源调研，发消息给他说 测试一下",
            "打开 RCV变声器工具音源调研，说 测试一下",
        )
        for text in expected:
            reply, act = parse_fast_command(text, CTX)
            self.assertEqual(act, {
                "action": "sequence",
                "steps": [
                    {"action": "session_open", "target": "s2"},
                    {"action": "prompt_current", "text": "测试一下"},
                ],
            }, text)
            self.assertIn("RCV变声器工具音源调研", reply, text)

    def test_open_unknown_session_never_creates_or_sends(self):
        reply, act = parse_fast_command("打开不存在的会话并告诉它你好", CTX)
        self.assertIsNone(act)
        self.assertIn("没找到", reply)
        reply, act = parse_fast_command("打开不存在的会话", CTX)
        self.assertIsNone(act)
        self.assertIn("没找到", reply)

    def test_open_session_candidates_are_asked_not_guessed(self):
        ctx = dict(CTX, sessions=[
            {"id": "a", "title": "手表语音训练记录", "workspace": "作业"},
            {"id": "b", "title": "手表语音接入记录", "workspace": "作业"},
            {"id": "c", "title": "RVC变声器工具音源调研", "workspace": "肥鱼不乐园"},
        ])
        reply, act = parse_fast_command("打开手表的会话", ctx)
        self.assertIsNone(act)
        self.assertIn("你要打开哪一个", reply)
        self.assertIn("手表语音训练记录", reply)
        self.assertIn("手表语音接入记录", reply)
        self.assertNotIn("RVC变声器", reply)

    def test_explicit_new_session_still_allowed(self):
        for text in ("新建会话", "新建一个会话", "新开一个会话", "开个新会话",
                     "建一个会话", "另开一个会话", "开一个新的会话"):
            self.assertEqual(action(text), {"action": "session_new"}, text)

    def test_new_session_commands_do_not_fall_into_open_existing(self):
        # Lead-reported regression: this is a create-session request, not a
        # lookup of a session called 闲聊…新建一个.  It must go to the LLM,
        # whose session_new guard allows it because the words say 新建.
        for text in ("在闲聊工作区中新建一个会话，告诉它 你好",
                     "新建一个会话，告诉它 你好"):
            self.assertIsNone(parse_fast_command(text, CTX), text)
        self.assertEqual(action("新建一个会话"), {"action": "session_new"})

    def test_give_message_to_session_reply_forms(self):
        variants = (
            "给RCV变声器工具音源调研发消息说 测试一下",
            "给RCV变声器工具音源调研发消息：测试一下",
            "给RCV变声器工具音源调研发消息 测试一下",
            "给RCV变声器工具音源调研发个消息说 测试一下",
            "给RCV变声器工具音源调研发消息，说 测试一下",
        )
        for text in variants:
            reply, act = parse_fast_command(text, CTX)
            self.assertEqual(act, {
                "action": "sequence",
                "steps": [
                    {"action": "session_open", "target": "s2"},
                    {"action": "prompt_current", "text": "测试一下"},
                ],
            }, text)
            self.assertIn("RCV变声器工具音源调研", reply, text)
        # Ambiguous target -> candidates only, no action.
        ctx = dict(CTX, sessions=[
            {"id": "a", "title": "变声器教程记录", "workspace": "作业"},
            {"id": "b", "title": "变声器工具调研", "workspace": "肥鱼不乐园"},
        ])
        reply, act = parse_fast_command("给变声器发消息说 测试一下", ctx)
        self.assertIsNone(act)
        self.assertIn("你要打开哪一个", reply)
        self.assertIn("变声器教程记录", reply)
        self.assertIn("变声器工具调研", reply)
        # Unknown target -> no action, never session_new.
        reply, act = parse_fast_command("给不存在发消息说 测试一下", CTX)
        self.assertIsNone(act)
        self.assertIn("没找到", reply)
        # Older watch without a directory keeps the legacy file-name target.
        legacy = dict(CTX, sessions=[])
        reply, act = parse_fast_command("给RCV变声器工具音源调研发消息说 测试", legacy)
        self.assertEqual(act, {
            "action": "sequence",
            "steps": [
                {"action": "session_open", "target": "RCV变声器工具音源调研"},
                {"action": "prompt_current", "text": "测试"},
            ],
        })
        # A body mentioning 音量 still goes to the session, not the volume API.
        reply, act = parse_fast_command("给RCV变声器工具音源调研发消息说 音量调到50", CTX)
        self.assertEqual(act["steps"][1]["text"], "音量调到50")

    def test_open_and_inspect_parses_session(self):
        reply, act = parse_fast_command(
            "打开 RCV变声器工具音源调研会话，看看内容", CTX)
        self.assertEqual(act, {"action": "session_open", "target": "s2"})
        self.assertIn("RCV变声器工具音源调研", reply)
        reply, act = parse_fast_command(
            "打开会话 RCV变声器工具音源调研，总结一下", CTX)
        self.assertEqual(act, {"action": "session_open", "target": "s2"})
        # Send phrases still win over the inspect branch.
        reply, act = parse_fast_command(
            "打开RCV变声器工具音源调研会话，告诉它 看看内容", CTX)
        self.assertEqual(act["steps"][1]["text"], "看看内容")

    def test_session_back_references_go_to_llm(self):
        # "打开它 / 第一个" needs the previous candidate list; the fast parser
        # must neither answer 没找到 nor send anything.
        for text in ("打开它", "打开第一个会话", "打开第一个会话，告诉它你好",
                     "打开那个会话", "给第一个会话发消息说你好"):
            self.assertIsNone(parse_fast_command(text, CTX), text)

    def test_send_to_current_session_variants(self):
        for text in ("跟当前会话说 你好",
                     "给当前会话发消息说 你好",
                     "跟当前会话发消息，说 你好",
                     "告诉当前会话 你好",
                     "打开当前会话，告诉它 你好",
                     "跟他说 你好",
                     "告诉她，你好"):
            self.assertEqual(action(text),
                             {"action": "prompt_current", "text": "你好"}, text)
        ctx = dict(CTX, session_id="")
        reply, act = parse_fast_command("跟他说 你好", ctx)
        self.assertIsNone(act)
        self.assertIn("先打开一个会话", reply)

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
