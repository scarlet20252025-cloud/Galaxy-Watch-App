#!/usr/bin/env python3
"""Standalone direct-LLM voice agent (no DSH dependency).

The watch voice WebSocket calls :meth:`VoiceAgent.reply` with a transcript.
This module owns its own short-term conversation memory and tools (current
time, Open-Meteo weather) and talks directly to an OpenAI-compatible chat
completions endpoint.  It never imports or contacts the DSH relay/session
bridge, so voice wake-word turns do not appear in DSH conversations.

Configuration (CLI args on server.py or environment variables):
  VOICE_AGENT_BASE_URL   default: aliyun-dfy compatible-mode endpoint
  VOICE_AGENT_MODEL      default: deepseek-v4.1-flash-1214
  VOICE_AGENT_API_KEY    direct key; fallback reads ALIYUN_DFY_API_KEY from
                         ~/.dsh/.credentials.yaml (or --voice-agent-credentials)
"""
from __future__ import annotations

import datetime as _dt
import http.client
import json
import os
import re
import ssl
import time
import urllib.error
import urllib.parse
import urllib.request
from voice_actions import (
    parse_fast_command, ALLOWED_ACTIONS, ACTION_SPECS,
    validate_watch_action, needs_confirmation, normalize, _perm_denied,
)
from watch_persona import (
    AFFIRM_WORDS, CANCEL_WORDS, build_system_prompt, get_persona_card,
)

DEFAULT_BASE_URL = "https://token-plan.cn-beijing.maas.aliyuncs.com/compatible-mode/v1"
DEFAULT_MODEL = "deepseek-v4.1-flash-1214"
DEFAULT_CREDENTIALS = os.path.join(os.path.expanduser("~"), ".dsh", ".credentials.yaml")
DEFAULT_KEY_NAME = "ALIYUN_DFY_API_KEY"

_WEATHER_CODES = {
    0: "晴", 1: "少云", 2: "多云", 3: "阴", 45: "雾", 48: "雾凇",
    51: "轻毛毛雨", 53: "毛毛雨", 55: "浓毛毛雨",
    56: "冻毛毛雨", 57: "冻毛毛雨",
    61: "小雨", 63: "中雨", 65: "大雨",
    66: "冻雨", 67: "冻雨",
    71: "小雪", 73: "中雪", 75: "大雪", 77: "雪粒",
    80: "阵雨", 81: "阵雨", 82: "强阵雨",
    85: "阵雪", 86: "强阵雪",
    95: "雷阵雨", 96: "雷阵雨伴冰雹", 99: "强雷阵雨伴冰雹",
}

_SYSTEM_PROMPT = """你是手表上的语音助手，也是这块手表和 DSH 会话的语音控制器。请用自然、口语化的简体中文回答，尽量简短（通常 1-3 句，不超过 80 字），不要使用 Markdown、列表、标题或表情符号；数字和单位用口语读法。需要实时天气或准确日期/时间时可调用工具。不要声称自己是 DSH。你不仅会聊天，还能通过 watch_action 工具真正操作手表：navigate（target=home/settings/approvals）、session_open（target=会话标题或关键词）、session_current、session_new（target=工作区名，可选）、session_cancel、session_settings、session_rename（text=新标题）、session_effort（target=off/low/medium/high/xhigh/max/ultra）、session_model（target=模型 id 或名称，provider 可选；可用模型见 context.models）、session_search（target=会话标题/关键词，空字符串表示清除筛选）、session_pin、session_unpin、session_archive、session_unarchive、approval_allow、approval_deny、wakeword_on、wakeword_off、volume_up、volume_down、volume_set（target=0到100）、prompt_current（text=要发到当前会话的内容）、voice_close；navigate 的 target 还可以是 back。用户表达操作意图时要主动直接调用 watch_action，并简短确认；看到状态中有待审批或运行中任务时主动提醒；信息不足可调用 request_follow_up。不要编造未提供的会话、审批或电量信息。"""


def load_api_key(credentials_path: str | None = None, key_name: str = DEFAULT_KEY_NAME,
                 env_name: str = "VOICE_AGENT_API_KEY") -> str:
    """Read a key from env first, then from a simple credentials YAML line."""
    for name in (env_name, key_name):
        value = os.environ.get(name)
        if value and value.strip():
            return value.strip()
    path = credentials_path or DEFAULT_CREDENTIALS
    try:
        with open(path, "r", encoding="utf-8", errors="replace") as fh:
            for line in fh:
                match = re.match(r"^\s*" + re.escape(key_name) + r":\s*(.+?)\s*$", line)
                if match:
                    value = match.group(1).strip().strip("'\"")
                    if value:
                        return value
    except OSError:
        pass
    return ""


class _SentenceBuffer:
    """Incrementally split streamed LLM text into speakable clauses.

    Splits at sentence punctuation immediately; if a clause grows beyond 24
    characters without punctuation, also splits at the last comma so TTS can
    start early. Short replies stay a single sentence.
    """

    _STRONG = "。！？!?；;\n"
    _WEAK = "，,"

    def __init__(self, emit):
        self.buf = ""
        self.emit = emit
        self.count = 0

    def _send(self, piece):
        piece = (piece or "").strip()
        if piece:
            self.count += 1
            self.emit(piece)

    def feed(self, delta):
        if not delta:
            return
        self.buf += delta
        while True:
            buf = self.buf
            indices = [buf.find(c) for c in self._STRONG if buf.find(c) >= 0]
            if indices:
                i = min(indices)
                # keep closing quotes/brackets with the sentence
                j = i + 1
                while j < len(buf) and buf[j] in "”」』）)】\"'":
                    j += 1
                piece, self.buf = buf[:j], buf[j:]
                self._send(piece)
                continue
            if len(buf) >= 10:
                weak = [buf.rfind(c) for c in self._WEAK if buf.rfind(c) >= 4]
                if weak:
                    k = max(weak) + 1
                    piece, self.buf = buf[:k], buf[k:]
                    self._send(piece)
                    continue
            break

    def flush(self):
        rest = self.buf.strip()
        self.buf = ""
        if rest:
            self._send(rest)


class VoiceAgent:
    def __init__(self, base_url: str = "", model: str = "", api_key: str = "",
                 credentials_path: str = "", timeout: float = 30.0,
                 max_history: int = 12, log=print):
        self.base_url = (base_url or os.environ.get("VOICE_AGENT_BASE_URL")
                         or DEFAULT_BASE_URL).rstrip("/")
        self.model = model or os.environ.get("VOICE_AGENT_MODEL") or DEFAULT_MODEL
        self.api_key = api_key or load_api_key(credentials_path or None)
        self.timeout = max(2.0, float(timeout))
        self.max_history = max(0, int(max_history))
        self._log_sink = log
        self.history: list[dict] = []
        self._pending_action = None
        self._pending_actions = []
        self._pending_confirmation = None
        self._awaiting_prompt = False
        self._turn_context = {}
        self._current_text = ""
        self._http_conn = None
        self._stream_on_sentence = None

    def log(self, *args):
        try:
            self._log_sink(" ".join(str(a) for a in args))
        except Exception:
            pass

    # ------------------------------------------------------------------ tools
    def _tool_schemas(self):
        return [
            {
                "type": "function",
                "function": {
                    "name": "get_current_time",
                    "description": "获取本机当前本地日期、星期和时间",
                    "parameters": {"type": "object", "properties": {}, "required": []},
                },
            },
            {
                "type": "function",
                "function": {
                    "name": "get_weather",
                    "description": "查询城市当前天气和当天温度范围（Open-Meteo）",
                    "parameters": {
                        "type": "object",
                        "properties": {
                            "city": {"type": "string", "description": "中文城市名，例如 广州、北京"},
                        },
                        "required": ["city"],
                    },
                },
            },
            {
                "type": "function",
                "function": {
                    "name": "request_follow_up",
                    "description": "当你需要用户补充信息、澄清或追问时调用；手表会在你回答完后自动继续聆听下一句输入。",
                    "parameters": {
                        "type": "object",
                        "properties": {
                            "reason": {"type": "string", "description": "为什么需要继续聆听（可选）"},
                        },
                        "required": [],
                    },
                },
            },
            {
                "type": "function",
                "function": {
                    "name": "watch_action",
                    "description": "在手表上执行真实且已获准的操作：WatchAgent 页面/会话/审批、打开应用或系统设置页、媒体与音量、亮度、勿扰、手电筒、闹钟/计时器、重连等。只在用户本轮亲口提出操作意图时调用；审批允许/拒绝必须用户本轮明确说出对应词。只可选枚举中的动作。",
                    "parameters": {
                        "type": "object",
                        "properties": {
                            "action": {
                                "type": "string",
                                "enum": sorted(ALLOWED_ACTIONS),
                                "description": "要执行的操作；含义与参数提示见系统提示中的可用动作列表",
                            },
                            "target": {"type": "string", "description": "动作目标：如 navigate 的 home/settings/approvals/diagnostics；session_open 的标题或 id；open_app 的应用名；open_system_settings 的 wifi/bluetooth/...；media_control 的 play/pause/next/previous/stop；volume_set/brightness_set 的 0-100；alarm_set 的 HH:MM；timer_set 的秒数"},
                            "text": {"type": "string", "description": "prompt_current 要发送的消息、session_rename 的新标题、alarm/timer 的标签等"},
                            "stream": {"type": "string", "description": "仅音量动作可选：assistant（默认语音回复）、media（媒体）、alarm（闹钟）", "enum": ["assistant", "media", "alarm"]},
                        },
                        "required": ["action"],
                    },
                },
            },
        ]

    @staticmethod
    def _current_time_text() -> str:
        now = _dt.datetime.now().astimezone()
        weekdays = "一二三四五六日"
        return "%d年%d月%d日 星期%s %02d:%02d" % (
            now.year, now.month, now.day, weekdays[now.weekday()], now.hour, now.minute)

    @staticmethod
    def _open_meteo_json(url: str, timeout: float = 8.0) -> dict:
        req = urllib.request.Request(url, headers={"User-Agent": "WatchAgent-Voice/1.0"})
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            return json.load(resp)

    def _get_weather(self, city: str) -> str:
        city = (city or "").strip()
        if not city:
            return "缺少城市名，请先告诉用户需要哪个城市。"
        geo_url = ("https://geocoding-api.open-meteo.com/v1/search?name="
                   + urllib.parse.quote(city) + "&count=1&language=zh&format=json")
        try:
            geo = self._open_meteo_json(geo_url, timeout=8.0)
        except Exception as e:
            return "天气查询失败（定位城市）：%s" % str(e)[:80]
        results = geo.get("results") or []
        if not results:
            return "没有找到城市「%s」，请让用户换一个更常见的城市名。" % city
        place = results[0]
        lat, lon = place.get("latitude"), place.get("longitude")
        name = place.get("name") or city
        if lat is None or lon is None:
            return "没有找到城市「%s」的坐标。" % city
        forecast_url = (
            "https://api.open-meteo.com/v1/forecast?latitude=%s&longitude=%s"
            "&current=temperature_2m,weather_code,relative_humidity_2m,apparent_temperature"
            "&daily=temperature_2m_max,temperature_2m_min,precipitation_probability_max"
            "&timezone=auto&forecast_days=1" % (lat, lon)
        )
        try:
            data = self._open_meteo_json(forecast_url, timeout=10.0)
        except Exception as e:
            return "天气查询失败（获取预报）：%s" % str(e)[:80]
        cur = data.get("current") or {}
        daily = data.get("daily") or {}
        code = cur.get("weather_code")
        desc = _WEATHER_CODES.get(int(code), "未知") if isinstance(code, (int, float)) else "未知"
        parts = ["%s当前 %s°C，%s，湿度 %s%%" % (
            name,
            cur.get("temperature_2m", "?"),
            desc,
            cur.get("relative_humidity_2m", "?"),
        )]
        if cur.get("apparent_temperature") is not None:
            parts.append("体感 %s°C" % cur.get("apparent_temperature"))
        try:
            hi = (daily.get("temperature_2m_max") or [None])[0]
            lo = (daily.get("temperature_2m_min") or [None])[0]
            rain = (daily.get("precipitation_probability_max") or [None])[0]
            if hi is not None and lo is not None:
                parts.append("今天 %s~%s°C" % (lo, hi))
            if rain is not None:
                parts.append("降水概率 %s%%" % rain)
        except Exception:
            pass
        return "；".join(parts) + "。"

    _CITY_NAMES = (
        "北京", "上海", "广州", "深圳", "杭州", "南京", "成都", "重庆", "武汉", "西安",
        "苏州", "天津", "长沙", "郑州", "青岛", "大连", "厦门", "福州", "昆明", "贵阳",
        "南宁", "海口", "太原", "济南", "合肥", "南昌", "沈阳", "长春", "哈尔滨", "石家庄",
        "兰州", "银川", "西宁", "乌鲁木齐", "呼和浩特", "拉萨", "香港", "澳门", "台北",
        "佛山", "东莞", "珠海", "中山", "惠州", "宁波", "温州", "无锡", "常州", "徐州",
        "南通", "扬州", "嘉兴", "绍兴", "金华", "台州", "泉州", "漳州", "汕头", "湛江",
    )

    @staticmethod
    def _fast_follow_up_answer(text: str, reasons) -> str:
        t = normalize(text)
        r = " ".join(str(x or "") for x in (reasons or ()))
        if any(k in t for k in ("天气", "气温", "温度", "下雨", "刮风")) or "城市" in r or "地点" in r:
            return "你在哪个城市呀？告诉我，我帮你查。"
        if any(k in t for k in ("时间", "几点", "日期", "星期几", "几号")):
            return "你想问的是哪个时间呀？"
        if any(k in t for k in ("提醒", "闹钟", "日程", "安排")):
            return "你想定在几点呀？"
        return "能再说具体一点吗？"

    def _fast_weather_reply(self, text: str):
        """Answer simple weather questions without an LLM roundtrip.

        Returns (answer, follow_up) or None when this is not a weather query.
        """
        if not any(k in text for k in ("天气", "气温", "温度", "下雨", "下雪", "刮风")):
            return None
        city = ""
        for name in self._CITY_NAMES:
            if name in text:
                city = name
                break
        if not city:
            m = re.search(r"([\u4e00-\u9fff]{2,4})(?:市)?(?:的)?(?:天气|气温|温度)", text)
            if m:
                cand = m.group(1)
                if cand not in ("今天", "明天", "现在", "今日", "实时", "外面", "这里", "那边", "最近", "这几", "一下"):
                    city = cand
        if not city:
            return "你在哪个城市呀？告诉我，我帮你查。", True
        return self._get_weather(city), False

    def _run_tool(self, name: str, arguments: dict) -> str:
        if name == "get_current_time":
            return self._current_time_text()
        if name == "get_weather":
            return self._get_weather(str(arguments.get("city") or ""))
        if name == "request_follow_up":
            return "已开启语音继续聆听；请在回复中直接向用户提出追问。"
        if name == "watch_action":
            action = str(arguments.get("action") or "").strip()
            if action not in ALLOWED_ACTIONS:
                return "不支持的操作：%s" % action
            act = {"action": action}
            target = str(arguments.get("target") or "").strip()
            body = str(arguments.get("text") or "").strip()
            stream = str(arguments.get("stream") or "").strip().lower()
            if target:
                act["target"] = target
            if body:
                act["text"] = body
            if stream:
                act["stream"] = stream
            if action == "session_model" and not target and body:
                act["target"] = body
                act.pop("text", None)
                target = body
            if action in ("approval_allow", "approval_deny") and int(self._turn_context.get("pending_approvals") or 0) <= 0:
                return "当前没有待审批的事项，不需要调用允许或拒绝。"
            checked, err = validate_watch_action(act, self._current_text)
            if checked is None:
                return "不能执行这个手表操作：%s 请直接向用户说明原因，不要声称已完成。" % (err or "不符合规则")
            self._pending_actions.append(checked)
            self._pending_action = checked
            return "已记录手表操作 %s，手表会在本轮回复后执行。%s" % (
                action, self._device_action_result_note(checked))
        return "未知工具：%s" % name

    def _device_action_result_note(self, act: dict) -> str:
        """Tell the model how to phrase the confirmation for a queued action.

        The watch executes actions only after this spoken reply is sent, so a
        successful-sounding claim is a guess. When the watch context already
        reports a missing special permission, the action will open the
        permission page instead of changing the setting; the reply must say so.
        """
        name = str((act or {}).get("action") or "")
        ctx = self._turn_context if isinstance(self._turn_context, dict) else {}
        missing = None
        if name in ("brightness_set", "brightness_up", "brightness_down"):
            if _perm_denied(ctx, "can_write_settings"):
                missing = "修改系统设置"
        elif name in ("dnd_on", "dnd_off"):
            if _perm_denied(ctx, "notification_policy_access"):
                missing = "勿扰模式访问"
        elif name in ("torch_on", "torch_off", "torch_toggle"):
            if _perm_denied(ctx, "overlay"):
                missing = "显示在其他应用上层"
        if missing:
            return ("手表缺少“%s”权限，执行时会打开授权页而不会真正修改；请告诉用户需要先打开授权页里的开关，"
                    "打开后再叫你一次，绝不能说已经改好。" % missing)
        if name.startswith("brightness_") or name in (
            "dnd_on", "dnd_off", "torch_on", "torch_off", "torch_toggle",
        ):
            return "请用一句短话说明正在执行（如“好呀，这就调”），不要说“已经调好/已经打开”，执行结果以手表提示为准。"
        return "请用一句短话确认。"

    @staticmethod
    def _looks_like_follow_up(answer: str) -> bool:
        text = (answer or "").strip()
        if not text:
            return False
        if text.endswith(("？", "?")):
            return True
        cues = ("告诉我", "再说一遍", "再说一次", "请补充", "哪个城市", "确认一下", "你是想", "方便说说")
        return any(cue in text for cue in cues)

    # -------------------------------------------------------------- LLM calls
    def _close_http(self):
        if self._http_conn is not None:
            try:
                self._http_conn.close()
            except Exception:
                pass
            self._http_conn = None

    def _post_chat(self, messages: list[dict], tools: list[dict]) -> dict:
        body = {
            "model": self.model,
            "messages": messages,
            "tools": tools,
            "tool_choice": "auto",
            "stream": False,
            "temperature": 0.5,
            "max_tokens": 400,
        }
        payload = json.dumps(body, ensure_ascii=False).encode("utf-8")
        target = urllib.parse.urlsplit(self.base_url + "/chat/completions")
        path = target.path + (("?" + target.query) if target.query else "")
        headers = {
            "Authorization": "Bearer " + self.api_key,
            "Content-Type": "application/json",
            "Content-Length": str(len(payload)),
            "Connection": "keep-alive",
        }
        last_error = None
        for attempt in (0, 1):
            try:
                if self._http_conn is None:
                    if target.scheme == "https":
                        self._http_conn = http.client.HTTPSConnection(
                            target.hostname, target.port or 443, timeout=self.timeout,
                            context=ssl.create_default_context())
                    else:
                        self._http_conn = http.client.HTTPConnection(
                            target.hostname, target.port or 80, timeout=self.timeout)
                    self._http_conn.connect()
                self._http_conn.request("POST", path, body=payload, headers=headers)
                resp = self._http_conn.getresponse()
                raw = resp.read()
                if resp.status != 200:
                    self._close_http()
                    raise RuntimeError("LLM HTTP %s: %s" % (
                        resp.status, raw.decode("utf-8", "replace")[:200]))
                return json.loads(raw.decode("utf-8"))
            except Exception as e:
                last_error = e
                self._close_http()
                if isinstance(e, RuntimeError) and str(e).startswith("LLM HTTP"):
                    raise
                # Idle keep-alive connection may have been closed by the server;
                # retry once on a fresh connection before surfacing the error.
                if attempt == 0:
                    continue
                raise RuntimeError("LLM connection failed: %s" % str(e)[:200])
        raise RuntimeError("LLM connection failed: %s" % str(last_error)[:200])

    def _stream_chat(self, messages: list[dict], tools: list[dict], on_delta=None) -> dict:
        """OpenAI-compatible SSE streaming call; returns a normal message dict.

        Accumulates content deltas and tool_call deltas (by index). on_delta is
        called for every content token. For tool-call turns the provider usually
        sends no content at all; if it does, callers only stream when no tool
        calls appear.
        """
        body = {
            "model": self.model,
            "messages": messages,
            "tools": tools,
            "tool_choice": "auto",
            "stream": True,
            "temperature": 0.5,
            "max_tokens": 400,
        }
        payload = json.dumps(body, ensure_ascii=False).encode("utf-8")
        target = urllib.parse.urlsplit(self.base_url + "/chat/completions")
        path = target.path + (("?" + target.query) if target.query else "")
        headers = {
            "Authorization": "Bearer " + self.api_key,
            "Content-Type": "application/json",
            "Accept": "text/event-stream",
            "Content-Length": str(len(payload)),
            "Connection": "keep-alive",
        }
        imported_http = http.client
        try:
            if self._http_conn is None:
                if target.scheme == "https":
                    self._http_conn = imported_http.HTTPSConnection(
                        target.hostname, target.port or 443, timeout=self.timeout,
                        context=ssl.create_default_context())
                else:
                    self._http_conn = imported_http.HTTPConnection(
                        target.hostname, target.port or 80, timeout=self.timeout)
                self._http_conn.connect()
            conn = self._http_conn
            conn.request("POST", path, body=payload, headers=headers)
            resp = conn.getresponse()
            if resp.status != 200:
                raw = resp.read()
                self._close_http()
                raise RuntimeError("LLM HTTP %s: %s" % (resp.status, raw.decode("utf-8", "replace")[:200]))
            content_parts = []
            tool_calls: dict[int, dict] = {}
            while True:
                raw = resp.readline()
                if not raw:
                    break
                line = raw.decode("utf-8", "replace").strip()
                if not line or not line.startswith("data:"):
                    continue
                data_str = line[5:].strip()
                if data_str == "[DONE]":
                    break
                try:
                    obj = json.loads(data_str)
                except Exception:
                    continue
                choices = obj.get("choices") or []
                if not choices:
                    continue
                delta = choices[0].get("delta") or {}
                c = delta.get("content")
                if c:
                    if isinstance(c, list):
                        c = "".join(x.get("text", "") for x in c if isinstance(x, dict))
                    if c:
                        content_parts.append(c)
                        if on_delta is not None:
                            on_delta(c)
                for tc in (delta.get("tool_calls") or []):
                    idx = int(tc.get("index", 0))
                    slot = tool_calls.setdefault(idx, {"id": "", "type": "function", "function": {"name": "", "arguments": ""}})
                    if tc.get("id"):
                        slot["id"] = tc["id"]
                    if tc.get("type"):
                        slot["type"] = tc["type"]
                    fn = tc.get("function") or {}
                    if fn.get("name"):
                        slot["function"]["name"] += fn["name"]
                    if fn.get("arguments"):
                        slot["function"]["arguments"] += fn["arguments"]
            # Drain the trailing [DONE]/EOF chunk so the connection stays in sync.
            try:
                resp.read()
            except Exception:
                pass
            if getattr(resp, "will_close", False) or resp.isclosed():
                self._close_http()
            msg = {"role": "assistant", "content": "".join(content_parts)}
            if tool_calls:
                msg["tool_calls"] = [tool_calls[k] for k in sorted(tool_calls)]
            return msg
        except Exception as e:
            self._close_http()
            if isinstance(e, RuntimeError) and str(e).startswith("LLM HTTP"):
                raise
            raise RuntimeError("LLM stream failed: %s" % str(e)[:200])

    def _call_llm(self, messages: list[dict], tools: list[dict]):
        data = self._post_chat(messages, tools)
        choices = data.get("choices") or []
        if not choices:
            raise RuntimeError("LLM 未返回 choices")
        return choices[0].get("message") or {}

    def _trim_history(self):
        if self.max_history <= 0:
            self.history = []
            return
        if len(self.history) > self.max_history:
            self.history = self.history[-self.max_history:]

    def reset(self):
        self.history = []
        self._pending_action = None
        self._pending_actions = []
        self._pending_confirmation = None
        self._awaiting_prompt = False

    def reply(self, transcript: str, session_id: str = "") -> str:
        """Answer one user utterance. Never raises; returns fallback text."""
        text, _ = self.reply_ex(transcript, session_id)
        return text

    def reply_ex(self, transcript: str, session_id: str = "") -> tuple[str, bool]:
        """Backward-compatible wrapper returning (answer, follow_up)."""
        answer, follow_up, _action = self.reply_with_action(transcript, session_id)
        return answer, follow_up

    @staticmethod
    def _is_affirmation(text: str) -> bool:
        t = normalize(text)
        if not t:
            return False
        return t in AFFIRM_WORDS or t in (
            "确认打开", "确认执行", "确认继续", "是的确认", "确认吧", "打开吧",
            "执行吧", "继续吧", "好的确认", "可以打开",
        )

    @staticmethod
    def _is_cancel(text: str) -> bool:
        t = normalize(text)
        return t in CANCEL_WORDS or t in (
            "取消吧", "不用了", "算了", "不要了", "不打开", "不执行", "取消操作",
        )

    @staticmethod
    def _confirmation_prompt(action: dict) -> str:
        target = str((action or {}).get("target") or "")
        labels = {
            "accessibility": "无障碍设置", "developer": "开发者选项",
            "unknown_sources": "安装未知应用权限", "security": "安全设置",
            "device_admin": "设备管理员设置",
        }
        if (action or {}).get("action") == "open_system_settings":
            what = labels.get(target, "这项设置")
            return "打开%s可能影响手表安全哦，确认吗？说“确认”或“取消”。" % what
        return "这个操作要确认一下，确定吗？说“确认”或“取消”。"

    def _take_pending_action(self):
        acts = [a for a in self._pending_actions if isinstance(a, dict)]
        self._pending_actions = []
        self._pending_action = None
        if not acts:
            return None
        if len(acts) == 1:
            return acts[0]
        return {"action": "sequence", "steps": acts[:6]}

    def _finalize_action(self, answer: str, action, user_text: str, follow_up: bool = False):
        """Apply allowlist validation, confirmation and follow-up gates."""
        if action is None:
            return answer, follow_up, None
        checked, err = validate_watch_action(action, user_text)
        if checked is None:
            self._pending_action = None
            self._pending_actions = []
            return "这个操作我不能执行：%s" % (err or "不符合规则。"), follow_up, None
        if checked.get("action") == "session_open":
            # Keep the mic open after opening a session so the user can speak the
            # prompt they want to send without waking the assistant again.
            self._awaiting_prompt = True
            self._pending_action = None
            self._pending_actions = []
            return "好呀，打开啦。要对它说什么？", True, checked
        if needs_confirmation(checked):
            self._pending_confirmation = checked
            self._pending_action = None
            self._pending_actions = []
            return self._confirmation_prompt(checked), True, None
        return answer, follow_up, checked

    def reply_with_action_stream(self, transcript: str, session_id: str = "", context: dict | None = None,
                                 on_sentence=None) -> tuple[str, bool, dict | None]:
        """Same contract as reply_with_action, but plain LLM replies stream
        complete sentences to on_sentence as tokens arrive so TTS can start
        before the whole answer finishes. Fast/control/action paths emit no
        sentence events; the server then synthesizes the returned full text
        as a single utterance (same as before)."""
        self._stream_on_sentence = on_sentence
        try:
            return self.reply_with_action(transcript, session_id, context)
        finally:
            self._stream_on_sentence = None

    def reply_with_action(self, transcript: str, session_id: str = "", context: dict | None = None) -> tuple[str, bool, dict | None]:
        """Return (answer, follow_up, action_or_None).

        Common control commands are parsed locally (fast path, no LLM call).
        Other requests go to the LLM with a watch_action tool; the watch state
        context is injected into the system prompt so the assistant can answer
        about approvals/sessions/battery and act proactively.
        """
        text = (transcript or "").strip()
        self._pending_action = None
        self._pending_actions = []
        self._current_text = text
        self._turn_context = context if isinstance(context, dict) else {}
        if not text:
            return "我没有听清，请再说一次。", False, None
        # A guarded action (e.g. opening developer options) waits for an explicit yes/no.
        if self._pending_confirmation is not None:
            pending = self._pending_confirmation
            if self._is_affirmation(text):
                self._pending_confirmation = None
                checked, err = validate_watch_action(dict(pending), text)
                if checked is None:
                    return "这个操作不能执行：%s" % (err or "不符合规则。"), False, None
                self.log("VoiceAgent confirmation accepted: %s" % checked)
                return "好，已确认。", False, checked
            if self._is_cancel(text):
                self._pending_confirmation = None
                return "好的，已取消。", False, None
            self._pending_confirmation = None
        t_start = time.monotonic()
        if any(k in text for k in ("清空对话", "重新开始", "忘掉之前", "新话题", "清空记忆")):
            self.history = []
            self._awaiting_prompt = False
            return "好呀，我们重新开始。", False, None
        if self._awaiting_prompt:
            self._awaiting_prompt = False
            tn = normalize(text)
            if tn in CANCEL_WORDS or tn in ("取消吧", "不用了", "算了", "不说了", "没事", "不用发了", "先不用"):
                return "好呀，那先不发了。", False, None
            # If the user clearly issued another watch command instead of the
            # mental "what to say" text, honour the command. Search/typing-like
            # utterances are still sent as the prompt text.
            parsed_next = parse_fast_command(text, self._turn_context)
            if parsed_next is not None:
                p_answer, p_action = parsed_next
                if p_action is not None and p_action.get("action") not in ("prompt_current", "session_search"):
                    p_answer, p_follow, p_action = self._finalize_action(p_answer, p_action, text, False)
                    self.history.append({"role": "user", "content": text})
                    self.history.append({"role": "assistant", "content": p_answer})
                    self._trim_history()
                    return p_answer, p_follow, p_action
            body = re.sub(r"^(?:跟它说|对它说|告诉它|给它说|说)[，,:：\s]*", "", text.strip()).strip()
            if not body:
                return "好呀，那先不发了。", False, None
            action, err = validate_watch_action({"action": "prompt_current", "text": body}, text)
            if action is None:
                return "这句发不出去呀：%s" % (err or "内容不对。"), False, None
            return "好，发过去啦。", False, action
        fast = parse_fast_command(text, self._turn_context)
        if fast is not None:
            answer, action = fast
            self._pending_actions = []
            answer, _follow, action = self._finalize_action(answer, action, text, False)
            self.log("VoiceAgent fast-command: %r -> action=%s" % (text, action))
            self.history.append({"role": "user", "content": text})
            self.history.append({"role": "assistant", "content": answer})
            self._trim_history()
            return answer, _follow, action
        weather_fast = self._fast_weather_reply(text)
        if weather_fast is not None:
            answer, follow = weather_fast
            self.history.append({"role": "user", "content": text})
            self.history.append({"role": "assistant", "content": answer})
            self._trim_history()
            self.log("VoiceAgent fast-weather: %r -> reply_len=%d follow_up=%s" % (text, len(answer), follow))
            return answer, follow, None
        if not self.api_key:
            return "语音助手还没有配置模型密钥，请检查 VOICE_AGENT_API_KEY。", False, None
        tools = self._tool_schemas()
        # Trim bloated lists before injecting context into the system prompt:
        # 40 models / 10 sessions add hundreds of tokens to every LLM prefill.
        prompt_ctx = dict(self._turn_context or {})
        try:
            if isinstance(prompt_ctx.get("sessions"), list):
                prompt_ctx["sessions"] = [
                    {k: s.get(k) for k in ("id", "title", "state", "workspace") if k in s}
                    for s in prompt_ctx["sessions"][:6] if isinstance(s, dict)
                ]
            if isinstance(prompt_ctx.get("models"), list):
                prompt_ctx["models"] = [
                    {k: m.get(k) for k in ("provider", "id", "name") if k in m}
                    for m in prompt_ctx["models"][:8] if isinstance(m, dict)
                ]
            if isinstance(prompt_ctx.get("approvals"), list):
                prompt_ctx["approvals"] = prompt_ctx["approvals"][:3]
        except Exception:
            prompt_ctx = dict(self._turn_context or {})
        system = build_system_prompt(self._current_time_text(), prompt_ctx, ACTION_SPECS)
        messages: list[dict] = [
            {"role": "system", "content": system},
        ] + list(self.history) + [{"role": "user", "content": text}]
        llm_calls = 0
        tool_time = 0.0
        follow_up = False
        try:
            for _ in range(4):
                if self._stream_on_sentence is not None:
                    # Only stream plain text while no action is pending: action
                    # turns may override the answer (session_open / confirmation).
                    use_emit = self._stream_on_sentence if not self._pending_actions else None
                    sbuf = _SentenceBuffer(use_emit) if use_emit is not None else None
                    msg = self._stream_chat(messages, tools, on_delta=(sbuf.feed if sbuf else None))
                    if sbuf is not None and not (msg.get("tool_calls") or []):
                        sbuf.flush()
                    elif sbuf is not None:
                        # Tool-call turn: content emitted early (rare) is kept;
                        # final answer/action is handled by the loop below.
                        sbuf.flush()
                else:
                    msg = self._call_llm(messages, tools)
                llm_calls += 1
                tool_calls = msg.get("tool_calls") or []
                if tool_calls:
                    messages.append({
                        "role": "assistant",
                        "content": msg.get("content") or "",
                        "tool_calls": tool_calls,
                    })
                    follow_reasons = []
                    for call in tool_calls:
                        fn = call.get("function") or {}
                        name = str(fn.get("name") or "")
                        raw_args = fn.get("arguments") or "{}"
                        try:
                            args = json.loads(raw_args) if isinstance(raw_args, str) else dict(raw_args or {})
                        except Exception:
                            args = {}
                        t_tool = time.monotonic()
                        result = self._run_tool(name, args)
                        tool_time += time.monotonic() - t_tool
                        if name == "request_follow_up":
                            follow_up = True
                            follow_reasons.append(str(args.get("reason") or ""))
                        self.log("VoiceAgent tool: %s(%.70s) -> %.100s [%.2fs]" % (
                            name, json.dumps(args, ensure_ascii=False), result, time.monotonic() - t_tool))
                        messages.append({
                            "role": "tool",
                            "tool_call_id": call.get("id", ""),
                            "content": result,
                        })
                    if follow_up and not self._pending_actions:
                        # The first LLM call already asked for follow-up; a second
                        # LLM call only to restate the question wastes 1-2 seconds.
                        answer = self._fast_follow_up_answer(text, follow_reasons)
                        answer, follow_up, action = self._finalize_action(answer, None, text, True)
                        self.history.append({"role": "user", "content": text})
                        self.history.append({"role": "assistant", "content": answer})
                        self._trim_history()
                        self.log("VoiceAgent timing: total=%.2fs llm_calls=%d tool_time=%.2fs reply_len=%d follow_up=%s action=%s fast_follow_up=1" % (
                            time.monotonic() - t_start, llm_calls, tool_time, len(answer), follow_up, action))
                        return answer, follow_up, action
                    continue
                answer = str(msg.get("content") or "").strip()
                if not answer:
                    answer = "我没想好怎么回答，请再说一次。"
                follow_up = follow_up or self._looks_like_follow_up(answer)
                action = self._take_pending_action()
                answer, follow_up, action = self._finalize_action(answer, action, text, follow_up)
                self.history.append({"role": "user", "content": text})
                self.history.append({"role": "assistant", "content": answer})
                self._trim_history()
                self.log("VoiceAgent timing: total=%.2fs llm_calls=%d tool_time=%.2fs reply_len=%d follow_up=%s action=%s" % (
                    time.monotonic() - t_start, llm_calls, tool_time, len(answer), follow_up, action))
                return answer, follow_up, action
            self.log("VoiceAgent: tool loop exceeded; returning fallback")
            return "这个问题我想得有点久，请换个说法再试一次。", False, None
        except Exception as e:
            self.log("VoiceAgent error: %s: %s" % (type(e).__name__, str(e)[:200]))
            return "语音助手暂时出错了，请稍后再试。", False, None

def main():
    import argparse
    ap = argparse.ArgumentParser(description="Standalone WatchAgent voice agent (direct LLM)")
    ap.add_argument("--text", default="现在几点了？")
    ap.add_argument("--base-url", default="")
    ap.add_argument("--model", default="")
    ap.add_argument("--api-key", default="")
    ap.add_argument("--credentials", default="")
    args = ap.parse_args()
    agent = VoiceAgent(base_url=args.base_url, model=args.model, api_key=args.api_key,
                       credentials_path=args.credentials)
    print(agent.reply(args.text))


if __name__ == "__main__":
    main()