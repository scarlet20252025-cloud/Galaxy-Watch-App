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
import json
import os
import re
import time
import urllib.error
import urllib.parse
import urllib.request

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

_SYSTEM_PROMPT = """你是手表上的语音助手。请用自然、口语化的简体中文回答，尽量简短（通常 1-3 句，不超过 80 字），不要使用 Markdown、列表、标题或表情符号；数字和单位用口语读法。需要实时天气或准确日期/时间时可以调用工具，其余问题直接回答。不要声称自己是 DSH 或某个会话。如果用户的话不完整、信息不足、可能被误识别，或者你想向用户追问/确认，请先调用 request_follow_up 工具，再提出你的问题；这样手表会在你回答完后自动继续聆听用户的输入。不需要追问时不要调用该工具。"""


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

    def _run_tool(self, name: str, arguments: dict) -> str:
        if name == "get_current_time":
            return self._current_time_text()
        if name == "get_weather":
            return self._get_weather(str(arguments.get("city") or ""))
        if name == "request_follow_up":
            return "已开启语音继续聆听；请在回复中直接向用户提出追问。"
        return "未知工具：%s" % name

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
    def _post_chat(self, messages: list[dict], tools: list[dict]) -> dict:
        body = {
            "model": self.model,
            "messages": messages,
            "tools": tools,
            "tool_choice": "auto",
            "stream": False,
            "temperature": 0.5,
            "max_tokens": 1000,
        }
        req = urllib.request.Request(
            self.base_url + "/chat/completions",
            data=json.dumps(body).encode("utf-8"),
            headers={
                "Authorization": "Bearer " + self.api_key,
                "Content-Type": "application/json",
            },
        )
        try:
            with urllib.request.urlopen(req, timeout=self.timeout) as resp:
                return json.load(resp)
        except urllib.error.HTTPError as e:
            detail = ""
            try:
                detail = e.read().decode("utf-8", "replace")[:200]
            except Exception:
                pass
            raise RuntimeError("LLM HTTP %s: %s" % (e.code, detail))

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

    def reply(self, transcript: str, session_id: str = "") -> str:
        """Answer one user utterance. Never raises; returns fallback text."""
        text, _ = self.reply_ex(transcript, session_id)
        return text

    def reply_ex(self, transcript: str, session_id: str = "") -> tuple[str, bool]:
        """Return (answer, follow_up). follow_up asks the watch to listen again.

        Explicit model control: the model can call the ``request_follow_up``
        tool. As a safety net, a final question (?.?. or common follow-up cues)
        also keeps the microphone open without a new wake word.
        """
        text = (transcript or "").strip()
        if not text:
            return "我没有听清，请再说一次。", False
        t_start = time.monotonic()
        if any(k in text for k in ("清空对话", "重新开始", "忘掉之前", "新话题", "清空记忆")):
            self.history = []
            return "好的，我们重新开始。", False
        if not self.api_key:
            return "语音助手还没有配置模型密钥，请检查 VOICE_AGENT_API_KEY。", False
        tools = self._tool_schemas()
        messages: list[dict] = [
            {"role": "system", "content": _SYSTEM_PROMPT + " 当前本地时间：" + self._current_time_text() + "。"},
        ] + list(self.history) + [{"role": "user", "content": text}]
        llm_calls = 0
        tool_time = 0.0
        follow_up = False
        try:
            for _ in range(3):
                t_llm = time.monotonic()
                msg = self._call_llm(messages, tools)
                llm_calls += 1
                _t_llm_elapsed = time.monotonic() - t_llm
                tool_calls = msg.get("tool_calls") or []
                if tool_calls:
                    messages.append({
                        "role": "assistant",
                        "content": msg.get("content") or "",
                        "tool_calls": tool_calls,
                    })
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
                        self.log("VoiceAgent tool: %s(%.60s) -> %.100s [%.2fs]" % (
                            name, json.dumps(args, ensure_ascii=False), result, time.monotonic() - t_tool))
                        messages.append({
                            "role": "tool",
                            "tool_call_id": call.get("id", ""),
                            "content": result,
                        })
                    continue
                answer = str(msg.get("content") or "").strip()
                if not answer:
                    answer = "我没想好怎么回答，请再说一次。"
                follow_up = follow_up or self._looks_like_follow_up(answer)
                self.history.append({"role": "user", "content": text})
                self.history.append({"role": "assistant", "content": answer})
                self._trim_history()
                self.log("VoiceAgent timing: total=%.2fs llm_calls=%d tool_time=%.2fs reply_len=%d follow_up=%s" % (
                    time.monotonic() - t_start, llm_calls, tool_time, len(answer), follow_up))
                return answer, follow_up
            self.log("VoiceAgent: tool loop exceeded; returning fallback")
            return "这个问题我想得有点久，请换个说法再试一次。", False
        except Exception as e:
            self.log("VoiceAgent error: %s: %s" % (type(e).__name__, str(e)[:200]))
            return "语音助手暂时出错了，请稍后再试。", False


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
