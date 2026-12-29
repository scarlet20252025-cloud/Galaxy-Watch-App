# -*- coding: utf-8 -*-
"""Fast deterministic voice-command parsing for the watch assistant.

`ACTION_SPECS` is the single source of truth for the watch_action allowlist,
its risk level and prompt descriptions.  The standalone VoiceAgent can also
call the LLM tool `watch_action`; common operations are recognized locally so
they work with low latency and without depending on the model.
"""
import json
import re

__all__ = [
    "parse_fast_command", "normalize", "extract_number", "ALLOWED_ACTIONS",
    "ACTION_SPECS", "needs_confirmation", "explicit_intent_ok",
    "validate_watch_action", "APP_ALIASES",
]


def _spec(desc, risk="low", target_hint="", text_hint="", confirm=False,
          explicit_intent=False, category="device"):
    return {
        "desc": desc, "risk": risk, "target_hint": target_hint,
        "text_hint": text_hint, "confirm": confirm,
        "explicit_intent": explicit_intent, "category": category,
    }


# action -> capability metadata.  Keep this in sync with DeviceController.kt
# and the watch_action enum; the prompt is generated from this table.
ACTION_SPECS = {
    # ---- WatchAgent UI / DSH session control
    "navigate": _spec("切换 WatchAgent 页面", "read", "home/back/settings/approvals/diagnostics", category="watchagent"),
    "session_open": _spec("按 id 或标题打开 DSH 会话", "read", "会话 id 或标题关键词", category="watchagent"),
    "session_current": _spec("回到当前 DSH 会话", "read", category="watchagent"),
    "session_new": _spec("新建 DSH 会话", "moderate", "可选：工作区名", category="watchagent"),
    "session_cancel": _spec("停止当前/运行中的 DSH 任务", "moderate", category="watchagent"),
    "session_settings": _spec("打开当前会话的设置页", "read", category="watchagent"),
    "session_rename": _spec("重命名当前会话", "moderate", text_hint="新标题", category="watchagent"),
    "session_pin": _spec("置顶当前会话", "low", category="watchagent"),
    "session_unpin": _spec("取消置顶当前会话", "low", category="watchagent"),
    "session_archive": _spec("归档当前会话", "moderate", category="watchagent"),
    "session_unarchive": _spec("恢复归档当前会话", "low", category="watchagent"),
    "session_effort": _spec("调整当前会话的思考强度", "moderate", "off/low/medium/high/xhigh/max/ultra", category="watchagent"),
    "session_model": _spec("切换当前会话模型", "moderate", "模型 id 或名称", category="watchagent"),
    "session_search": _spec("按关键词筛选会话列表", "read", "关键词，空字符串清除筛选", category="watchagent"),
    "approval_allow": _spec("允许当前待审批项一次", "high", "仅用户亲口说允许/同意/批准时可用", explicit_intent=True, category="watchagent"),
    "approval_deny": _spec("拒绝当前待审批项", "high", "仅用户亲口说拒绝/不允许/驳回时可用", explicit_intent=True, category="watchagent"),
    "wakeword_on": _spec("开启语音唤醒监听", "low", category="watchagent"),
    "wakeword_off": _spec("关闭语音唤醒监听", "low", category="watchagent"),
    "prompt_current": _spec("向当前 DSH 会话发送一条消息", "moderate", text_hint="要发送的内容", category="watchagent"),
    "voice_close": _spec("退出语音助手浮层", "read", category="watchagent"),
    "phone_mode_on": _spec("进入电话模式，与小腕实时通话", "low", category="watchagent"),
    "reconnect": _spec("立即请求 WatchAgent 重新连接网关", "low", category="watchagent"),

    # ---- device / Android controls executed by WatchAgent
    "open_app": _spec("打开手表上的应用", "low", "应用名：天气/音乐/时钟/日历/计算器/三星健康/健康监测/watchagent 等", category="device"),
    "open_system_settings": _spec("打开手表系统设置页（只打开页面，不代替用户修改）", "low", "wifi/bluetooth/sound/display/location/date/apps/battery/storage/accessibility/airplane/nfc/security/developer/unknown_sources/root/watchface", category="device"),
    "media_control": _spec("控制正在播放的媒体", "low", "play/pause/toggle/next/previous/stop", category="device"),
    "volume_up": _spec("调大音量", "low", "stream 可选 assistant/media/alarm", category="device"),
    "volume_down": _spec("调小音量", "low", "stream 可选 assistant/media/alarm", category="device"),
    "volume_set": _spec("把音量调到百分比", "low", "0 到 100；stream 可选 assistant/media/alarm", category="device"),
    "dnd_on": _spec("开启勿扰模式", "low", category="device"),
    "dnd_off": _spec("关闭勿扰模式", "low", category="device"),
    "brightness_set": _spec("把屏幕亮度调到百分比", "low", "0 到 100", category="device"),
    "brightness_up": _spec("调亮屏幕", "low", category="device"),
    "brightness_down": _spec("调暗屏幕", "low", category="device"),
    "torch_on": _spec("打开屏幕手电筒", "low", category="device"),
    "torch_off": _spec("关闭屏幕手电筒", "low", category="device"),
    "torch_toggle": _spec("切换屏幕手电筒", "low", category="device"),
    "alarm_set": _spec("设置闹钟（交给系统时钟应用）", "moderate", "HH:MM，24 小时制", text_hint="可选：标签", category="device"),
    "alarm_show": _spec("打开系统闹钟列表", "read", category="device"),
    "timer_set": _spec("设置计时器（交给系统时钟应用）", "moderate", "秒数", text_hint="可选：标签", category="device"),
}

ALLOWED_ACTIONS = set(ACTION_SPECS)

APP_ALIASES = {
    "天气": "天气", "像素天气": "天气", "天气预报": "天气", "weather": "天气",
    "音乐": "音乐", "网易云音乐": "音乐", "qq音乐": "音乐", "spotify": "音乐", "music": "音乐",
    "时钟": "时钟", "时钟应用": "时钟", "日历": "日历", "计算器": "计算器", "秒表": "秒表",
    "健康": "三星健康", "三星健康": "三星健康", "samsunghealth": "三星健康", "health": "三星健康",
    "健康监测": "健康监测", "shm": "健康监测", "healthmonitor": "健康监测",
    "watchagent": "watchagent", "手表助手": "watchagent", "小腕": "watchagent", "助手": "watchagent",
    "指南针": "指南针", "地图": "地图", "心率": "心率", "睡眠": "睡眠", "录音机": "录音机",
    "电话": "电话", "联系人": "联系人", "信息": "信息", "短信": "短信",
}


def normalize(text: str) -> str:
    text = (text or "").strip()
    text = re.sub(r"[\s\u3000]+", "", text)
    text = text.strip("，。！？、!?.,;；:：")
    return text


def extract_number(text: str):
    m = re.search(r"(\d{1,3})", text or "")
    if not m:
        return None
    try:
        return int(m.group(1))
    except Exception:
        return None


_CN_DIGITS = {"零": 0, "〇": 0, "一": 1, "二": 2, "两": 2, "三": 3, "四": 4,
              "五": 5, "六": 6, "七": 7, "八": 8, "九": 9}


def _cn_num(value: str):
    """Convert small Chinese numerals (0..99) or digits to int; None if invalid."""
    s = (value or "").strip()
    if not s:
        return None
    if s.isdigit():
        return int(s)
    if all(ch in _CN_DIGITS for ch in s):
        n = 0
        for ch in s:
            n = n * 10 + _CN_DIGITS[ch]
        return n
    if "十" in s:
        left, _, right = s.partition("十")
        if (left and left not in _CN_DIGITS) or (right and right not in _CN_DIGITS):
            return None
        tens = _CN_DIGITS.get(left, 1) if left else 1
        ones = _CN_DIGITS.get(right, 0) if right else 0
        return tens * 10 + ones
    return None


def _parse_alarm_time(text: str):
    """Return 'HH:MM' (24h) from a spoken Chinese/clock time in text, else None."""
    pat = re.compile(r"(上午|早上|早晨|凌晨|中午|下午|晚上|傍晚)?\s*"
                     r"([零〇一二两三四五六七八九十\d]{1,3})\s*(?:点|时|:|：)\s*"
                     r"(半|[零〇一二两三四五六七八九十\d]{1,3})?\s*分?")
    for m in pat.finditer(text or ""):
        ampm, hs, ms = m.group(1) or "", m.group(2), m.group(3)
        hour = _cn_num(hs)
        if hour is None or hour > 23:
            continue
        minute = 30 if ms == "半" else (_cn_num(ms) if ms else 0)
        if minute is None or minute > 59:
            continue
        if ampm in ("下午", "晚上", "傍晚") and hour < 12:
            hour += 12
        elif ampm in ("凌晨",) and hour == 12:
            hour = 0
        elif ampm in ("上午", "早上", "早晨") and hour == 12:
            hour = 0
        if 0 <= hour <= 23:
            return "%02d:%02d" % (hour, minute)
    return None


def _parse_duration_seconds(text: str):
    """Parse durations like 10分钟 / 1小时30分钟 / 45秒 into seconds."""
    s = text or ""
    total = 0.0
    found = False
    pat = re.compile(r"(半|[零〇一二两三四五六七八九十\d]+(?:\.\d+)?)\s*(个小时|小时|钟头|分钟|分|秒钟|秒)")
    for m in pat.finditer(s):
        raw, unit = m.group(1), m.group(2)
        if raw == "半":
            value = 0.5
        elif re.fullmatch(r"\d+(?:\.\d+)?", raw):
            value = float(raw)
        else:
            v = _cn_num(raw)
            if v is None:
                continue
            value = float(v)
        if unit in ("个小时", "小时", "钟头"):
            total += value * 3600
        elif unit in ("分钟", "分"):
            total += value * 60
        else:
            total += value
        found = True
    if not found:
        return None
    secs = int(round(total))
    if secs < 1 or secs > 24 * 3600:
        return None
    return secs


_SYSTEM_SETTINGS_PATTERNS = [
    (r"(?:打开|进入|去|调到)?(?:手表|系统)?(?:的)?(?:wifi|wi-fi|无线网络|无线局域网|wlan)(?:设置|设置页|页面|界面)?(?:页|吧)?", "wifi"),
    (r"(?:打开|进入|去|调到)?(?:手表|系统)?(?:的)?蓝牙(?:设置|设置页|页面|界面)?(?:页|吧)?", "bluetooth"),
    (r"(?:打开|进入|去)?(?:手表|系统)?(?:的)?(?:声音|音量|铃声)(?:设置|设置页|页面|界面)?(?:页|吧)?", "sound"),
    (r"(?:打开|进入|去)?(?:手表|系统)?(?:的)?(?:显示|屏幕|亮度)(?:设置|设置页|页面|界面)?(?:页|吧)?", "display"),
    (r"(?:打开|进入|去)?(?:手表|系统)?(?:的)?(?:位置|定位|gps)(?:设置|设置页|页面|界面|信息)?(?:页|吧)?", "location"),
    (r"(?:打开|进入|去)?(?:手表|系统)?(?:的)?(?:日期|时间|日期和时间|日期时间)(?:设置|设置页|页面|界面)?(?:页|吧)?", "date"),
    (r"(?:打开|进入|去)?(?:手表|系统)?(?:的)?(?:应用管理|应用设置|应用程序|应用列表)(?:设置|设置页|页面|界面)?(?:页|吧)?", "apps"),
    (r"(?:打开|进入|去)?(?:手表|系统)?(?:的)?(?:电池设置|电池优化|省电设置|节电模式)(?:设置|设置页|页面|界面)?(?:页|吧)?", "battery"),
    (r"(?:打开|进入|去)?(?:手表|系统)?(?:的)?(?:存储设置|存储空间|储存)(?:设置|设置页|页面|界面)?(?:页|吧)?", "storage"),
    (r"(?:打开|进入|去)?(?:手表|系统)?(?:的)?无障碍(?:设置|设置页|页面|界面)?(?:页|吧)?", "accessibility"),
    (r"(?:打开|进入|去)?(?:手表|系统)?(?:的)?飞行模式(?:设置|设置页|页面|界面)?(?:页|吧)?", "airplane"),
    (r"(?:打开|进入|去)?(?:手表|系统)?(?:的)?nfc(?:设置|设置页|页面|界面)?(?:页|吧)?", "nfc"),
    (r"(?:打开|进入|去)?(?:手表|系统)?(?:的)?(?:安全|安全设置|安全与隐私)(?:设置|设置页|页面|界面)?(?:页|吧)?", "security"),
    (r"(?:打开|进入|去)?(?:手表|系统)?(?:的)?开发者选项(?:设置|设置页|页面|界面)?(?:页|吧)?", "developer"),
    (r"(?:打开|进入|去)?(?:手表|系统)?(?:的)?(?:未知来源|安装未知应用|未知来源应用)(?:设置|设置页|页面|界面)?(?:页|吧)?", "unknown_sources"),
    (r"(?:打开|进入|去)?(?:手表|系统)?(?:的)?(?:免打扰|勿扰)(?:设置|设置页|页面|界面)?(?:页|吧)?", "sound"),
]
_SYSTEM_SETTINGS_RES = [(re.compile(p), t) for p, t in _SYSTEM_SETTINGS_PATTERNS]


def _match_system_settings(t: str):
    low = t.lower()
    for rx, target in _SYSTEM_SETTINGS_RES:
        if rx.fullmatch(low):
            return target
    if re.fullmatch(r"(?:打开|进入|去)?(?:手表的?|系统的?|安卓|android|设备)(?:的)?(?:系统)?设置(?:页|页面|界面)?(?:吧|啊)?", low):
        return "root"
    return None


def _model_list(context) -> list[dict]:
    if not isinstance(context, dict):
        return []
    xs = context.get("models")
    if isinstance(xs, list):
        return [x for x in xs if isinstance(x, dict) and (x.get("id") or x.get("name"))]
    return []


def _find_model(query: str, context):
    q = normalize(query)
    if not q:
        return None
    models = _model_list(context)
    for m in models:
        mid = normalize(str(m.get("id") or ""))
        name = normalize(str(m.get("name") or ""))
        if q == mid or q == name:
            return m
    for m in models:
        mid = normalize(str(m.get("id") or ""))
        name = normalize(str(m.get("name") or ""))
        if (mid and (q in mid or mid in q)) or (name and (q in name or name in q)):
            return m
    return None


def _session_list(context) -> list[dict]:
    if not isinstance(context, dict):
        return []
    xs = context.get("sessions")
    if isinstance(xs, list):
        return [x for x in xs if isinstance(x, dict)]
    return []


def _find_session(query: str, context):
    q = normalize(query)
    if not q:
        return None
    for s in _session_list(context):
        if str(s.get("id", "")) == query.strip():
            return s
    for s in _session_list(context):
        title = str(s.get("title") or "")
        if q in normalize(title) or normalize(title) in q:
            return s
    return None


def _ctx_int(context, key: str, default: int = 0) -> int:
    try:
        return int((context or {}).get(key, default))
    except Exception:
        return default


def _ctx_bool(context, key: str, default=False):
    v = (context or {}).get(key, default)
    return bool(v)


def _perm_denied(context, key: str) -> bool:
    """True only when the watch explicitly reported the permission missing.

    Older watch builds do not send these flags at all; an absent flag means
    unknown, so callers keep the normal wording instead of guessing.
    """
    if not isinstance(context, dict) or key not in context:
        return False
    return context.get(key) is False


def _perm_state(context, key: str) -> str:
    """'denied' / 'granted' / 'unknown' (flag absent, e.g. an older watch APK)."""
    if not isinstance(context, dict) or key not in context:
        return "unknown"
    return "granted" if context.get(key) else "denied"


def _brightness_percent(t: str):
    """Extract an absolute brightness percentage (0-100) from normalized text."""
    m = re.search(r"(?:百分之|百分)([零〇一二两三四五六七八九十百\d]{1,6})", t)
    if m:
        raw = m.group(1)
        if raw in ("百", "一百"):
            return 100
        n = _cn_num(raw)
        if n is not None:
            return max(0, min(100, n))
    m = re.search(
        r"(?:屏幕|显示)?(?:的)?亮度(?:调到|调成|调至|设为|设置到|设置成|设成|设到|改成|改到|到|为|成)?(\d{1,3})(?:%|％)?",
        t,
    )
    if m:
        return max(0, min(100, int(m.group(1))))
    m = re.search(r"(\d{1,3})\s*(?:%|％)", t)
    if m:
        return max(0, min(100, int(m.group(1))))
    if re.search(r"亮度.*(?:一半|半)", t):
        return 50
    return None


def _parse_brightness_command(t: str):
    """Classify a brightness change request as ('set', pct) / ('up', None) /
    ('down', None), or None. Covers natural phrasings so they take the
    deterministic watch action path instead of the LLM opening a settings page.
    """
    about_screen = re.search(r"(?:亮度|屏幕|显示)", t) is not None
    exact_up = ("调亮", "调亮一点", "调亮一些", "亮一点", "亮一些", "太暗了", "太暗", "亮些", "调亮些")
    exact_down = ("调暗", "调暗一点", "调暗一些", "暗一点", "暗一些", "太亮了", "太亮", "暗些", "调暗些")
    exact = t in exact_up or t in exact_down
    if not about_screen and not exact:
        return None
    # Other device controls that may mention "屏幕/显示" in passing.
    if about_screen and re.search(r"(?:音量|声音|铃声|闹钟|定时|媒体|音乐|通话)", t):
        return None
    if exact:
        return ("up", None) if t in exact_up else ("down", None)
    pct = _brightness_percent(t)
    if pct is not None:
        return ("set", pct)
    if re.search(r"(?:最亮|最大|最高|全亮)", t):
        return ("set", 100)
    if re.search(r"(?:最暗|最小|最低|最黑)", t):
        return ("set", 1)
    up_words = ("调亮", "亮一点", "亮一些", "亮些", "太暗", "太黑", "好暗", "好黑", "调高", "调大",
                "提高", "增加", "加亮", "亮起来", "看不清", "不够亮")
    down_words = ("调暗", "暗一点", "暗一些", "暗些", "太亮", "好亮", "刺眼", "调低", "调小", "降低",
                  "减小", "暗下来")
    if any(w in t for w in up_words):
        return ("up", None)
    if any(w in t for w in down_words):
        return ("down", None)
    return None


def needs_confirmation(action: dict) -> bool:
    """Actions that require an explicit second confirmation before executing."""
    if not isinstance(action, dict):
        return False
    act = str(action.get("action") or "")
    if act == "sequence":
        steps = action.get("steps") or []
        return any(needs_confirmation(step) for step in steps if isinstance(step, dict))
    spec = ACTION_SPECS.get(act) or {}
    if spec.get("confirm"):
        return True
    if act == "open_system_settings" and str(action.get("target") or "").lower() in (
        "accessibility", "developer", "unknown_sources", "security", "device_admin"
    ):
        return True
    return False


_ALLOW_INTENT = ("允许", "同意", "批准", "确认允许", "allow", "approve")
_DENY_INTENT = ("拒绝", "不允许", "驳回", "不同意", "别允许", "不要允许", "deny", "拒绝执行")


def explicit_intent_ok(action: dict, user_text: str) -> bool:
    """True if the user's own utterance explicitly authorises a high-impact action."""
    act = str((action or {}).get("action") or "")
    t = normalize(user_text or "")
    if act == "approval_allow":
        if any(p in t for p in _DENY_INTENT):
            return False
        return any(p in t for p in _ALLOW_INTENT)
    if act == "approval_deny":
        return any(p in t for p in _DENY_INTENT)
    return True


def validate_watch_action(action, user_text: str = ""):
    """Validate a watch_action dict before it reaches the watch.

    Returns (action_or_None, error_message_or_None).
    """
    if not isinstance(action, dict):
        return None, "手表动作格式不正确。"
    act = str(action.get("action") or "").strip()
    if act == "sequence":
        steps = action.get("steps")
        if not isinstance(steps, list) or not (1 <= len(steps) <= 6):
            return None, "多步动作格式不正确。"
        cleaned = []
        for step in steps:
            checked, err = validate_watch_action(step, user_text)
            if checked is None:
                return None, err
            cleaned.append(checked)
        action["steps"] = cleaned
        return action, None
    if act not in ALLOWED_ACTIONS:
        return None, "不支持的手表操作：%s" % act
    spec = ACTION_SPECS[act]
    if spec.get("explicit_intent") and user_text:
        if not explicit_intent_ok(action, user_text):
            return None, "这个操作需要用户亲口明确说出允许或拒绝，不能替用户决定。"
    target = str(action.get("target") or "").strip()
    text = str(action.get("text") or "").strip()
    if act == "session_open" and not target:
        return None, "需要告诉我要打开的会话标题或关键词。"
    if act == "session_rename" and not text:
        return None, "需要提供新的会话标题。"
    if act == "prompt_current" and not text:
        return None, "需要提供要发送给当前会话的内容。"
    if act in ("volume_set", "brightness_set"):
        if not re.fullmatch(r"\d{1,3}", target):
            return None, "需要 0 到 100 的百分比。"
        n = int(target)
        if n < 0 or n > 100:
            return None, "百分比需要在 0 到 100 之间。"
        action["target"] = str(n)
    if act in ("volume_up", "volume_down"):
        stream = str(action.get("stream") or "").strip().lower()
        if stream and stream not in ("assistant", "media", "alarm"):
            return None, "音量通道只能是 assistant、media 或 alarm。"
    if act == "open_app" and not target:
        return None, "需要告诉我要打开哪个应用。"
    if act == "open_system_settings":
        target = target.lower()
        allowed = {"root", "wifi", "bluetooth", "sound", "display", "location", "date",
                   "apps", "battery", "storage", "accessibility", "airplane", "nfc",
                   "security", "developer", "unknown_sources", "dnd", "watchface"}
        if target and target not in allowed:
            return None, "不支持打开这个系统设置页：%s" % target
        action["target"] = target or "root"
    if act == "media_control":
        if target not in ("play", "pause", "toggle", "next", "previous", "stop"):
            return None, "媒体控制只能是 play/pause/toggle/next/previous/stop。"
    if act == "alarm_set":
        if not re.fullmatch(r"\d{1,2}:\d{2}", target):
            return None, "闹钟时间需要用 HH:MM 格式。"
        hh, mm = [int(x) for x in target.split(":")]
        if hh > 23 or mm > 59:
            return None, "闹钟时间超出范围。"
    if act == "timer_set":
        if not re.fullmatch(r"\d{1,6}", target):
            return None, "计时器需要秒数。"
        secs = int(target)
        if secs < 1 or secs > 24 * 3600:
            return None, "计时器时长需要在 1 秒到 24 小时之间。"
    return action, None


# ---------------------------------------------------------------- fast parse

def parse_fast_command(text: str, context: dict | None = None):
    """Return (reply, action_dict) when text is a recognized watch command."""
    raw = (text or "").strip()
    t = normalize(raw)
    if not t:
        return None
    low = t.lower()
    ctx = context if isinstance(context, dict) else {}
    has_pending = _ctx_int(ctx, "pending_approvals") > 0
    has_running = _ctx_int(ctx, "running_sessions") > 0
    current_id = str(ctx.get("session_id") or "")

    # ---- status / battery queries (answered from the watch context, no LLM)
    if low in ("电量", "电量多少", "多少电", "还剩多少电", "还有多少电", "剩余电量", "电池电量",
               "查看电量", "看看电量", "手表电量", "还有电吗", "有电吗", "剩多少电", "电量还剩多少"):
        battery = ctx.get("battery")
        charging = _ctx_bool(ctx, "charging", False)
        if battery is None or int(battery) < 0:
            return "我还没拿到电量信息，稍后再试。", None
        if charging:
            return "手表还有 %d%% 电，正在充电。" % int(battery), None
        return "手表还有 %d%% 电，没在充电。" % int(battery), None
    if low in ("在充电吗", "充电了吗", "正在充电吗", "充上电了吗", "充上电没", "手表在充电吗"):
        charging = _ctx_bool(ctx, "charging", False)
        battery = ctx.get("battery")
        if charging:
            b = ("，当前 %d%%" % int(battery)) if isinstance(battery, (int, float)) and battery >= 0 else ""
            return "正在充电" + b + "。", None
        b = ("，当前 %d%%" % int(battery)) if isinstance(battery, (int, float)) and battery >= 0 else ""
        return "现在没在充电" + b + "。", None
    if low in ("连接了吗", "连上了吗", "网关连了吗", "现在什么状态", "状态怎么样", "现在状态", "手表状态"):
        connected = ctx.get("connected")
        conn = str(ctx.get("connection") or "")
        pending = _ctx_int(ctx, "pending_approvals")
        running = _ctx_int(ctx, "running_sessions")
        if connected is False or conn in ("disconnected", "未连接"):
            return "现在没连上网关，打开 WatchAgent 会重连。", None
        bits = ["网关已连接" if connected or conn in ("connected", "已连接") else "网关连接状态未确认"]
        if pending > 0:
            bits.append("%d 项待审批" % pending)
        if running > 0:
            bits.append("%d 个任务运行中" % running)
        return "，".join(bits) + "。", None

    # ---- phone mode (real-time phone-call loop).  Must precede the generic
    # app/session matchers, otherwise "打开电话模式" would be parsed as
    # open_app/session_open and the watch would never enter phone mode.
    if (re.fullmatch(r"(?:进入|打开|开启|启用|切到|切换到)?电话模式(?:吧|啊|呀|啦)?", t)
            or re.fullmatch(r"(?:帮我|给我)?(?:给)?小腕(?:打(?:个|一个)?)?电话(?:吧|啊|呀|啦)?", t)
            or re.fullmatch(r"(?:帮我)?打电话(?:给)?小腕(?:吧|啊|呀|啦)?", t)
            or re.fullmatch(r"(?:帮我)?(?:跟|和|与)小腕(?:通话|打电话|打个电话)(?:吧|啊|呀|啦)?", t)):
        return "好呀，接通啦。", {"action": "phone_mode_on"}
    if (re.fullmatch(r"(?:挂断|挂掉)(?:电话|通话)?(?:吧|啊|呀|啦)?", t)
            or re.fullmatch(r"(?:结束|退出)(?:电话模式|通话)(?:吧|啊|呀|啦)?", t)
            or re.fullmatch(r"(?:不要|别)(?:再)?打了(?:吧|啊|呀|啦)?", t)):
        return "好呀，挂啦。", {"action": "voice_close"}

    # ---- system settings pages (must precede the plain "打开设置" navigation)
    sys_target = _match_system_settings(t)
    if sys_target is not None:
        if sys_target == "root":
            return "好呀，打开系统设置。", {"action": "open_system_settings", "target": "root"}
        label = {
            "wifi": "WiFi", "bluetooth": "蓝牙", "sound": "声音", "display": "显示",
            "location": "位置", "date": "日期和时间", "apps": "应用", "battery": "电池",
            "storage": "存储", "accessibility": "无障碍", "airplane": "飞行模式",
            "nfc": "NFC", "security": "安全", "developer": "开发者选项",
            "unknown_sources": "未知来源", "dnd": "勿扰",
        }.get(sys_target, sys_target)
        return "好呀，打开%s设置。" % label, {"action": "open_system_settings", "target": sys_target}

    # ---- torch / DND / brightness / media / volume(stream) / alarms / timers
    # When the watch reports it lacks the special access these actions need, the
    # spoken reply must say so (and not claim success): the watch side opens the
    # matching permission page for the user and retries on the next command.
    if re.fullmatch(r"(?:打开|开启|开)(?:手电筒|灯)(?:吧|啊)?", t) or t in ("手电筒开", "开手电筒"):
        state = _perm_state(ctx, "overlay")
        if state == "denied":
            return "手电筒要先用悬浮窗权限，我打开了授权页，打开后再说一次。", {"action": "torch_on"}
        reply = "好呀，手电筒亮啦。" if state == "granted" else "好呀，这就打开手电筒。"
        return reply, {"action": "torch_on"}
    if re.fullmatch(r"(?:关闭|关掉|关)(?:手电筒|灯)(?:吧|啊)?", t) or t in ("手电筒关", "关手电筒"):
        state = _perm_state(ctx, "overlay")
        reply = "好呀，手电筒关啦。" if state == "granted" else "好呀，这就关掉手电筒。"
        return reply, {"action": "torch_off"}
    if re.fullmatch(r"(?:手电筒|开关手电筒|手电筒开关)(?:吧|啊)?", t):
        state = _perm_state(ctx, "overlay")
        if state == "denied":
            return "手电筒要先用悬浮窗权限，我打开了授权页，打开后再说一次。", {"action": "torch_toggle"}
        reply = "好呀，切换手电筒。" if state == "granted" else "好呀，这就切换手电筒。"
        return reply, {"action": "torch_toggle"}

    if re.fullmatch(r"(?:打开|开启|启用)(?:免打扰|勿扰|勿扰模式|免打扰模式)(?:吧|啊)?", t):
        state = _perm_state(ctx, "notification_policy_access")
        if state == "denied":
            return "勿扰要先用勿扰模式访问权限，我打开了授权页，打开开关后再叫我一次。", {"action": "dnd_on"}
        reply = "好呀，打开勿扰模式。" if state == "granted" else "好呀，这就打开勿扰模式。"
        return reply, {"action": "dnd_on"}
    if re.fullmatch(r"(?:关闭|关掉|禁用|停用|退出)(?:免打扰|勿扰|勿扰模式|免打扰模式)(?:吧|啊)?", t):
        state = _perm_state(ctx, "notification_policy_access")
        if state == "denied":
            return "勿扰要先用勿扰模式访问权限，我打开了授权页，打开开关后再叫我一次。", {"action": "dnd_off"}
        reply = "好呀，关闭勿扰模式。" if state == "granted" else "好呀，这就关闭勿扰模式。"
        return reply, {"action": "dnd_off"}

    b = _parse_brightness_command(t)
    if b is not None:
        kind, pct = b
        state = _perm_state(ctx, "can_write_settings")
        if kind == "set":
            action = {"action": "brightness_set", "target": str(pct)}
            reply = "好呀，亮度调到百分之%d。" % pct
            if state == "unknown":
                reply = "好呀，这就把亮度调到百分之%d。" % pct
        elif kind == "up":
            action = {"action": "brightness_up"}
            reply = "好呀，调亮屏幕。" if state != "unknown" else "好呀，这就调亮屏幕。"
        else:
            action = {"action": "brightness_down"}
            reply = "好呀，调暗屏幕。" if state != "unknown" else "好呀，这就调暗屏幕。"
        if state == "denied":
            reply = "亮度要先用修改系统设置权限，我打开了授权页，打开开关后再叫我一次。"
        return reply, action

    # media transport controls
    if re.fullmatch(r"(?:播放|继续播放|开始播放)(?:音乐|歌曲|歌)?(?:吧|啊)?", t) or t in ("继续放",):
        return "好呀，播放。", {"action": "media_control", "target": "play"}
    if re.fullmatch(r"(?:暂停|暂停播放|暂停音乐|音乐暂停)(?:吧|啊)?", t):
        return "好呀，暂停。", {"action": "media_control", "target": "pause"}
    if re.fullmatch(r"(?:下一首|下一曲|下一首歌|切歌|下一首歌曲)(?:吧|啊)?", t):
        return "好呀，下一首。", {"action": "media_control", "target": "next"}
    if re.fullmatch(r"(?:上一首|上一曲|上一首歌|上一首歌曲)(?:吧|啊)?", t):
        return "好呀，上一首。", {"action": "media_control", "target": "previous"}
    if re.fullmatch(r"(?:停止播放|停止音乐|关闭音乐|停止放歌)(?:吧|啊)?", t):
        return "好呀，停止播放。", {"action": "media_control", "target": "stop"}

    # media stream volume (spoken reply stays on the hidden assistant stream by default)
    media_stream = any(k in t for k in ("媒体音量", "音乐音量", "播放音量", "媒体声音"))
    if media_stream:
        if re.search(r"(?:大一点|大点|调大|增大|大一些|大声点|调高)", t) or t in ("媒体音量大", "音乐音量大"):
            return "好呀，调大媒体音量。", {"action": "volume_up", "stream": "media"}
        if re.search(r"(?:小一点|小点|调小|减小|小一些|小声点|调低)", t) or t in ("媒体音量小", "音乐音量小"):
            return "好呀，调小媒体音量。", {"action": "volume_down", "stream": "media"}
        m = re.search(r"(\d{1,3})(?:%|％)?", t)
        if m:
            n = min(100, max(0, int(m.group(1))))
            return "好呀，媒体音量调到百分之%d。" % n, {"action": "volume_set", "target": str(n), "stream": "media"}
        if t in ("静音", "媒体静音", "音乐静音", "关闭媒体声音"):
            return "好呀，媒体音量静音。", {"action": "volume_set", "target": "0", "stream": "media"}

    # alarms
    if t in ("打开闹钟", "查看闹钟", "看看闹钟", "闹钟") or ("闹钟" in t and re.search(r"(?:打开|查看|看看|闹钟列表|闹钟页)", t) and not re.search(r"(?:定|设|设置|设个|定个|叫醒)", t)):
        return "好呀，打开闹钟。", {"action": "alarm_show"}
    if "闹钟" in t and re.search(r"(?:定|设|设置|设个|定个|叫醒|开个)", t):
        hm = _parse_alarm_time(t)
        if hm:
            return "好呀，设置 %s 的闹钟。" % hm, {"action": "alarm_set", "target": hm}
        return "要设几点的闹钟呀？说个“七点半”就行。", None
    if re.search(r"(?:计时器|倒计时|计时|定时)", t):
        secs = _parse_duration_seconds(t)
        if secs:
            if secs % 3600 == 0:
                label = "%d 小时" % (secs // 3600)
            elif secs % 60 == 0:
                label = "%d 分钟" % (secs // 60)
            else:
                label = "%d 秒" % secs
            return "好呀，计时%s。" % label, {"action": "timer_set", "target": str(secs)}
        if re.fullmatch(r"(?:打开|查看|看看)(?:计时器|计时|定时器)(?:吧|啊)?", t) or t in ("计时器", "倒计时"):
            return "好呀，打开时钟。", {"action": "open_app", "target": "时钟"}
        if re.search(r"(?:取消|关闭|停止)(?:计时器|倒计时|计时)", t):
            return "计时器需要在时钟应用里停止，我帮你打开时钟。", {"action": "open_app", "target": "时钟"}

    # ---- navigation
    if re.fullmatch(r"(?:回到|回|打开|去)?(首页|主页|主界面|会话列表|会话页)", t) or t in ("回首页", "回主页", "返回首页", "返回主页"):
        return "好呀，回到首页。", {"action": "navigate", "target": "home"}
    if re.fullmatch(r"(返回|返回上一页|后退|上一页)(吧|啊)?", t):
        return "好呀，返回。", {"action": "navigate", "target": "back"}
    if re.fullmatch(r"(打开|去|进入|查看|看看|看)?(系统)?(诊断|诊断页|诊断信息|关于与诊断)(页)?(吧|啊)?", t) or t in ("打开诊断", "诊断"):
        return "好呀，打开诊断。", {"action": "navigate", "target": "diagnostics"}
    if re.fullmatch(r"(打开|去|进入|跳到)?(系统)?设置(页)?", t) or t in ("打开连接设置", "连接设置"):
        return "好呀，打开设置。", {"action": "navigate", "target": "settings"}
    if re.fullmatch(r"(打开|去|进入|查看|看看|看)?(待审批|审批中心|审批列表|审批)(页)?", t):
        return "好呀，打开审批。", {"action": "navigate", "target": "approvals"}

    # ---- approvals
    if re.fullmatch(r"(允许|允许一次|同意|批准|确认允许)(吧|啊|这一次|这次)?", t):
        if not has_pending:
            return "现在没有待审批的事项。", None
        return "好呀，允许这一次。", {"action": "approval_allow"}
    if re.fullmatch(r"(拒绝|不允许|驳回|不同意|不同意执行)(吧|啊|这一次|这次)?", t):
        if not has_pending:
            return "现在没有待审批的事项。", None
        return "好呀，已拒绝。", {"action": "approval_deny"}

    # ---- reconnect
    if re.fullmatch(r"(?:重新|立刻|马上|帮我)?(?:连接|重连|刷新连接|刷新状态|同步状态|重新刷新)(?:一下|吧|啊)?", t) or t in ("重连", "重新连接", "刷新连接", "刷新状态"):
        return "好呀，正在重新连接。", {"action": "reconnect"}

    # ---- session lifecycle
    m = re.match(r"(?:在)?工作区(.+?)(?:里|中|下)?(?:新建|创建|开)(?:一个|个)?(?:新的?)?(?:会话|对话)(吧|啊)?$", t)
    if m:
        ws = m.group(1).strip("：: ")
        if ws:
            return "好呀，在工作区%s新建会话。" % ws, {"action": "session_new", "target": ws}
    if re.fullmatch(r"(新建|创建|开)(一个|个)?(?:新的?)?(?:会话|对话)(吧|啊)?", t):
        return "好呀，新建一个会话。", {"action": "session_new"}
    if re.fullmatch(r"(停止|停下|停一下|停止生成|停止任务|停止当前任务|取消当前任务)(吧|啊)?", t):
        if not has_running:
            return "现在没有正在运行的任务。", None
        return "好呀，停止当前任务。", {"action": "session_cancel"}

    # ---- model switching
    m = re.match(r"(?:把)?(?:当前)?(?:会话)?(?:模型)(?:切换|换|改|调|设置)(?:到|为|成|成模型)?(.+)$", t)
    if not m:
        m = re.match(r"(?:切换|换|更改|更换)(?:当前)?(?:会话)?模型(?:到|为|成)?(.+)$", t)
    if m:
        q = m.group(1).strip("：: ")
        if not current_id:
            return "现在不在会话里，请先打开一个会话。", None
        if not q:
            return "要切换到哪个模型？", None
        models = _model_list(ctx)
        if not models:
            return "还没拿到模型列表，先打开一次会话设置里的模型列表吧。", None
        hit = _find_model(q, ctx)
        if hit is None:
            return "没有找到模型「%s」，可以说出更完整的模型名。" % q, None
        name = str(hit.get("name") or hit.get("id") or q)
        return "好呀，把当前会话模型切换到%s。" % name, {
            "action": "session_model",
            "target": str(hit.get("id") or ""),
            "provider": str(hit.get("provider") or ""),
            "name": name,
        }

    # ---- reasoning effort
    m = re.search(r"(?:思考|推理)?(?:强度|深度|力度|努力程度)(?:调到|设为|设置到|设置成|改成|换到|到)?(关闭|最低|低|均衡|中|高|更高|最高|极致)", t)
    if m:
        label = m.group(1)
        code = {"关闭": "off", "最低": "low", "低": "low", "均衡": "medium", "中": "medium",
                "高": "high", "更高": "xhigh", "最高": "max", "极致": "ultra"}.get(label, "")
        if not code:
            return None
        if not current_id:
            return "现在不在会话里，请先打开一个会话。", None
        return "好呀，思考强度调到%s。" % label, {"action": "session_effort", "target": code}

    # ---- current session management
    m = re.match(r"(?:把)?(?:当前)?(?:会话|对话)(?:重命名为|重命名成|重命名|改名为|改名成|改名|名字改成|命名为|改成)(.+)$", t)
    if not m:
        m = re.match(r"(?:重命名为|重命名|改名为|改名)(?:当前)?(?:会话|对话)?(?:为|成)?(.+)$", t)
    if m:
        title = m.group(1).strip("：: ")
        if not current_id:
            return "现在不在会话里，请先打开一个会话。", None
        if not title:
            return "要改成什么名字？", None
        return "好呀，把当前会话改名为%s。" % title, {"action": "session_rename", "text": title}
    if re.fullmatch(r"(?:把)?(?:当前)?(?:会话|对话)置顶(吧|啊)?", t) or re.fullmatch(r"置顶(?:当前)?(?:会话|对话)(吧|啊)?", t):
        if not current_id:
            return "现在不在会话里，请先打开一个会话。", None
        return "好呀，置顶当前会话。", {"action": "session_pin"}
    if re.fullmatch(r"(?:取消|解除)(?:当前)?(?:会话|对话)?置顶(?:当前)?(?:会话|对话)?(吧|啊)?", t) or re.fullmatch(r"(?:把)?(?:当前)?(?:会话|对话)(?:取消|解除)置顶(?:当前)?(?:会话|对话)?(吧|啊)?", t):
        if not current_id:
            return "现在不在会话里，请先打开一个会话。", None
        return "好呀，取消置顶。", {"action": "session_unpin"}
    if re.fullmatch(r"(?:把)?(?:当前)?(?:会话|对话)归档(吧|啊)?", t) or re.fullmatch(r"归档(?:当前)?(?:会话|对话)(吧|啊)?", t):
        if not current_id:
            return "现在不在会话里，请先打开一个会话。", None
        return "好呀，归档当前会话。", {"action": "session_archive"}
    if re.fullmatch(r"(?:恢复归档|取消归档|恢复)(?:当前)?(?:会话|对话)?(吧|啊)?", t) or re.fullmatch(r"(?:把)?(?:当前)?(?:会话|对话)(?:恢复归档|取消归档)(吧|啊)?", t):
        if not current_id:
            return "现在不在会话里，请先打开一个会话。", None
        return "好呀，恢复归档。", {"action": "session_unarchive"}
    if re.fullmatch(r"(打开)?(当前)?(会话设置|聊天设置)(吧|啊)?", t):
        if not current_id:
            return "现在不在会话里，请先打开一个会话。", None
        return "好呀，打开当前会话设置。", {"action": "session_settings"}
    if re.fullmatch(r"(打开|回到|查看|看看)?当前会话(吧|啊)?", t):
        if not current_id:
            return "现在不在会话里，请先说出要打开的会话标题。", None
        return "好呀，回到当前会话。", {"action": "session_current"}

    # ---- wake word / volume / close
    if re.fullmatch(r"(打开|开启|启用)(语音)?唤醒(词)?(吧|啊)?", t):
        return "好呀，打开语音唤醒。", {"action": "wakeword_on"}
    if re.fullmatch(r"(关闭|停用|禁用|关掉)(语音)?唤醒(词)?(吧|啊)?", t):
        return "好呀，关闭语音唤醒。", {"action": "wakeword_off"}
    if re.fullmatch(r"(音量|声音)?(大一点|大点|调大|增大|大一些|大声点)(音量)?(吧|啊)?", t) or t in ("大声点", "大点声"):
        return "好呀，调大啦。", {"action": "volume_up"}
    if re.fullmatch(r"(音量|声音)?(小一点|小点|调小|减小|小一些|小声点)(音量)?(吧|啊)?", t) or t in ("小声点", "小点声"):
        return "好呀，调小啦。", {"action": "volume_down"}
    if re.fullmatch(r"(静音|闭嘴|别说话|安静|把声音关掉|关闭声音)(吧|啊)?", t):
        return "好呀，已静音。", {"action": "volume_set", "target": "0"}
    if re.fullmatch(r"(取消静音|恢复声音|恢复音量|打开声音)(吧|啊)?", t):
        return "好呀，恢复音量。", {"action": "volume_set", "target": "50"}
    m = re.match(r"(音量|声音)(调到|设为|设置到|设置成|到)?(\d{1,3})(%|格|％)?", t)
    if m:
        n = extract_number(m.group(3))
        if n is not None:
            return "好呀，音量调到百分之%d。" % min(100, max(0, n)), {"action": "volume_set", "target": str(min(100, max(0, n)))}
    if re.fullmatch(r"(退出语音|关闭语音|关闭助手|退出助手|结束语音|退出|关闭|结束)(吧|啊)?", t):
        return "好呀，退出。", {"action": "voice_close"}

    # ---- prompt current session
    m = re.match(r"(?:跟|对|给)?(?:当前)?(?:会话|对话)(?:说|发送|发|告诉它|告诉)(.+)$", t)
    if m:
        text_out = m.group(1).strip("：: ")
        if not text_out:
            return None
        if not current_id:
            return "现在不在会话里，请先打开一个会话。", None
        return "好呀，发给当前会话。", {"action": "prompt_current", "text": text_out}
    m = re.match(r"(?:帮我)?(?:发送|发)到(?:当前)?(?:会话|对话)(.+)$", t)
    if m:
        text_out = m.group(1).strip("：: ")
        if text_out:
            if not current_id:
                return "现在不在会话里，请先打开一个会话。", None
            return "好呀，发给当前会话。", {"action": "prompt_current", "text": text_out}

    # ---- filter the session list by a keyword
    if re.fullmatch(r"(?:清除|取消|清空)(?:会话)?(?:搜索|筛选)(?:结果|条件)?(?:吧|啊)?", t) or t in ("清除筛选", "取消筛选"):
        return "好呀，清除会话筛选。", {"action": "session_search", "target": ""}
    # Only explicit session-filter wording is handled here.  Plain “搜索广州天气”
    # / “搜索 DeepSeek” must fall through to the voice agent's web_search tool.
    m = (re.match(r"(?:搜索|查找)会话(.+?)(?:的会话)?$", t)
         or re.match(r"(?:筛选)(.+?)(?:的会话)?$", t)
         or re.match(r"(?:找一下|找找)(.+?)(?:的会话)$", t))
    if m:
        q = re.sub(r"^(?:关于|有关)", "", m.group(1).strip("：: "))
        if q and q not in ("设置", "审批", "待审批", "首页"):
            return "好呀，筛选包含「%s」的会话。" % q, {"action": "session_search", "target": q}

    # ---- open a session and send it a message in one utterance
    m = re.match(
        r"^(?:打开|切换到|切到|进入)(?:会话)?(.+?)(?:会话)?[，,、]?\s*(?:然后|并且|并|再|接着|顺便)?\s*"
        r"(?:跟它说|对它说|告诉它|给它说|通知它|发送|说)(.+)$", t)
    if m:
        q = m.group(1).strip("：: ，,")
        body = m.group(2).strip("：: ，,")
        if q and body and q not in ("设置", "审批", "待审批", "首页") and \
                not re.match(r"^(?:系统|手表|wifi|蓝牙|显示|声音|位置|开发者|无障碍|天气|音乐|闹钟)", q, re.I):
            hit = _find_session(q, ctx)
            target = str(hit.get("id")) if hit is not None else q
            return "好呀，打开会话并发出去啦。", {
                "action": "sequence",
                "steps": [
                    {"action": "session_open", "target": target},
                    {"action": "prompt_current", "text": body},
                ],
            }

    # ---- open known apps by name
    m = re.match(r"^(?:打开|启动|运行|进入|去)(?:一下)?(?:手表上的?|系统)?(?:应用|app|App)?(.+)$", t)
    if m:
        q = m.group(1).strip("：: ")
        key = q.lower()
        if key in APP_ALIASES:
            target = APP_ALIASES[key]
            return "好呀，打开%s。" % q, {"action": "open_app", "target": target}
        if key.endswith("应用") and key[:-2] in APP_ALIASES:
            target = APP_ALIASES[key[:-2]]
            return "好呀，打开%s。" % q[:-2], {"action": "open_app", "target": target}

    # ---- open a session by title/query
    m = re.match(r"(?:打开|切换到|切到|进入)(?:会话)?(.+?)(?:会话)?(?:吧|啊)?$", t)
    if m:
        q = m.group(1).strip("：: ")
        if q and q not in ("设置", "审批", "待审批", "首页"):
            hit = _find_session(q, ctx)
            if hit is not None:
                return "好呀，打开%s。" % (hit.get("title") or "会话"), {"action": "session_open", "target": str(hit.get("id") or q)}
            if _session_list(ctx):
                return "没找到叫「%s」的会话，请说更完整的标题。" % q, None
            return "好呀，打开%s。" % q, {"action": "session_open", "target": q}
    return None
