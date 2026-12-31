# -*- coding: utf-8 -*-
"""Fast deterministic voice-command parsing for the watch assistant.

`ACTION_SPECS` is the single source of truth for the watch_action allowlist,
its risk level and prompt descriptions.  The standalone VoiceAgent can also
call the LLM tool `watch_action`; common operations are recognized locally so
they work with low latency and without depending on the model.
"""
import difflib
import json
import re
import time

# 手表端支持的音量通道：assistant 是应用内语音助手增益，其余是 Android AudioManager 流。
VOLUME_STREAMS = ("assistant", "media", "system", "ring", "notification", "alarm", "voice_call")

__all__ = [
    "parse_fast_command", "normalize", "extract_number", "ALLOWED_ACTIONS",
    "ACTION_SPECS", "needs_confirmation", "explicit_intent_ok",
    "validate_watch_action", "APP_ALIASES", "VOLUME_STREAMS",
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
    "phone_hangup": _spec("在电话模式里先说完告别，再挂断通话", "moderate", category="watchagent"),
    "phone_proactive_on": _spec("开启电话模式长时间安静后的主动搭话/话题", "low", category="watchagent"),
    "phone_proactive_off": _spec("关闭电话模式主动搭话，保持安静聆听", "low", category="watchagent"),
    "announce_on": _spec("开启小腕语音播报通知（提醒/健康/原生通知由小腕念出）", "low", category="watchagent"),
    "announce_off": _spec("关闭小腕语音播报通知", "low", category="watchagent"),
    "reconnect": _spec("立即请求 WatchAgent 重新连接网关", "low", category="watchagent"),

    # ---- device / Android controls executed by WatchAgent
    "open_app": _spec("打开手表上的应用", "low", "应用名：天气/音乐/时钟/日历/计算器/三星健康/健康监测/watchagent 等", category="device"),
    "open_system_settings": _spec("打开手表系统设置页（只打开页面，不代替用户修改）", "low", "wifi/bluetooth/sound/display/location/date/apps/battery/storage/accessibility/airplane/nfc/security/developer/unknown_sources/root/watchface/notification_access/health_connect", category="device"),
    "media_control": _spec("控制正在播放的媒体", "low", "play/pause/toggle/next/previous/stop", category="device"),
    "music_play": _spec("用网易云音乐手表版按歌名搜索并播放", "low", "歌名，最好带歌手；例如“晴天 周杰伦”", category="device"),
    "amap_navigate": _spec("用高德地图手表版搜索目的地并开始导航（步行或骑行）", "low", "目的地名称；mode=walk/ride（默认 walk）", category="device"),
    "volume_up": _spec("调大音量", "low", "stream 可选 assistant/media/system/ring/notification/alarm/voice_call；assistant=语音助手播报增益（含“说话大声/小声”），media=媒体，system=系统，ring=铃声，notification=通知，alarm=闹钟，voice_call=通话", category="device"),
    "volume_down": _spec("调小音量", "low", "stream 可选 assistant/media/system/ring/notification/alarm/voice_call；assistant=语音助手播报增益（含“说话大声/小声”），media=媒体，system=系统，ring=铃声，notification=通知，alarm=闹钟，voice_call=通话", category="device"),
    "volume_set": _spec("把音量调到百分比", "low", "0 到 100；stream 可选 assistant/media/system/ring/notification/alarm/voice_call；assistant=语音助手播报增益（含“说话大声/小声”），media=媒体，system=系统，ring=铃声，notification=通知，alarm=闹钟，voice_call=通话", category="device"),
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
    # ---- health data / monitoring / reminders
    "health_refresh": _spec("让手表重新读取最新健康数据（心率、步数、睡眠等）", "low", category="health"),
    "health_monitor_on": _spec("开启 WatchAgent 后台健康监测与主动提醒（低电量、久坐、心率异常等）", "low", category="health"),
    "health_monitor_off": _spec("关闭 WatchAgent 后台健康监测与主动提醒", "low", category="health"),
    "health_rule_set": _spec("设置健康提醒规则阈值", "low", "rule=hr_high/hr_low/battery_low/sedentary/step_goal，value=整数", text_hint="范围：hr_high 60-220、hr_low 30-100、battery_low 5-50、sedentary 15-480 分钟、step_goal 500-50000", category="health"),
    "reminder_set": _spec("设置一次性或每天的提醒", "moderate", "target=HH:MM（24 小时制，可选，与 delay_sec 二选一）", text_hint="提醒内容 1-80 字；delay_sec=60-86400 秒；repeat=once/daily（默认 once，相对延迟只能 once）", category="device"),
    "reminder_cancel": _spec("取消提醒（按关键词或 id；all/全部=取消全部）", "low", "提醒文本关键词或 id；all/全部 表示全部取消", category="device"),
    "sleep_log": _spec("记录用户告知的昨晚睡眠时长（手动睡眠）", "low", "minutes 睡眠分钟数（30-1440）", text_hint="可选：就寝-起床时间，如 23:30-07:00", category="health"),
}

ALLOWED_ACTIONS = set(ACTION_SPECS)

APP_ALIASES = {
    "天气": "天气", "像素天气": "天气", "天气预报": "天气", "weather": "天气",
    "音乐": "音乐", "网易云音乐": "网易云音乐", "网易云": "网易云音乐", "云音乐": "网易云音乐", "qq音乐": "音乐", "spotify": "音乐", "music": "音乐",
    "时钟": "时钟", "时钟应用": "时钟", "日历": "日历", "计算器": "计算器", "秒表": "秒表",
    "健康": "三星健康", "三星健康": "三星健康", "samsunghealth": "三星健康", "health": "三星健康",
    "健康监测": "健康监测", "shm": "健康监测", "healthmonitor": "健康监测",
    "watchagent": "watchagent", "手表助手": "watchagent", "小腕": "watchagent", "助手": "watchagent",
    "指南针": "指南针", "地图": "高德地图", "高德": "高德地图", "高德地图": "高德地图", "amap": "高德地图", "gaode": "高德地图",
    "心率": "心率", "睡眠": "睡眠", "录音机": "录音机",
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
    (r"(?:打开|进入|去)(?:手表|系统)?(?:的)?设置(?:里|中|里面|中的)?(?:的)?(?:声音|音量|铃声)(?:设置|设置页|页面|界面)?(?:页|吧)?", "sound"),
    (r"(?:打开|进入|去)?(?:手表|系统)?(?:的)?(?:声音|音量|铃声)(?:设置|设置页|页面|界面)?(?:页|吧)?", "sound"),
    (r"(?:打开|进入|去)?(?:手表|系统)?(?:的)?(?:显示|屏幕|亮度)(?:设置|设置页|页面|界面)?(?:页|吧)?", "display"),
    (r"(?:打开|进入|去)?(?:手表|系统)?(?:的)?(?:位置|定位|gps)(?:设置|设置页|页面|界面|信息)?(?:页|吧)?", "location"),
    (r"(?:打开|进入|去)?(?:手表|系统)?(?:的)?(?:日期|时间|日期和时间|日期时间)(?:设置|设置页|页面|界面)?(?:页|吧)?", "date"),
    (r"(?:打开|进入|去)?(?:手表|系统)?(?:的)?(?:应用管理|应用设置|应用程序|应用列表)(?:设置|设置页|页面|界面)?(?:页|吧)?", "apps"),
    (r"(?:打开|进入|去)?(?:手表|系统)?(?:的)?(?:电池设置|电池优化|省电设置|节电模式)(?:设置|设置页|页面|界面)?(?:页|吧)?", "battery"),
    (r"(?:(?:打开|进入|去)(?:手表|系统)?(?:的)?(?:存储设置|存储空间|储存)(?:设置|设置页|页面|界面)?(?:页|吧)?)|(?:(?:存储设置|储存设置)(?:设置|设置页|页面|界面)?(?:页|吧)?)", "storage"),
    (r"(?:打开|进入|去)?(?:手表|系统)?(?:的)?无障碍(?:设置|设置页|页面|界面)?(?:页|吧)?", "accessibility"),
    (r"(?:打开|进入|去)?(?:手表|系统)?(?:的)?飞行模式(?:设置|设置页|页面|界面)?(?:页|吧)?", "airplane"),
    (r"(?:打开|进入|去)?(?:手表|系统)?(?:的)?nfc(?:设置|设置页|页面|界面)?(?:页|吧)?", "nfc"),
    (r"(?:打开|进入|去)?(?:手表|系统)?(?:的)?(?:安全|安全设置|安全与隐私)(?:设置|设置页|页面|界面)?(?:页|吧)?", "security"),
    (r"(?:打开|进入|去)?(?:手表|系统)?(?:的)?开发者选项(?:设置|设置页|页面|界面)?(?:页|吧)?", "developer"),
    (r"(?:打开|进入|去)?(?:手表|系统)?(?:的)?(?:未知来源|安装未知应用|未知来源应用)(?:设置|设置页|页面|界面)?(?:页|吧)?", "unknown_sources"),
    (r"(?:打开|进入|去)?(?:手表|系统)?(?:的)?(?:免打扰|勿扰)(?:设置|设置页|页面|界面)?(?:页|吧)?", "sound"),
    (r"(?:打开|进入|去|开启|启用)?(?:手表|系统)?(?:的)?(?:通知使用权|通知访问权限|通知使用权设置|通知访问|通知使用权页)(?:设置|设置页|页面|界面)?(?:页|吧)?", "notification_access"),
    (r"(?:打开|进入|去|查看|管理)?(?:手表|系统)?(?:的)?(?:健康连接|health\s*connect|健康权限|健康数据权限)(?:设置|设置页|页面|界面)?(?:页|吧)?", "health_connect"),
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


_SESSION_CONFIDENT = 0.74
_SESSION_MARGIN = 0.10
_SESSION_CANDIDATE = 0.45


def _clean_session_query(query: str) -> str:
    """Strip spoken filler around a session title before matching."""
    q = normalize(query)
    q = re.sub(r"^(?:关于|有关)", "", q)
    prev = None
    while q and q != prev:
        prev = q
        q = re.sub(r"(?:的那一个|的那个|那一个|这一个|那个|这个|的)?(?:会话|对话)$", "", q)
        q = re.sub(r"(?:的那一个|的那个|那一个|这一个|那个|这个)$", "", q)
        q = q.strip("的")
    q = re.sub(r"^(?:一下|关于|有关|那个|这个|那一个|这一个)", "", q)
    q = re.sub(r"(?:吧|啊|呀|啦|呢)$", "", q)
    return q.strip("：:，,。、 ")


def _session_terms(text: str):
    """Split a normalized query into ASCII tokens and CJK bigrams."""
    ascii_terms = re.findall(r"[a-z0-9]+", text or "")
    cjk_runs = re.findall(r"[一-龥]+", text or "")
    cjk_terms = []
    for run in cjk_runs:
        if len(run) <= 2:
            cjk_terms.append(run)
        else:
            cjk_terms.extend(run[i:i + 2] for i in range(len(run) - 1))
    return ascii_terms, cjk_terms


def _session_match_score(query: str, session: dict) -> float:
    """0..1 relevance of one directory entry for a spoken session query.

    Exact id/title hits score 1.0.  Containment stays in the high 0.8s.  Partial
    keyword overlap (CJK bigrams and ASCII tokens, tolerating transposed
    acronyms such as RVC <-> RCV) tops out lower, so several loose matches stay
    ambiguous and the caller asks the user instead of guessing.
    """
    if not isinstance(session, dict):
        return 0.0
    raw_q = str(query or "").strip()
    qn = _clean_session_query(query).lower()
    if not qn:
        return 0.0
    sid_raw = str(session.get("id") or "").strip()
    if raw_q == sid_raw or (sid_raw and qn == normalize(sid_raw).lower()):
        return 1.0
    sid = normalize(sid_raw).lower()
    title = str(session.get("title") or "")
    tn = normalize(title).lower()
    if not tn:
        return 0.86 if (len(qn) >= 6 and qn in sid) else 0.0
    if qn == tn:
        return 1.0
    score = 0.0
    if qn in tn:
        score = max(score, 0.84 + 0.10 * len(qn) / max(len(tn), 1))
    elif tn in qn:
        score = max(score, 0.82 + 0.10 * len(tn) / max(len(qn), 1))
    else:
        ratio = difflib.SequenceMatcher(None, qn, tn).ratio()
        score = max(score, 0.62 * ratio)
    q_ascii, q_cjk = _session_terms(qn)
    t_ascii_all = re.findall(r"[a-z0-9]+", tn)
    t_ascii_set = set(t_ascii_all)
    t_letter_canons = set(
        "".join(sorted(re.sub(r"[^a-z]", "", token)))
        for token in t_ascii_all if re.search(r"[a-z]", token)
    )
    terms = []
    for term in q_ascii:
        if term in t_ascii_set:
            terms.append(1.0)
        elif len(term) >= 2 and "".join(sorted(term)) in t_letter_canons:
            # ASR / typo transposition: RVC <-> RCV.
            terms.append(0.7)
        else:
            best = max((difflib.SequenceMatcher(None, term, token).ratio()
                        for token in t_ascii_all), default=0.0)
            terms.append(0.6 if best >= 0.75 else 0.0)
    for gram in q_cjk:
        terms.append(1.0 if gram in tn else 0.0)
    if terms:
        coverage = sum(terms) / len(terms)
        if coverage > 0:
            score = max(score, 0.42 + 0.50 * coverage)
    workspace = normalize(str(session.get("workspace") or "")).lower()
    if workspace and (qn == workspace or (len(qn) >= 2 and qn in workspace)):
        score = max(score, 0.80)
    if len(qn) >= 6 and qn in sid:
        score = max(score, 0.86)
    return round(min(score, 1.0), 4)


def _rank_sessions(query: str, context, limit=None):
    """Return [(score, index, session)] sorted by relevance (best first)."""
    q = _clean_session_query(query)
    sessions = _session_list(context)
    if not q or not sessions:
        return []
    scored = []
    for idx, session in enumerate(sessions):
        score = _session_match_score(q, session)
        if score >= _SESSION_CANDIDATE:
            scored.append((score, idx, session))
    scored.sort(key=lambda item: (-item[0], item[1]))
    if limit is not None:
        scored = scored[:limit]
    return scored


def _find_sessions(query: str, context, limit: int = 3):
    """Ranked candidate sessions from the watch directory (may be several)."""
    return [s for _score, _idx, s in _rank_sessions(query, context, limit=limit)]


def _lookup_session(query: str, context) -> dict:
    """Resolve a query against context.sessions.

    ``unique`` is only set for a single confident hit; loose/close candidates
    stay in ``candidates`` so callers can ask the user instead of picking the
    first one.  ``has_catalog`` is False on older watches that send no
    directory at all (the old behavior is kept by the caller).
    """
    catalog = _session_list(context)
    q = _clean_session_query(query)
    lookup = {"has_catalog": bool(catalog), "query": q, "unique": None,
              "candidates": [], "ranked": []}
    if not catalog or not q:
        return lookup
    ranked = _rank_sessions(q, context)
    lookup["ranked"] = ranked
    lookup["candidates"] = [s for _score, _idx, s in ranked[:3]]
    if ranked:
        best_score = ranked[0][0]
        if (best_score >= _SESSION_CONFIDENT and
                (len(ranked) == 1 or best_score - ranked[1][0] >= _SESSION_MARGIN)):
            lookup["unique"] = ranked[0][2]
    return lookup


def _find_session(query: str, context):
    """Backward-compatible single-hit lookup; None when missing/ambiguous."""
    return _lookup_session(query, context).get("unique")


def _session_candidates_text(candidates, limit: int = 3) -> str:
    """Short numbered candidate list for a spoken follow-up."""
    parts = []
    for i, session in enumerate((candidates or [])[:limit], 1):
        title = str(session.get("title") or session.get("id") or "未命名会话").strip()
        if len(title) > 16:
            title = title[:15] + "…"
        workspace = str(session.get("workspace") or "").strip()
        if workspace and workspace != title:
            if len(workspace) > 10:
                workspace = workspace[:9] + "…"
            title = "%s（%s）" % (title, workspace)
        parts.append("%d. %s" % (i, title))
    return "；".join(parts)


def _session_guidance_reply(query: str, lookup: dict, kind: str = "open"):
    """Spoken follow-up when the directory cannot pinpoint one session."""
    if not lookup.get("has_catalog") or lookup.get("unique") is not None:
        return None
    q = lookup.get("query") or _clean_session_query(query) or query
    candidates = lookup.get("candidates") or []
    ranked = lookup.get("ranked") or []
    best = ranked[0][0] if ranked else 0.0
    if candidates and best >= _SESSION_CONFIDENT:
        lead = "找到几个相近的会话" if kind == "open" else "找到这几个会话"
        return "%s：%s。你要打开哪一个？" % (lead, _session_candidates_text(candidates))
    if candidates:
        shown = _session_candidates_text(candidates, limit=2)
        if kind == "search":
            return "没找到包含「%s」的会话，相近的有：%s。是哪一个？" % (q, shown)
        return "没找到叫「%s」的会话，相近的有：%s。是哪一个？" % (q, shown)
    if kind == "search":
        return "没找到包含「%s」的会话，换个关键词试试？" % q
    return "没找到叫「%s」的会话，可以说更完整的标题或关键词。" % q


def _is_session_guidance_reply(reply: str) -> bool:
    """True for the candidate / not-found questions built above."""
    text = reply or ""
    return any(hint in text for hint in (
        "你要打开哪一个", "要打开它吗", "没找到叫「", "没找到包含「",
        "相近的有", "可以说更完整的标题",
    ))


_SESSION_REFERENCE_RE = re.compile(
    r"^(?:它|他|她|那个|这个|那一个|这一个|刚才那个|上面那个|最后一个|前一个|后一个|"
    r"第[一二三四五六七八九十两\d]+个)$")


def _is_session_reference(query: str) -> bool:
    """Spoken back-references ("它", "第一个") that need the LLM history."""
    raw = normalize(query)
    cleaned = _clean_session_query(query)
    for text in (raw, cleaned):
        if text and _SESSION_REFERENCE_RE.match(text):
            return True
    return False


_NEW_SESSION_COMMAND_RE = re.compile(
    r"(?:新建|新开|新创建|创建|另开|另建)(?:一个|个)?(?:新的?)?(?:会话|对话)"
    r"|(?:开|建)(?:一个|个)(?:新的?)?(?:会话|对话)"
    r"|开(?:一个|个)?新的?(?:会话|对话)"
    r"|新会话|新对话")


def _looks_like_new_session_command(text: str) -> bool:
    """True when the utterance itself asks to create a new session.

    Such sentences must never fall into the "open an existing session" paths
    (the 在X中新建一个会话，告诉它… form used to be misread as a session name);
    they go to the LLM, whose session_new guard allows them.
    """
    return _NEW_SESSION_COMMAND_RE.search(normalize(text or "")) is not None


# Prompt lead-in between the session name and the message body.  Covers
# "跟他说 / 告诉她 / 对它说 / 告诉它 / 通知它 / 发消息给他说 / 发送 / 说".
_SESSION_SEND_PROMPT = (
    r"(?:(?:然后|并且|并|再|接着|顺便))?"
    r"[，,、]?"
    r"(?:"
    r"(?:发消息|发送|发)(?:给)?(?:它|他|她|ta)?[，,、]?(?:说|讲|告诉|通知)?"
    r"|(?:跟|对|向|和|给)(?:它|他|她|ta)(?:说|讲|发消息|发送|告诉|通知)?"
    r"|(?:说|讲)(?:给(?:它|他|她|ta))?"
    r"|(?:告诉|通知)(?:它|他|她|ta)?"
    r")"
    r"[：:，,]?"
)

_SESSION_OPEN_SEND_RE = re.compile(
    r"^(?:打开|进入|切换到|切到|回到|去)(?:一下)?(?:会话)?"
    r"(?P<q>.+?)(?:的那一个|的那个|那一个|这一个|那个|这个|的)?(?:会话|对话)"
    r"(?:里|中|里面|后|之后|以后)?[，,、]?"
    + _SESSION_SEND_PROMPT +
    r"(?P<body>.+)$"
)

# "打开 X，跟它说 Y" / "进入X并告诉它 Y" without the word 会话.
# Requires an explicit speaker phrase (跟/对/向/和/给 + 它/他/她, 告诉/通知 +
# pronoun, or 发送/发消息) so a bare 发 inside a title like 开发者选项 can never
# split the sentence at the wrong place.
_SESSION_OPEN_SEND_NO_WORD_RE = re.compile(
    r"^(?:打开|进入|切换到|切到|回到|去)(?:一下)?"
    r"(?P<q>.+?)(?:的那一个|的那个|那一个|这一个|那个|这个|的)?"
    r"(?:"
    r"[，,、]?(?:然后|并且|并|再|接着|顺便)?(?:帮我|给我)?(?:跟|对|向|和|给)(?:它|他|她|ta)(?:说|讲|发消息|发送|告诉|通知)?"
    r"|[，,、]?(?:然后|并且|并|再|接着|顺便)?(?:帮我|给我)?(?:告诉|通知)(?:它|他|她|ta)"
    r"|[，,、]?(?:然后|并且|并|再|接着|顺便)?(?:帮我|给我)?(?:发送|发消息|发(?:给)?(?:它|他|她|ta))(?:(?:给)?(?:它|他|她|ta))?(?:说|讲|告诉|通知)?"
    r"|[，,、](?:然后|并且|并|再|接着|顺便)?(?:帮我|给我)?(?:说|讲)(?:给(?:它|他|她|ta))?"
    r")"
    r"[：:，,]?(?P<body>.+)$"
)

# "打开会话 X，告诉它 Y" (the word 会话 comes before the title).
_SESSION_OPEN_LEAD_SEND_RE = re.compile(
    r"^(?:打开|进入|切换到|切到|回到|去)(?:一下)?(?:会话|对话)"
    r"(?P<q>.+?)(?:的那一个|的那个|那一个|这一个|那个|这个|的)?"
    r"(?:里|中|里面|后|之后|以后)?[，,、]?"
    + _SESSION_SEND_PROMPT +
    r"(?P<body>.+)$"
)

# "打开 X 会话，看看内容 / 总结一下" — open for inspection, not for sending.
_SESSION_OPEN_INSPECT_RE = re.compile(
    r"^(?:打开|进入|切换到|切到)(?:一下)?(?:会话)?"
    r"(?P<q>.+?)(?:的那一个|的那个|那一个|这一个|那个|这个|的)?(?:会话|对话)"
    r"(?:里|中|里面|后|之后|以后)?[，,、]?(?:然后|并且|并|再)?(?:帮我|给我)?"
    r"(?:看看|看下|看一下|查看|检查|读一下|读读|总结|概括|梳理|回顾|说说|讲一下|说了什么|聊了什么)")
_SESSION_OPEN_LEAD_INSPECT_RE = re.compile(
    r"^(?:打开|进入|切换到|切到)(?:一下)?(?:会话|对话)"
    r"(?P<q>.+?)(?:的那一个|的那个|那一个|这一个|那个|这个|的)?"
    r"(?:里|中|里面|后|之后|以后)?[，,、]?(?:然后|并且|并|再)?(?:帮我|给我)?"
    r"(?:看看|看下|看一下|查看|检查|读一下|读读|总结|概括|梳理|回顾|说说|讲一下|说了什么|聊了什么)")

_SESSION_IN_SESSION_RE = re.compile(
    r"^(?:在|去|到|给|向|告诉|通知|跟|对|和)(?:一下)?(?P<q>.+?)(?:的)?(?:会话|对话)"
    r"(?:里|中|里面)?[，,、]?"
    + _SESSION_SEND_PROMPT +
    r"(?P<body>.+)$"
)

_SESSION_TELL_SESSION_RE = re.compile(
    r"^(?:告诉|通知)(?P<q>.+?)(?:的)?(?:会话|对话)[：:，,]?(?P<body>.+)$"
)

# "给X发消息说 Y" / "给X发消息：Y" / "给X发消息 Y" (X need not say 会话).
_SESSION_GIVE_MESSAGE_RE = re.compile(
    r"^(?:给|向|朝|对|和)(?P<q>.+?)(?:发(?:个|条|一个|一条)?消息|发送消息|发送|发)"
    r"[，,、]?(?:说|讲|告诉|通知)?[：:，,]?(?P<body>.+)$"
)


def _session_send_result(query: str, body: str, context):
    """Result for sending ``body`` to the session named by ``query``."""
    q = _clean_session_query(query)
    body = (body or "").strip("：:，,。、 ")
    if not q or not body:
        return None
    lookup = _lookup_session(q, context)
    if not lookup["has_catalog"]:
        # Older watch builds send no directory: keep the legacy sequence.
        return "好呀，打开会话并发出去啦。", {
            "action": "sequence",
            "steps": [
                {"action": "session_open", "target": q},
                {"action": "prompt_current", "text": body},
            ],
        }
    if lookup["unique"] is not None:
        hit = lookup["unique"]
        title = str(hit.get("title") or q)
        return "好呀，打开《%s》并发出去啦。" % title, {
            "action": "sequence",
            "steps": [
                {"action": "session_open", "target": str(hit.get("id") or q)},
                {"action": "prompt_current", "text": body},
            ],
        }
    reply = _session_guidance_reply(q, lookup, kind="open")
    return (reply or "没找到叫「%s」的会话，请确认标题。" % q), None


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


# ---------------------------------------------------------------- volume

_VOLUME_CHANNEL_LABELS = {
    "assistant": "语音助手",
    "media": "媒体",
    "system": "系统",
    "ring": "铃声",
    "notification": "通知",
    "alarm": "闹钟",
    "voice_call": "通话",
}

# Keyword -> stream.  “语音助手/助手/小腕” are often used as a form of address
# ("小腕，把媒体音量调到 30"), so the assistant channel only counts when the
# keyword is directly attached to a volume/静音 word.
_VOLUME_CHANNEL_KEYWORDS = (
    ("media", ("媒体", "音乐", "播放", "media", "music")),
    ("system", ("系统", "提示音", "按键音", "system")),
    ("ring", ("铃声", "铃音", "来电", "ringtone", "ring")),
    ("notification", ("通知", "notification")),
    ("alarm", ("闹钟", "alarm")),
    ("voice_call", ("通话", "电话", "voice_call", "voicecall", "call")),
)
_VOLUME_ASSISTANT_ADJ_RE = re.compile(
    r"(?:语音助手|助手|小腕|播报|tts|说话|assistant)(?:的)?"
    r"(?:音量|声音|静音|关闭声音|关掉声音)"
)
_VOLUME_WORD_RE = re.compile(
    r"(?:音量|声音|声响|响声|提示音|按键音|铃声|铃音|volume|sound|ringtone)"
)


def _volume_channel(t: str):
    low = (t or "").lower()
    hits = []
    m = _VOLUME_ASSISTANT_ADJ_RE.search(low)
    if m:
        hits.append((m.start(), 0, "assistant"))
    for order, (stream, keys) in enumerate(_VOLUME_CHANNEL_KEYWORDS, start=1):
        pos = None
        for key in keys:
            found = low.find(key)
            if found >= 0 and (pos is None or found < pos):
                pos = found
        if pos is not None:
            hits.append((pos, order, stream))
    if not hits:
        return None
    hits.sort(key=lambda item: (item[0], item[1]))
    return hits[0][2]


def _cn_volume_number(raw: str):
    if raw in ("百", "一百"):
        return 100
    if raw.startswith("一百"):
        rest = raw[2:]
        if not rest:
            return 100
        n = _cn_num(rest)
        return None if n is None else 100 + n
    return _cn_num(raw)


def _volume_percent(t: str):
    """Extract an absolute volume percentage (0-100) from normalized text."""
    m = re.search(r"(?:百分之|百分)([零〇一二两三四五六七八九十百\d]{1,6})", t)
    if m:
        n = _cn_volume_number(m.group(1))
        if n is not None:
            return max(0, min(100, n))
    m = re.search(r"(\d{1,3})", t)
    if m:
        return max(0, min(100, int(m.group(1))))
    return None


def _volume_mute_flags(t: str, low: str):
    """Return (mute, unmute) for a volume utterance."""
    if (
        "unmute" in low
        or re.search(r"(?:取消|解除|关闭|关掉|退出)(?:[^，。]{0,6})?静音", t)
        or re.search(r"恢复(?:[^，。]{0,6})?(?:声音|音量)", t)
        or re.search(r"(?:声音|音量)(?:打开|开启)", t)
        or re.fullmatch(
            r"(?:打开|开启)(?:语音助手|助手|小腕|媒体|音乐|系统|铃声|通知|闹钟|通话|电话|的)*"
            r"(?:声音|音量)(?:吧|啊|呀|啦)?", t)
    ):
        return False, True
    if (
        "mute" in low
        or "静音" in t
        or re.fullmatch(r"(?:闭嘴|别说话|安静|把声音关掉|关闭声音)(?:吧|啊)?", t)
        # “关小音量/关低声音”是调小而不是静音，所以中间不允许出现方向词。
        or re.search(
            r"(?:关闭|关掉|关|停用)(?:[^，。小大低高轻重多少点]{0,8})?"
            r"(?:声音|音量|提示音|按键音|铃声)", t)
        or re.search(
            r"(?:声音|音量|提示音|按键音|铃声)(?:关闭|关掉|关了|关(?:吧|啊|呀|啦)?$)", t)
    ):
        return True, False
    return False, False


def _assistant_speech_hint(t: str) -> bool:
    """True when the phrase plainly refers to the assistant's spoken voice.

    “说话大声一点 / 说小声点 / 你声音小一点 / 大声说话” etc. are requests about
    the assistant's own TTS volume (stream assistant), not media/system volume.
    """
    if "说话" in t:
        return True
    if re.search(
        r"说(?:话)?(?:的)?(?:音量|声音|大声|小声|大点|小点|大一点|小一点|"
        r"大些|小些|调大|调小|调高|调低)", t):
        return True
    if "声音" in t and "音量" not in t:
        return True
    return False


def _parse_volume_command(t: str):
    """Parse a volume command (optionally per channel) into (reply, action).

    Returns None when the utterance is not a volume command.  When the user
    names a channel the action carries ``stream``; otherwise the stream is
    omitted (the watch defaults it to ``assistant``), keeping the legacy
    generic volume commands' payload unchanged.
    """
    low = t.lower()
    # Questions plus session-message / rename / search utterances must never
    # become deterministic volume commands, even if they mention a volume word.
    if re.search(r"(?:怎么|如何|怎样|为什么|为啥)", t):
        return None
    if re.match(r"(?:跟|对|给)?(?:当前)?(?:会话|对话)(?:说|发送|发|告诉它|告诉)", t):
        return None
    if re.match(r"(?:帮我)?(?:发送|发)到(?:当前)?(?:会话|对话)", t):
        return None
    # "跟他说 / 告诉她 / 告诉它 …" addressed to a session, not a volume command.
    if re.match(r"^(?:跟|对|向|和|告诉|通知)(?:它|他|她|ta)(?:说|讲|发送|发消息|告诉|通知)?", t, re.I):
        return None
    # "给X发消息说…" addresses a session even when X has no 会话 suffix.
    if re.match(r"^(?:给|向|朝|对|和).*(?:发(?:个|条|一个|一条)?消息|发送消息)", t):
        return None
    if re.search(r"(?:重命名|改名为|改名成|改名|命名为)", t):
        return None
    if re.match(r"(?:搜索|查找)会话|(?:筛选)|(?:找一下|找找|找一找).+(?:的会话)$", t):
        return None
    # "在/给/去/告诉 X 会话 …" and open+send sentences must reach the session
    # parser even when the body mentions 音量/声音.
    if re.match(r"^(?:在|去|到|给|向|告诉|通知|跟|对|和).*(?:会话|对话)", t):
        return None
    if re.match(r"^(?:打开|切换到|切到|进入|去).*(?:会话|对话).*(?:说|发消息|发送|告诉|通知)", t):
        return None
    if re.match(r"^(?:打开|切换到|切到|进入|去).*(?:(?:跟|对|和|向|给)[他她它]|告诉[他她它]|通知[他她它]|发消息|发送|[他她它]说)", t):
        return None

    channel = _volume_channel(t)
    label = _VOLUME_CHANNEL_LABELS.get(channel)
    has_volume_word = _VOLUME_WORD_RE.search(low) is not None
    mute, unmute = _volume_mute_flags(t, low)

    def build(act):
        action = {"action": act["action"]}
        if "target" in act:
            action["target"] = act["target"]
        if channel:
            action["stream"] = channel
        return action

    if unmute:
        reply = ("好呀，恢复%s音量。" % label) if label else "好呀，恢复音量。"
        return reply, build({"action": "volume_set", "target": "50"})
    if mute:
        reply = ("好呀，%s音量已静音。" % label) if label else "好呀，已静音。"
        return reply, build({"action": "volume_set", "target": "0"})

    bare_up = (
        re.fullmatch(r"(?:音量|声音)?(?:大一点|大点|调大|增大|大一些|大声点)(?:音量)?(?:吧|啊)?", t) is not None
        or t in ("大声点", "大点声")
    )
    bare_down = (
        re.fullmatch(r"(?:音量|声音)?(?:小一点|小点|调小|减小|小一些|小声点)(?:音量)?(?:吧|啊)?", t) is not None
        or t in ("小声点", "小点声")
    )
    up = re.search(
        r"(?:大一点|大点|调大|增大|加大|大一些|大声点|大声一点|大点声|调高|提高|"
        r"开大|升一点|响一点|响一些|大些|大声些|大声说话|说话大声)", t) is not None
    down = re.search(
        r"(?:小一点|小点|调小|减小|小一些|小声点|小声一点|小点声|调低|降低|"
        r"关小|轻一点|小些|小声些|小声说话|说话小声)", t) is not None
    boundary = re.search(
        r"(?:音量|声音|提示音|按键音|铃声)(?:再)?(大|小)(?:声)?(?:了|吧|啊)?$", t)
    complaint_up = re.search(
        r"(?:太小|太轻|有点小|有些小|偏小|不够大|听不清|听不到|声音不够)", t) is not None
    complaint_down = re.search(
        r"(?:太大|太响|太吵|有点大|有些大|偏大|太大声)", t) is not None
    up_en = (
        re.search(r"(?:volumeup|turnup|louder|increase|raise|higher)", low) is not None
        or low.endswith("up")
    )
    down_en = (
        re.search(r"(?:volumedown|turndown|quieter|decrease|lower|softer)", low) is not None
        or low.endswith("down")
    )
    dir_up = up or bare_up or up_en or (boundary is not None and boundary.group(1) == "大") or complaint_up
    dir_down = down or bare_down or down_en or (boundary is not None and boundary.group(1) == "小") or complaint_down

    # “说话大声一点 / 说小声点 / 你声音小一点 / 大声说话” target the assistant TTS
    # stream, so make that channel explicit instead of relying on the watch default.
    if channel is None and (dir_up or dir_down) and _assistant_speech_hint(t):
        channel = "assistant"
        label = _VOLUME_CHANNEL_LABELS[channel]

    if not (has_volume_word or channel is not None or bare_up or bare_down):
        return None

    def set_reply(n):
        if label:
            return "好呀，%s音量调到百分之%d。" % (label, n)
        return "好呀，音量调到百分之%d。" % n

    # Absolute values: 最大/最小/一半/百分之X/数字/中文数字.
    if has_volume_word:
        if re.search(r"(?:最大声|最大音量|最大|最高|最响|全开|满格|开满|maximum|max)", low):
            return set_reply(100), build({"action": "volume_set", "target": "100"})
        if re.search(r"(?:最小声|最小音量|最小|最低|最轻|minimum|min)", low):
            return set_reply(0), build({"action": "volume_set", "target": "0"})
        if re.search(r"(?:一半|半|half)", low):
            return set_reply(50), build({"action": "volume_set", "target": "50"})
        pct = _volume_percent(t)
        if pct is None:
            m = re.search(
                r"(?:调到|调成|调至|设为|设置到|设置成|设成|设到|改成|改到|到|为|成)"
                r"([零〇一二两三四五六七八九十百]{1,4})", t)
            if not m:
                m = re.search(
                    r"(?:音量|声音|提示音|按键音|铃声)(?:调到|调成|调至|设为|设置到|设置成|"
                    r"设成|设到|改成|改到|到|为|成)?"
                    r"([零〇一二两三四五六七八九十百]{1,4})$", t)
            if m:
                n = _cn_volume_number(m.group(1))
                if n is not None:
                    pct = max(0, min(100, n))
        if pct is not None:
            return set_reply(pct), build({"action": "volume_set", "target": str(pct)})

    if not has_volume_word and channel is None:
        dir_up = dir_up and bare_up
        dir_down = dir_down and bare_down
    if dir_up and not dir_down:
        reply = ("好呀，%s音量调大啦。" % label) if label else "好呀，调大啦。"
        return reply, build({"action": "volume_up"})
    if dir_down and not dir_up:
        reply = ("好呀，%s音量调小啦。" % label) if label else "好呀，调小啦。"
        return reply, build({"action": "volume_down"})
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
    if act in ("volume_up", "volume_down", "volume_set"):
        raw_stream = action.get("stream")
        stream = str(raw_stream or "").strip().lower()
        if stream:
            if stream not in VOLUME_STREAMS:
                return None, "音量通道只能是 assistant、media、system、ring、notification、alarm 或 voice_call。"
            action["stream"] = stream
        elif "stream" in action:
            action.pop("stream", None)
    if act == "sleep_log":
        raw_minutes = action.get("minutes")
        try:
            mins = int(raw_minutes)
        except (TypeError, ValueError):
            return None, "需要告诉我昨晚睡了多久（分钟数）。"
        if mins < 30 or mins > 1440:
            return None, "睡眠时长需要在 30 到 1440 分钟之间。"
        action["minutes"] = mins
    if act in ("volume_set", "brightness_set"):
        if not re.fullmatch(r"\d{1,3}", target):
            return None, "需要 0 到 100 的百分比。"
        n = int(target)
        if n < 0 or n > 100:
            return None, "百分比需要在 0 到 100 之间。"
        action["target"] = str(n)
    if act == "open_app" and not target:
        return None, "需要告诉我要打开哪个应用。"
    if act == "open_system_settings":
        target = target.lower()
        allowed = {"root", "wifi", "bluetooth", "sound", "display", "location", "date",
                   "apps", "battery", "storage", "accessibility", "airplane", "nfc",
                   "security", "developer", "unknown_sources", "dnd", "watchface", "notification_access", "health_connect"}
        if target and target not in allowed:
            return None, "不支持打开这个系统设置页：%s" % target
        action["target"] = target or "root"
    if act == "media_control":
        if target not in ("play", "pause", "toggle", "next", "previous", "stop"):
            return None, "媒体控制只能是 play/pause/toggle/next/previous/stop。"
    if act == "music_play":
        q = target or text
        if not q:
            return None, "要听哪首歌呀？"
        if len(q) > 80:
            return None, "歌名太长了，换短一点的歌名或歌手吧。"
        action["target"] = q
    if act == "amap_navigate":
        dest = target or text
        if not dest:
            return None, "要导航去哪里呀？"
        if len(dest) > 80:
            return None, "目的地名称太长了，说短一点吧。"
        mode = str(action.get("mode") or "walk").strip().lower()
        if mode in ("bike", "cycling", "骑行", "骑车", "自行车"):
            mode = "ride"
        if mode not in ("walk", "ride"):
            return None, "导航方式只能是步行(walk)或骑行(ride)。"
        action["target"] = dest
        action["mode"] = mode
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
    if act == "health_rule_set":
        rule = str(action.get("rule") or "").strip().lower()
        if rule not in _HEALTH_RULE_RANGES:
            return None, "健康规则只能是 hr_high、hr_low、battery_low、sedentary 或 step_goal。"
        raw_value = action.get("value")
        if isinstance(raw_value, bool) or raw_value is None:
            return None, "健康规则的值需要是整数。"
        if isinstance(raw_value, float):
            if not raw_value.is_integer():
                return None, "健康规则的值需要是整数。"
            value = int(raw_value)
        else:
            raw_text = str(raw_value).strip()
            if not re.fullmatch(r"-?\d+", raw_text):
                return None, "健康规则的值需要是整数。"
            value = int(raw_text)
        lo, hi = _HEALTH_RULE_RANGES[rule]
        if value < lo or value > hi:
            return None, _rule_range_message(rule)
        action["rule"] = rule
        action["value"] = value
    if act == "reminder_set":
        if not text:
            return None, "要提醒你做什么呀？需要提供提醒内容（1 到 80 个字）。"
        if len(text) > 80:
            return None, "提醒内容需要在 1 到 80 个字以内。"
        raw_target = str(action.get("target") or "").strip()
        raw_delay = action.get("delay_sec")
        delay = None
        if raw_delay not in (None, ""):
            if isinstance(raw_delay, bool):
                return None, "delay_sec 需要是整数秒数。"
            if isinstance(raw_delay, float):
                if not raw_delay.is_integer():
                    return None, "delay_sec 需要是整数秒数。"
                delay = int(raw_delay)
            else:
                delay_text = str(raw_delay).strip()
                if not re.fullmatch(r"-?\d+", delay_text):
                    return None, "delay_sec 需要是整数秒数。"
                delay = int(delay_text)
        if raw_target and delay is not None:
            return None, "target 和 delay_sec 只能填一个。"
        if not raw_target and delay is None:
            return None, "需要告诉我是几点提醒（target HH:MM），或者多少秒后提醒（delay_sec）。"
        repeat = str(action.get("repeat") or "once").strip().lower()
        if repeat not in ("once", "daily"):
            return None, "repeat 只能是 once 或 daily。"
        if delay is not None:
            if repeat != "once":
                return None, "用 delay_sec 的相对提醒只能是一次（repeat=once）。"
            if delay < 60 or delay > 86400:
                return None, "delay_sec 需要在 60 到 86400 秒之间。"
            action["delay_sec"] = delay
            action["repeat"] = "once"
            action.pop("target", None)
        else:
            mt = re.fullmatch(r"(\d{1,2}):(\d{2})", raw_target)
            if not mt:
                return None, "提醒时间需要用 HH:MM（24 小时制）格式。"
            hh, mm = int(mt.group(1)), int(mt.group(2))
            if hh > 23 or mm > 59:
                return None, "提醒时间超出范围。"
            action["target"] = "%02d:%02d" % (hh, mm)
            action["repeat"] = repeat
            action.pop("delay_sec", None)
        action["text"] = text
    if act == "reminder_cancel":
        cancel_target = target or text
        if not cancel_target:
            return None, "要取消哪条提醒？可以说提醒的关键词；全部取消请传 all。"
        if cancel_target.lower() in ("all", "全部", "所有", "全都", "都", "所有提醒", "全部提醒"):
            action["target"] = "all"
        else:
            if len(cancel_target) > 80:
                return None, "取消提醒的关键词太长了，请提供 80 个字以内的关键词或提醒 id。"
            action["target"] = cancel_target
        action.pop("text", None)
    return action, None


# ---------------------------------------------------------------- health / device / reminders

_HEALTH_NO_PERMISSION = (
    "我还没拿到手表的健康数据权限，对 WatchAgent 说“开启健康监测”，按提示允许后我就能看到啦。"
)
_HEALTH_STALE_AFTER_MIN = 120
_HEALTH_RULE_RANGES = {
    "hr_high": (60, 220),
    "hr_low": (30, 100),
    "battery_low": (5, 50),
    "sedentary": (15, 480),
    "step_goal": (500, 50000),
}
_HEALTH_RULE_LABELS = {
    "hr_high": ("心率上限", " 次/分"),
    "hr_low": ("心率下限", " 次/分"),
    "battery_low": ("低电量阈值", "%"),
    "sedentary": ("久坐提醒时长", " 分钟"),
    "step_goal": ("步数目标", " 步"),
}


def _as_number(value):
    if value is None or isinstance(value, bool):
        return None
    try:
        n = float(str(value).strip())
    except (TypeError, ValueError):
        return None
    if n != n or n in (float("inf"), float("-inf")):  # NaN / inf
        return None
    return n


def _as_int(value):
    n = _as_number(value)
    if n is None:
        return None
    return int(round(n))


def _num_text(value):
    n = _as_number(value)
    if n is None:
        return ""
    if abs(n - round(n)) < 1e-6:
        return str(int(round(n)))
    return ("%.1f" % n).rstrip("0").rstrip(".")


def _health_ctx(context):
    h = context.get("health") if isinstance(context, dict) else None
    return h if isinstance(h, dict) else {}


def _device_info(context):
    info = context.get("device_info") if isinstance(context, dict) else None
    return info if isinstance(info, dict) else {}


def _health_denied(h):
    """True when the watch reports no health data / no permission at all."""
    if not h:
        return True
    if h.get("available") is False:
        return True
    perm = h.get("permission")
    if isinstance(perm, dict) and perm:
        return all(v is False for v in perm.values())
    return False


def _health_missing_field(h, label, permission_key=None, verb="读到"):
    perm = h.get("permission") if isinstance(h.get("permission"), dict) else {}
    if permission_key and perm.get(permission_key) is False:
        return "我还没拿到手表的%s权限，对 WatchAgent 说“开启健康监测”，按提示允许后我就能看到啦。" % label
    return "手表还没%s%s，可能还没同步，稍后再试试。" % (verb, label)


def _health_stale_note(h):
    updated = _as_int(h.get("updated_at"))
    if updated is None or updated <= 0:
        return ""
    now_ms = int(time.time() * 1000)
    age_min = (now_ms - updated) / 60000.0
    if age_min <= _HEALTH_STALE_AFTER_MIN:
        return ""
    hours = int(age_min // 60)
    if hours < 1:
        hours = 1
    return "不过这是 %d 小时前的数据，可能不是最新。" % hours


def _health_answer(text, h):
    note = _health_stale_note(h)
    if not note:
        return text
    if text and not text.endswith(("。", "！", "？")):
        text += "。"
    return text + note


def _health_limits(h):
    rules = h.get("rules") if isinstance(h.get("rules"), dict) else {}
    hi = _as_int(rules.get("hr_high"))
    lo = _as_int(rules.get("hr_low"))
    return (hi if hi is not None else 120, lo if lo is not None else 50)


def _health_hr_label(hr, h):
    hi, lo = _health_limits(h)
    if hr > hi:
        return "偏高"
    if hr < lo:
        return "偏低"
    return ""


def _format_sleep_minutes(minutes):
    m = max(0, int(round(float(minutes))))
    h, mm = divmod(m, 60)
    if h and mm:
        return "%d 小时 %d 分钟" % (h, mm)
    if h:
        return "%d 小时" % h
    return "%d 分钟" % mm


def _health_heart_reply(h):
    hr = _as_number(h.get("heart_rate"))
    if hr is None:
        return _health_missing_field(h, "心率数据", "body_sensors")
    text = "最近一次心率是 %s 次/分。" % _num_text(hr)
    tag = _health_hr_label(hr, h)
    if tag:
        text += "心率有点%s，建议先休息一会儿再复测；如果不舒服要及时就医。" % tag
    return _health_answer(text, h)


def _health_steps_reply(h):
    steps = _as_int(h.get("steps"))
    if steps is None or steps < 0:
        return _health_missing_field(h, "今天的步数", "activity_recognition")
    goal = _as_int(h.get("step_goal"))
    if goal is None or goal <= 0:
        rules = h.get("rules") if isinstance(h.get("rules"), dict) else {}
        goal = _as_int(rules.get("step_goal"))
    text = "今天走了 %d 步" % steps
    if goal and goal > 0:
        pct = int(round(steps * 100.0 / goal))
        text += "，目标 %d 步，完成了 %d%%" % (goal, pct)
    return _health_answer(text + "。", h)


def _health_sleep_reply(h):
    minutes = _as_int(h.get("sleep_minutes"))
    if minutes is None or minutes <= 0:
        return _health_missing_field(h, "昨晚的睡眠数据", verb="记录")
    return _health_answer("昨晚睡了 %s。" % _format_sleep_minutes(minutes), h)


def _health_spo2_reply(h):
    v = _as_number(h.get("spo2"))
    if v is None:
        return _health_missing_field(h, "血氧数据", "body_sensors")
    text = "血氧 %s%%。" % _num_text(v)
    if v < 95:
        text += "有点偏低，建议先放松休息一会儿再测一次；如果不舒服要及时就医。"
    return _health_answer(text, h)


def _health_hrv_reply(h):
    v = _as_number(h.get("hrv_ms"))
    if v is None:
        return _health_missing_field(h, "心率变异性（HRV）数据", "body_sensors")
    return _health_answer("HRV（心率变异性）%s 毫秒。" % _num_text(v), h)


def _health_resp_reply(h):
    v = _as_number(h.get("respiratory_rate"))
    if v is None:
        return _health_missing_field(h, "呼吸频率数据", "body_sensors")
    return _health_answer("呼吸频率 %s 次/分。" % _num_text(v), h)


def _health_calories_reply(h):
    v = _as_number(h.get("calories_kcal"))
    if v is None:
        return _health_missing_field(h, "今天的消耗数据", "activity_recognition")
    return _health_answer("今天消耗了 %s 千卡。" % _num_text(v), h)


def _health_distance_reply(h):
    v = _as_number(h.get("distance_m"))
    if v is None:
        return _health_missing_field(h, "今天的距离数据", "activity_recognition")
    text = "今天走了 %s 米" % _num_text(v)
    if v >= 1000:
        text += "，大约 %s 公里" % _num_text(round(v / 1000.0, 1))
    return _health_answer(text + "。", h)


def _health_body_reply(h):
    bits = []
    hr = _as_number(h.get("heart_rate"))
    if hr is not None:
        bits.append("心率 %s 次/分" % _num_text(hr))
    steps = _as_int(h.get("steps"))
    if steps is not None and steps >= 0:
        bits.append("今天走了 %d 步" % steps)
    sleep = _as_int(h.get("sleep_minutes"))
    if sleep is not None and sleep > 0:
        bits.append("昨晚睡了 %s" % _format_sleep_minutes(sleep))
    spo2 = _as_number(h.get("spo2"))
    if spo2 is not None:
        bits.append("血氧 %s%%" % _num_text(spo2))
    if not bits:
        return _health_answer("手表暂时还没有可用的健康记录，等手表读到数据我再告诉你。", h)
    text = "从手表记录看，" + "，".join(bits) + "。"
    cautions = []
    if hr is not None:
        tag = _health_hr_label(hr, h)
        if tag:
            cautions.append("心率有点" + tag)
    if spo2 is not None and spo2 < 95:
        cautions.append("血氧有点偏低")
    if cautions:
        text += "，".join(cautions) + "，建议先休息一会儿再复测；如果觉得不舒服或一直这样，记得及时咨询医生或就医。"
    return _health_answer(text, h)


def _health_query_answer(h, fn):
    if _health_denied(h):
        return _HEALTH_NO_PERMISSION, None
    return fn(h), None


def _match_health_query(t, ctx):
    h = _health_ctx(ctx)
    if ("健康监测" not in t and re.search(
            r"(?:我?身体(?:怎么样|怎样|还好吗|好吗|状况|情况)|我健康吗|"
            r"(?:我的)?健康(?:状况|状态)(?:怎么样|如何)?|"
            r"(?:看看|查看|看)(?:一下)?我的健康|我的健康(?:怎么样|如何)?|健康数据(?:怎么样)?)", t)):
        return _health_query_answer(h, _health_body_reply)
    if re.search(r"hrv|心率变异性", t, re.I):
        return _health_query_answer(h, _health_hrv_reply)
    if "心率变异性" not in t and re.search(r"(?:心率|心跳|脉搏)", t) \
            and not re.search(r"(?:提醒|监测|阈值|设置|关闭|开启|健康守护)", t):
        if re.search(
                r"(?:多少|怎么样|怎样|如何|正常吗|高吗|低吗|快吗|慢吗|是多少|"
                r"测(?:一)?下|测测|测量|量(?:一)?下|看看|查看|查(?:一)?下|显示|最近|现在|呢$)", t) \
                or re.fullmatch(r"(?:我的?)?(?:心率|心跳|脉搏)(?:呢|呀|啊|吧)?", t):
            return _health_query_answer(h, _health_heart_reply)
    if re.search(r"血氧", t):
        return _health_query_answer(h, _health_spo2_reply)
    if re.search(r"呼吸频率|呼吸(?:怎么样|如何|多少|次数)", t):
        return _health_query_answer(h, _health_resp_reply)
    if not re.search(r"(?:提醒|目标|每天|每日)", t) and re.search(
            r"(?:多少|几)步|步数(?:多少|呢|是多少|怎么样|如何)|走了(?:多少|几)步|走了多少|"
            r"步数$|步数(?:呢|呀|啊)$", t):
        return _health_query_answer(h, _health_steps_reply)
    if re.search(r"睡眠|睡(?:了)?(?:多久|多长时间|几(?:个)?小时)|睡得好|睡得怎么样|睡够|昨晚睡|睡眠质量", t):
        return _health_query_answer(h, _health_sleep_reply)
    if re.search(r"卡路里|千卡|热量|消耗", t) and re.search(r"多少|几|消耗|燃烧|卡路里|千卡|热量", t):
        return _health_query_answer(h, _health_calories_reply)
    if re.search(r"走了多远|多远|距离|走了(?:多少|几)公里", t):
        return _health_query_answer(h, _health_distance_reply)
    return None


def _device_temp_reply(ctx):
    di = _device_info(ctx)
    if not di:
        return "我还没拿到手表的设备信息。", None
    temp = _as_number(di.get("battery_temp_c"))
    if temp is None:
        return "手表还没读到电池温度。", None
    return "电池温度 %s 摄氏度。" % _num_text(temp), None


def _device_storage_reply(ctx):
    di = _device_info(ctx)
    free = _as_number(di.get("storage_free_gb"))
    total = _as_number(di.get("storage_total_gb"))
    if free is None and total is None:
        return ("手表还没读到存储信息。" if di else "我还没拿到手表的设备信息。"), None
    if free is not None and total is not None:
        return "存储还剩 %s GB，总共 %s GB。" % (
            _num_text(round(free, 1)), _num_text(round(total, 1))), None
    if free is not None:
        return "存储还剩 %s GB。" % _num_text(round(free, 1)), None
    return "存储总共 %s GB。" % _num_text(round(total, 1)), None


def _device_uptime_reply(ctx):
    di = _device_info(ctx)
    if not di:
        return "我还没拿到手表的设备信息。", None
    hours = _as_number(di.get("uptime_hours"))
    if hours is None or hours < 0:
        return "手表还没读到运行时间。", None
    return "手表已经运行了 %s 小时。" % _num_text(round(hours, 1)), None


def _device_model_reply(ctx):
    di = _device_info(ctx)
    if not di:
        return "我还没拿到手表的设备信息。", None
    model = str(di.get("model") or "").strip()
    if not model:
        return "手表还没读到型号信息。", None
    return "手表型号是 %s。" % model, None


def _device_system_reply(ctx):
    di = _device_info(ctx)
    if not di:
        return "我还没拿到手表的设备信息。", None
    android = str(di.get("android") or "").strip()
    oneui = str(di.get("oneui") or "").strip()
    bits = []
    if android:
        bits.append(android if re.search(r"android", android, re.I) else "Android " + android)
    if oneui:
        bits.append(oneui if re.search(r"one\s*ui", oneui, re.I) else "One UI " + oneui)
    if not bits:
        return "手表还没读到系统版本信息。", None
    return "手表系统是 %s。" % "，".join(bits), None


def _device_alarm_reply(ctx):
    di = _device_info(ctx)
    if not di:
        return "我还没拿到手表的设备信息。", None
    alarm = str(di.get("next_alarm") or "").strip()
    if not alarm:
        return "现在没有下一个闹钟。", None
    return "下一个闹钟是 %s。" % alarm, None


def _device_screen_reply(ctx):
    di = _device_info(ctx)
    if not di or "screen_on" not in di:
        return "手表还没读到屏幕状态。", None
    return ("屏幕现在亮着。" if di.get("screen_on") else "屏幕现在关着。"), None


def _device_battery_reply(ctx):
    battery = _as_int(ctx.get("battery"))
    if battery is None or battery < 0:
        return "我还没拿到电量信息，稍后再试。", None
    charging = _ctx_bool(ctx, "charging", False)
    text = "手表还有 %d%% 电，%s。" % (battery, "正在充电" if charging else "没在充电")
    temp = _as_number(_device_info(ctx).get("battery_temp_c"))
    if temp is not None:
        text += "电池温度 %s 摄氏度。" % _num_text(temp)
    return text, None


def _match_device_query(t, ctx):
    if "温度" in t and re.search(r"手表|电池|机身|设备", t):
        return _device_temp_reply(ctx)
    if ("存储" in t or "储存" in t) and not re.search(r"打开|进入|去|设置", t):
        if re.search(r"空间|还剩|剩余|多少|多大|够用|存储|储存", t):
            return _device_storage_reply(ctx)
    if re.search(r"(?:手表|设备|它)?的?(?:用了|运行了|开机|待机|开了)(?:多久|多长时间)|运行时间|开机时间|待机时间", t):
        return _device_uptime_reply(ctx)
    if re.search(r"(?:下一个|下个|下次|下一次)闹钟|闹钟(?:是)?(?:几点|什么时候)", t):
        return _device_alarm_reply(ctx)
    if "型号" in t:
        return _device_model_reply(ctx)
    if re.search(r"系统版本|安卓版本|android版本|one\s*ui|(?:什么|啥)系统|系统(?:是)?(?:什么|啥)", t, re.I):
        return _device_system_reply(ctx)
    if re.search(r"屏幕(?:亮着|亮不亮|开着|状态|关了|关着)|屏幕(?:亮|开)了吗", t):
        return _device_screen_reply(ctx)
    if ((("电池" in t or "电量" in t) and re.search(r"怎么样|怎样|多少|还剩|还有|状态|够用|还行|有电吗", t))
            or re.search(r"手表(?:还)?(?:剩|下|有)(?:多少|几)?电", t)) \
            and not re.search(r"打开|进入|设置|提醒|监测|规则|阈值|低于|高于|超过|温度", t):
        return _device_battery_reply(ctx)
    return None


def _match_health_control(t, ctx):
    if re.search(r"(?:开启|启动|启用|开始)(?:一下)?(?:健康监测|健康守护|健康看护|健康提醒|健康关注)", t) \
            or re.search(r"(?:打开|开启)(?:一下)?(?:健康守护|健康看护|健康提醒)", t) \
            or re.search(r"关注我的健康|实时关注我的健康", t):
        h = _health_ctx(ctx)
        if _health_denied(h):
            return "好呀，开启健康监测；手表会带你授权，按提示允许后我就能看到健康数据啦。", {
                "action": "health_monitor_on"}
        return "好呀，开启健康监测。", {"action": "health_monitor_on"}
    if re.search(r"(?:关闭|关掉|停用|禁用|停止|取消)(?:一下)?(?:健康监测|健康守护|健康看护|健康提醒|健康关注)", t) \
            or re.search(r"(?:别|不要|不用|停止)(?:再)?提醒我健康", t):
        return "好呀，关闭健康监测和主动健康提醒。", {"action": "health_monitor_off"}
    if re.search(
            r"(?:刷新|更新|重新读|再读|重读|重新获取|同步)(?:一下|下)?(?:我的)?"
            r"(?:健康数据|健康信息|健康记录|健康|心率|步数|睡眠|血氧|身体数据)", t) \
            or re.search(r"(?:读|读取|查)(?:一下|下)?(?:我的)?(?:健康数据|健康信息|健康记录)", t) \
            or re.search(r"(?:重新|再)(?:测|测量|测一下|量)(?:一下)?(?:我的)?(?:心率|心跳|血氧|睡眠|步数|健康)", t):
        return "好呀，让手表刷新一下最新的健康数据。", {"action": "health_refresh"}
    return None


_RULE_NUM = r"([零〇一二两三四五六七八九十百\d]{1,6})"
_RULE_TAIL = r"(?:次每分|次/分|bpm|%|％)?(?:的?电)?(?:了|就|时|的时候|的话|要|以上|以下)*"


def _cn_or_int(raw):
    raw = (raw or "").strip()
    if not raw:
        return None
    if raw.isdigit():
        return int(raw)
    return _cn_num(raw)


def _rule_range_message(rule):
    lo, hi = _HEALTH_RULE_RANGES[rule]
    label, unit = _HEALTH_RULE_LABELS.get(rule, ("阈值", ""))
    return "%s要在 %d 到 %d%s 之间。" % (label, lo, hi, unit)


def _rule_invalid_reply(rule):
    return _rule_range_message(rule) + "再说一次吧。"


def _rule_action(rule, value):
    return {"action": "health_rule_set", "rule": rule, "value": int(value)}


def _match_health_rule(t, ctx):
    m = re.search(r"心率(?:超过|高于|大于|高过|达到|上到|上)" + _RULE_NUM + _RULE_TAIL + r"(?:提醒我|通知我|告诉我)", t)
    if m:
        value = _cn_or_int(m.group(1))
        if value is None:
            return None
        if not (_HEALTH_RULE_RANGES["hr_high"][0] <= value <= _HEALTH_RULE_RANGES["hr_high"][1]):
            return _rule_invalid_reply("hr_high"), None
        return "好呀，心率超过 %d 次/分时会提醒你。" % value, _rule_action("hr_high", value)
    m = re.search(r"心率(?:低于|小于|少于|低过|不到)" + _RULE_NUM + _RULE_TAIL + r"(?:提醒我|通知我|告诉我)", t)
    if m:
        value = _cn_or_int(m.group(1))
        if value is None:
            return None
        if not (_HEALTH_RULE_RANGES["hr_low"][0] <= value <= _HEALTH_RULE_RANGES["hr_low"][1]):
            return _rule_invalid_reply("hr_low"), None
        return "好呀，心率低于 %d 次/分时会提醒你。" % value, _rule_action("hr_low", value)
    m = re.search(
        r"(?:电量|电池)(?:低于|小于|少于|不足|低过|剩余|剩|降到|掉到|不到|只剩)"
        r"(?:百分之)?" + _RULE_NUM + _RULE_TAIL + r"(?:提醒我|通知我|告诉我)", t)
    if not m:
        m = re.search(r"剩(?:下|余|了)?(?:百分之)?" + _RULE_NUM + _RULE_TAIL + r"(?:提醒我|通知我|告诉我)", t)
        if m and "电" not in t:
            m = None
    if m:
        value = _cn_or_int(m.group(1))
        if value is None:
            return None
        if not (_HEALTH_RULE_RANGES["battery_low"][0] <= value <= _HEALTH_RULE_RANGES["battery_low"][1]):
            return _rule_invalid_reply("battery_low"), None
        return "好呀，电量低于 %d%% 时会提醒你。" % value, _rule_action("battery_low", value)
    if re.search(r"久坐|坐太久|坐久了|坐得久|坐时间长|一直坐着|长时间坐着|没动|没活动", t) \
            and re.search(r"(?:提醒我|通知我|告诉我|叫我)", t) \
            and not re.search(r"(?:关闭|关掉|取消|停用|别提醒|不要提醒)", t):
        secs = _parse_duration_seconds(t)
        if secs is not None:
            minutes = int(round(secs / 60.0))
        else:
            rules = _health_ctx(ctx).get("rules") if isinstance(_health_ctx(ctx).get("rules"), dict) else {}
            minutes = _as_int(rules.get("sedentary_minutes")) or 60
        if not (_HEALTH_RULE_RANGES["sedentary"][0] <= minutes <= _HEALTH_RULE_RANGES["sedentary"][1]):
            return _rule_invalid_reply("sedentary"), None
        return "好呀，坐满 %d 分钟会提醒你起来活动。" % minutes, _rule_action("sedentary", minutes)
    if re.search(r"步数|每天走|每日走|目标步数|走路目标|步行目标|每天\d+步|每日\d+步", t) \
            and not re.search(r"(?:提醒|通知|告诉我)", t):
        patterns = (
            r"(?:每天|每日)(?:要|想|至少|走|走够|走足){0,4}" + _RULE_NUM + r"步",
            r"(?:步数目标|目标步数|步数|走路目标|步行目标)"
            r"(?:设为|设置为|设置成|设成|定在|定为|改成|改到|为|到)?" + _RULE_NUM + r"(?:步)?",
            r"([零〇一二两三四五六七八九十百\d]{3,6})步(?:的)?(?:目标|作为目标)",
        )
        for pat in patterns:
            mm = re.search(pat, t)
            if not mm:
                continue
            value = _cn_or_int(mm.group(1))
            if value is None:
                continue
            if not (_HEALTH_RULE_RANGES["step_goal"][0] <= value <= _HEALTH_RULE_RANGES["step_goal"][1]):
                return _rule_invalid_reply("step_goal"), None
            return "好呀，步数目标设为 %d 步。" % value, _rule_action("step_goal", value)
    return None


_REMIND_TRIGGER_RE = re.compile(r"(?:提醒(?:一下)?我|叫我|喊我)")
_REMINDER_ALL_WORDS = ("", "all", "全部", "所有", "全都", "都", "所有提醒", "全部提醒", "所有的", "全部的", "我", "我的")


def _reminder_items(ctx):
    xs = ctx.get("reminders") if isinstance(ctx, dict) else None
    if not isinstance(xs, list):
        return []
    return [x for x in xs if isinstance(x, dict)]


def _duration_cn(seconds):
    secs = int(seconds)
    h, rem = divmod(secs, 3600)
    m, s = divmod(rem, 60)
    parts = []
    if h:
        parts.append("%d 小时" % h)
    if m:
        parts.append("%d 分钟" % m)
    if s:
        parts.append("%d 秒" % s)
    return " ".join(parts) or "0 秒"


def _reminder_item_text(r):
    text = str(r.get("text") or "").strip() or "提醒"
    target = str(r.get("target") or "").strip()
    if not target:
        at_ms = _as_int(r.get("at_ms"))
        if at_ms:
            try:
                target = time.strftime("%H:%M", time.localtime(at_ms / 1000.0))
            except Exception:
                target = ""
    repeat = "每天" if str(r.get("repeat") or "").strip().lower() == "daily" else "一次"
    return "%s %s %s" % (target or "时间未定", repeat, text)


def _reminder_list_reply(ctx):
    items = _reminder_items(ctx)
    if not items:
        return "现在还没有提醒哦，说“30 分钟后提醒我喝水”就能设置。"
    head = "你有 %d 个提醒" % len(items)
    if len(items) > 5:
        head += "（先说前 5 个）"
    return head + "：" + "；".join(_reminder_item_text(x) for x in items[:5]) + "。"


_REMINDER_LIST_RE = re.compile(
    r"(?:帮我|我想|我要|查一下|查看|看看|看|查|列一下|列出)?"
    r"(?:我的|我有哪些|我有什么|有哪些|有什么|所有)?"
    r"(?:待办)?(?:提醒(?:列表|事项|任务)?|待办(?:列表|事项)?)"
    r"(?:呀|啊|呢|吧|吗)?"
)


def _parse_reminder_cancel(t, ctx):
    if not re.search(r"(?:取消|删除|删掉|去掉|清除|移除|关掉)", t):
        return None
    kw = None
    matched = False
    m = re.search(
        r"(?:取消|删除|删掉|去掉|清除|移除)(?:一下)?(.+?)(?:的)?(?:提醒|叫醒)(?:吧|啊|呀|了)?$", t)
    if m:
        kw = m.group(1)
        matched = True
    if not matched:
        m = re.search(
            r"(?:取消|删除|删掉|去掉|清除|移除|关闭)(?:一下)?(?:我的)?(?:所有|全部)?(?:的)?(?:提醒|叫醒)(.*)$", t)
        if m:
            kw = m.group(1)
            matched = True
    if not matched:
        m = re.search(
            r"(?:把|将)(.+?)(?:的)?(?:提醒|叫醒)(?:给)?(?:取消|删除|删掉|去掉|清除|移除|关掉)(?:一下|吧|啊|呀|了)?$", t)
        if m:
            kw = m.group(1)
            matched = True
    if not matched and re.fullmatch(
            r"(?:所有|全部|全都|都)(?:的)?(?:提醒|叫醒)(?:都)?(?:取消|删除|删掉|清除|去掉|移除|关掉)(?:吧|啊|呀|了)?", t):
        kw = "all"
        matched = True
    if not matched:
        return None
    kw = (kw or "").strip("，。！？、,.;:： ")
    kw = re.sub(r"(?:吧|啊|呀|了|哦|呢)$", "", kw)
    kw = re.sub(r"^(?:一下|所有的?|全部的?)", "", kw).strip()
    if kw.lower() in _REMINDER_ALL_WORDS or kw in _REMINDER_ALL_WORDS:
        return "好呀，取消所有提醒。", {"action": "reminder_cancel", "target": "all"}
    items = _reminder_items(ctx)
    matches = []
    for r in items:
        rid = str(r.get("id") or "").strip()
        text = str(r.get("text") or "").strip()
        if kw == rid or (kw and text and (kw in text or text in kw)):
            matches.append(r)
    if len(matches) == 1:
        hit = matches[0]
        target = str(hit.get("id") or kw).strip() or kw
        label = str(hit.get("text") or kw)
        return "好呀，取消「%s」的提醒。" % label, {"action": "reminder_cancel", "target": target}
    if len(matches) > 1:
        return ("有 %d 个提醒都提到「%s」，你是要取消哪一个呀？" % (len(matches), kw)), None
    return "好呀，取消「%s」的提醒。" % kw, {"action": "reminder_cancel", "target": kw}


def _parse_reminder_set(t, ctx):
    m = _REMIND_TRIGGER_RE.search(t)
    if m is None:
        return None
    if re.search(r"(?:取消|删除|删掉|去掉|清除|移除)", t):
        return None
    body = t[m.end():].strip("，。！？、,.;:：")
    body = re.sub(r"^(?:一下|去|要|记得|别忘了)", "", body)
    prefix = t[:m.start()]
    daily = bool(re.search(r"每天|每晚|每日|天天|每早", t))
    if not body:
        return None, None
    if len(body) > 80:
        return "提醒内容太长啦，80 个字以内我才能记住哦。", None
    secs = _parse_duration_seconds(prefix)
    if secs is not None:
        if daily:
            return None, None
        if secs < 60 or secs > 86400:
            return "提醒时间要在 1 分钟到 24 小时之间哦。", None
        action = {"action": "reminder_set", "text": body, "delay_sec": secs, "repeat": "once"}
        return "好呀，%s后提醒你%s。" % (_duration_cn(secs), body), action
    hm = _parse_alarm_time(prefix)
    if hm is None:
        return None, None
    action = {"action": "reminder_set", "text": body, "target": hm,
              "repeat": "daily" if daily else "once"}
    return "好呀，%s%s 提醒你%s。" % ("每天 " if daily else "", hm, body), action


def _parse_reminder_command(t, ctx):
    if not re.search(r"提醒|叫醒|叫我|喊我", t):
        return None
    if _REMINDER_LIST_RE.fullmatch(t):
        return _reminder_list_reply(ctx), None
    cancelled = _parse_reminder_cancel(t, ctx)
    if cancelled is not None:
        return cancelled
    return _parse_reminder_set(t, ctx)


# ---------------------------------------------------------------- fast parse

def _parse_sleep_log(text: str):
    """Parse a spoken sleep report: '昨晚睡了7小时', '昨晚1点半睡今早8点起'.
    Returns (minutes, start_HH:MM or None, wake_HH:MM or None) or None."""
    t = text or ""
    if re.search(r"闹钟|提醒|定时|计时|打算|准备|计划|我要睡|想睡", t):
        return None
    if not re.search(r"昨晚|昨天|昨夜|今天凌晨|今早|刚才|晚上|睡了|睡眠|点睡", t):
        return None
    def hm(match, bedtime=False):
        if not match:
            return None
        period = match.group(1) or ""
        hh = int(match.group(2))
        mm = 30 if match.group(3) == "半" else int(match.group(3) or 0)
        if bedtime:
            if period in ("晚上", "昨晚", "半夜") and 7 <= hh < 12:
                hh += 12
            if hh == 12:
                hh = 0
        elif period in ("下午", "晚上", "傍晚") and hh < 12:
            hh += 12
        if hh > 23 or mm > 59:
            return None
        return "%02d:%02d" % (hh, mm)
    bt = re.search(r"(晚上|凌晨|半夜|昨晚)?\s*(\d{1,2})\s*(?:点|:|：)\s*(半|\d{1,2})?\s*(?:睡|入睡|上床)", t)
    wk = re.search(r"(早上|上午|今早|第二天|早晨|下午|晚上)?\s*(\d{1,2})\s*(?:点|:|：)\s*(半|\d{1,2})?\s*(?:起|醒|起床)", t)
    start_hm, wake_hm = hm(bt, True), hm(wk)
    minutes = None
    m = re.search(r"(?:(\d+(?:\.\d+)?)|([一二两三四五六七八九十]+))\s*个?\s*(半)?\s*(?:小时|钟头|h)\s*(?:(\d+)\s*(?:分钟|分|min))?", t)
    if m:
        htxt, cntxt, half, mtxt = m.groups()
        hours = float(htxt) if htxt else float(_cn_num(cntxt) or 0)
        if half:
            hours += 0.5
        minutes = int(round(hours * 60)) + (int(mtxt) if mtxt else 0)
    else:
        m2 = re.search(r"(\d+)\s*(?:分钟|分|min)", t)
        if m2 and ("睡了" in t or "睡眠" in t):
            minutes = int(m2.group(1))
    if not minutes and start_hm and wake_hm:
        sh, sm = map(int, start_hm.split(":")); wh, wm = map(int, wake_hm.split(":"))
        st = sh * 60 + sm; wk2 = wh * 60 + wm
        if wk2 <= st:
            wk2 += 1440
        minutes = wk2 - st
    if not minutes or minutes < 30 or minutes > 1440:
        return None
    return minutes, start_hm, wake_hm


def parse_fast_command(text: str, context: dict | None = None):
    """Return (reply, action_dict) when text is a recognized watch command."""
    raw = (text or "").strip()
    t = normalize(raw)
    if not t:
        return None
    low = t.lower()
    ctx = context if isinstance(context, dict) else {}
    sleep = _parse_sleep_log(t)
    if sleep:
        minutes, start_hm, wake_hm = sleep
        hours, rem = divmod(minutes, 60)
        dur = ((("%d小时%d分钟" % (hours, rem)) if rem else ("%d小时" % hours)) if hours else ("%d分钟" % rem))
        reply = "记下啦，昨晚睡了%s。" % dur
        if minutes < 420:
            reply += "睡得有点少，中午记得补个觉呀。"
        elif start_hm and wake_hm:
            try:
                sh = int(start_hm.split(":")[0])
                if sh >= 24 or sh <= 4:
                    reply += "睡得太晚啦，今晚早点休息哦。"
            except Exception:
                pass
        act = {"action": "sleep_log", "minutes": minutes}
        if start_hm and wake_hm:
            act["text"] = "%s-%s" % (start_hm, wake_hm)
        return reply, act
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
    phone_in_call = bool(ctx.get("phone_mode")) or bool(ctx.get("phone_call"))
    hangup_req = (
        re.fullmatch(r"(?:挂断|挂掉)(?:电话|通话)?(?:吧|啊|呀|啦)?", t)
        or re.fullmatch(r"(?:结束|退出)(?:电话模式|通话)(?:吧|啊|呀|啦)?", t)
        or re.fullmatch(r"(?:不要|别)(?:再)?打了(?:吧|啊|呀|啦)?", t)
        or re.fullmatch(r"(?:你|您)?(?:来|主动)?(?:挂断|挂掉|挂)(?:电话|通话)?(?:吧|啊|呀|啦)?", t)
        or re.fullmatch(r"(?:可以|好了|那就|那咱们|我们)(?:挂|挂了|挂断|挂断吧|挂了吧)(?:啦|呀|啊)?", t)
        or re.fullmatch(r"(?:现在)?可以挂了(?:啦|呀|啊)?", t)
        or re.fullmatch(r"(?:那|那就|好吧|行了|好啦|嗯)?(?:我)?挂(?:了|啦)(?:[，,]?(?:拜拜|再见|晚安|啦|咯|哦|呀|吧))*", t)
        or re.fullmatch(r"(?:那|那就|先)?(?:不聊了|先这样|下次聊|回头聊|回头见)(?:[，,]?(?:拜拜|再见|晚安))*[吧啦呀哦]*", t)
    )
    if phone_in_call and hangup_req:
        # Say goodbye first; the watch waits for TTS playback to finish, plays
        # the drop tone and only then closes the call.
        return "好呀，那先聊到这儿，拜拜啦。", {"action": "phone_hangup"}
    if (not phone_in_call) and hangup_req:
        return "好呀，挂啦。", {"action": "voice_close"}
    if phone_in_call and re.fullmatch(
            r"(?:嗯|好|那|那么)?(?:拜拜|再见|晚安|我(?:先|要)?睡了|先睡了|先这样|回头聊|下次聊)(?:啦|了|呀|哦|吧)?", t):
        if ("晚安" in t) or ("睡" in t):
            return "晚安呀，做个好梦。", {"action": "phone_hangup"}
        return "好呀，拜拜，回头再聊。", {"action": "phone_hangup"}
    if phone_in_call and (
            re.search(r"(?:别|不要|不用|停止|取消)(?:再)?主动(?:找话题|搭话|说话|问话|开口|提问|聊)?", t)
            or re.fullmatch(r"(?:先|暂时)?安静(?:一点|点|一下)?(?:听(?:我)?说)?(?:吧|啊|呀|啦)?", t)
            or re.fullmatch(r"(?:先)?别说话(?:吧|啊|呀|啦)?", t)):
        return "好呀，我先安静听着。", {"action": "phone_proactive_off"}
    if phone_in_call and (
            re.search(r"(?:可以|请|你)?主动(?:一点|点|搭话|找话题|问话|开口|跟我聊|和我聊|提问|聊聊)", t)
            or re.search(r"继续主动(?:找|提出?)?话题", t)
            or re.fullmatch(r"(?:开启|打开|恢复|继续)主动(?:搭话|话题)?(?:吧|啊|呀|啦)?", t)):
        return "好呀，我会主动和你聊的。", {"action": "phone_proactive_on"}

    # ---- health / device / reminders (deterministic, answered without the LLM)
    res = _match_health_control(t, ctx)
    if res is not None:
        return res
    res = _match_health_rule(t, ctx)
    if res is not None:
        return res
    res = _parse_reminder_command(t, ctx)
    if res is not None:
        reply, action = res
        if reply is None:
            return None
        return reply, action
    # Read-only health / device questions are intentionally NOT answered by
    # fixed templates here: returning None sends the full sentence to the LLM,
    # which reads context.health / context.device_info and writes its own
    # summary.  Only real actions (monitor/refresh/rules/reminders) and the
    # basic connectivity/battery status above stay deterministic.

    # ---- voice announcement (conflict-safe proactive speech) toggle
    if re.fullmatch(r"(?:开启|打开|启用|开)(?:小腕)?(?:的)?(?:语音播报(?:通知)?|播报通知|通知播报|语音通知|语音播报开关)(?:吧|啊|呀|啦)?", t):
        return "好呀，语音播报已开启。", {"action": "announce_on"}
    if re.fullmatch(r"(?:关闭|关掉|停用|取消|关)(?:小腕)?(?:的)?(?:语音播报(?:通知)?|播报通知|通知播报|语音通知|语音播报开关)(?:吧|啊|呀|啦)?", t):
        return "好呀，语音播报已关闭。", {"action": "announce_off"}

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
            "unknown_sources": "未知来源", "dnd": "勿扰", "notification_access": "通知使用权",
            "health_connect": "健康连接",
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

    # music: NetEase Cloud Music watch — search and play a specific song
    rw = raw.strip("，。！？!? \t\n")

    def _song_query(raw_q: str) -> str:
        q = (raw_q or "").strip("：:，,。！!？? ")
        q = re.sub(r"^(?:一首|首|歌曲|首歌|一下|那首|这首)\s*", "", q)
        q = re.sub(r"(?:这首歌|的歌|吧|呀|好吗|可以吗|谢谢)$", "", q).strip()
        return q

    _MUSIC_STOP = {"", "歌", "歌曲", "音乐", "歌单", "电台", "吧", "啊", "呀", "一首", "首歌", "歌儿", "歌曲名"}

    def _music_query_ok(q: str) -> bool:
        if not q or q in _MUSIC_STOP:
            return False
        # Never hijack volume / transport / device controls such as “播放音量调到25”.
        if re.search(r"音量|调到|调大|调小|大声|小声|静音|亮度|屏幕|设置|打开|关闭|暂停|停止|下一首|上一首|音乐|歌曲|歌单|电台|声音|播放器|视频|电话|语音", q):
            return False
        return True

    m = re.match(r"^(?:用|打开|通过)?\s*(?:网易云音乐|网易云|云音乐)\s*(?:来|给我|帮我)?\s*(?:播放|放|听|搜|搜索)\s*(?:一下|一首|歌曲|首歌)?\s*[：:，,]?\s*(.+?)\s*$", rw)
    if m:
        q = _song_query(m.group(1))
        if _music_query_ok(q):
            return "好呀，用网易云给你放《%s》。" % q[:30], {"action": "music_play", "target": q}
    m = re.match(r"^(?:帮我|给我|我想|我要)?\s*(?:播放|放|来)\s*(?:一首|首|一下)?\s*(.+?)\s*(?:这首歌|的歌)?\s*(?:吧|呀|好吗)?$", rw)
    if m:
        q = _song_query(m.group(1))
        if _music_query_ok(q):
            return "好呀，用网易云给你放《%s》。" % q[:30], {"action": "music_play", "target": q}
    m = re.match(r"^(?:我想听|我要听|想听)\s*(.+?)\s*(?:这首歌)?\s*(?:吧|呀|好吗)?$", rw)
    if m:
        q = _song_query(m.group(1))
        if _music_query_ok(q) and len(q) <= 20 and not re.search(r"^(?:你|我|他|她|它|这|那|一下)|说话|声音|唱歌|什么", q):
            return "好呀，用网易云给你放《%s》。" % q[:30], {"action": "music_play", "target": q}

    # Amap Watch navigation: plan a walking/cycling route and start navigation
    nav_mode = "ride" if re.search(r"骑车|骑行|自行车|单车|bike|cycling", rw, re.I) else "walk"
    m = re.match(r"^(?:帮我|给我|请)?\s*(?:用)?\s*(?:高德(?:地图)?|地图)?\s*(?:骑行|骑车|步行|走路)?\s*(?:导航|带路|带我|领路)\s*(?:一下)?\s*(?:去|到)\s*(.+?)\s*(?:怎么走|吧|呀|好吗)?$", rw)
    if m:
        dest = m.group(1).strip("：:，,。 ")
        dest = re.sub(r"^(?:目的地|地点)\s*", "", dest)
        if dest:
            label = "骑行" if nav_mode == "ride" else "步行"
            return "好呀，正在用高德给你规划去%s的%s路线～" % (dest[:24], label), {"action": "amap_navigate", "target": dest, "mode": nav_mode}

    # per-stream volume: assistant / media / system / ring / notification / alarm / voice_call
    volume = _parse_volume_command(t)
    if volume is not None:
        return volume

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
    if re.fullmatch(r"(?:新建|新开|创建|另开|另建|建|开)(?:一个|个)?(?:新的?)?(?:会话|对话)(?:吧|啊|呀)?", t):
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

    # ---- wake word / close
    if re.fullmatch(r"(打开|开启|启用)(语音)?唤醒(词)?(吧|啊)?", t):
        return "好呀，打开语音唤醒。", {"action": "wakeword_on"}
    if re.fullmatch(r"(关闭|停用|禁用|关掉)(语音)?唤醒(词)?(吧|啊)?", t):
        return "好呀，关闭语音唤醒。", {"action": "wakeword_off"}
    if re.fullmatch(r"(退出语音|关闭语音|关闭助手|退出助手|结束语音|退出|关闭|结束)(吧|啊)?", t):
        return "好呀，退出。", {"action": "voice_close"}

    # ---- prompt current session
    m = re.match(
        r"(?:跟|对|给)?(?:当前)?(?:会话|对话)"
        r"(?:(?:发消息|发送|发)[，,、]?(?:说|讲|告诉它|告诉)?|(?:说|讲|告诉它|告诉))"
        r"[：:，,]?(.+)$", t)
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
    # "跟他说… / 告诉她… / 对它说…": speak to the already-open session.
    m = re.match(
        r"^(?:跟|对|向|和|告诉|通知)(?:它|他|她|ta)(?:说|讲|发消息|发送|告诉|通知)?[：:，,]?(.+)$",
        t, re.I)
    if m:
        text_out = m.group(1).strip("：:，, ")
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
         or re.match(r"(?:找一下|找找|找一找)(.+?)(?:的会话)$", t))
    if m:
        q = _clean_session_query(m.group(1))
        if q and q not in ("设置", "审批", "待审批", "首页"):
            lookup = _lookup_session(q, ctx)
            if lookup["has_catalog"]:
                # With the full directory there is no need to jump to the
                # filter page: list the matches and let the user pick one.
                if lookup["unique"] is not None:
                    hit = lookup["unique"]
                    return ("找到这个会话：%s。要打开它吗？"
                            % _session_candidates_text([hit], 1)), None
                return _session_guidance_reply(q, lookup, kind="search"), None
            return "好呀，筛选包含「%s」的会话。" % q, {"action": "session_search", "target": q}

    # ---- "给X发消息说 Y" / "给X发消息：Y" / "给X发消息 Y" (no 会话 word needed)
    m = _SESSION_GIVE_MESSAGE_RE.match(t)
    if m:
        q = m.group("q").strip("：: ，,")
        body = m.group("body").strip("：:，,。、 ")
        if q and body:
            if _clean_session_query(q) in ("当前", "现在", "这个", "本会话") or \
                    normalize(q) in ("当前", "现在", "这个", "本会话"):
                if not current_id:
                    return "现在不在会话里，请先打开一个会话。", None
                return "好呀，发给当前会话。", {"action": "prompt_current", "text": body}
            if _is_session_reference(q):
                return None
            result = _session_send_result(q, body, ctx)
            if result is not None:
                return result

    # ---- send to a named session without the 打开 verb:
    #      "在X会话里说…" / "给X会话发消息说…" / "告诉X会话…" / "去X会话说…"
    m = (_SESSION_IN_SESSION_RE.match(t) or _SESSION_TELL_SESSION_RE.match(t))
    if m:
        if _looks_like_new_session_command(t):
            # e.g. "在闲聊工作区中新建一个会话，告诉它 你好" is a create-session
            # request, not an attempt to send to a session named 闲聊…新建一个.
            return None
        q = m.group("q").strip("：: ，,")
        body = m.group("body").strip("：:，,。、 ")
        if q and body:
            if _clean_session_query(q) in ("当前", "现在", "这个", "本会话") or \
                    normalize(q) in ("当前", "现在", "这个", "本会话"):
                if not current_id:
                    return "现在不在会话里，请先打开一个会话。", None
                return "好呀，发给当前会话。", {"action": "prompt_current", "text": body}
            if _is_session_reference(q):
                return None
            result = _session_send_result(q, body, ctx)
            if result is not None:
                return result

    # ---- open a session and send it a message in one utterance
    if "会话" in t or "对话" in t:
        m = _SESSION_OPEN_SEND_RE.match(t) or _SESSION_OPEN_LEAD_SEND_RE.match(t)
    else:
        m = _SESSION_OPEN_SEND_NO_WORD_RE.match(t)
    if m:
        q = m.group("q").strip("：: ，,")
        body = m.group("body").strip("：:，,。、 ")
        if _looks_like_new_session_command(t):
            return None
        if _clean_session_query(q) == "当前" and body:
            if not current_id:
                return "现在不在会话里，请先打开一个会话。", None
            return "好呀，发给当前会话。", {"action": "prompt_current", "text": body}
        if _is_session_reference(q):
            return None
        if q and body and q not in ("设置", "审批", "待审批", "首页") and \
                not re.match(r"^(?:系统|手表|wifi|蓝牙|显示|声音|位置|开发者|无障碍|天气|音乐|闹钟)", q, re.I):
            result = _session_send_result(q, body, ctx)
            if result is not None:
                return result

    # ---- "打开 X 会话，看看内容 / 总结一下": open for inspection, not send
    if "会话" in t or "对话" in t:
        mi = _SESSION_OPEN_INSPECT_RE.match(t) or _SESSION_OPEN_LEAD_INSPECT_RE.match(t)
    else:
        mi = None
    if mi:
        q = mi.group("q").strip("：: ，,")
        if _looks_like_new_session_command(t):
            return None
        if q and q not in ("设置", "审批", "待审批", "首页") and \
                not re.match(r"^(?:系统|手表|wifi|蓝牙|显示|声音|位置|开发者|无障碍|天气|音乐|闹钟)", q, re.I):
            if _is_session_reference(q):
                return None
            lookup = _lookup_session(q, ctx)
            if not lookup["has_catalog"]:
                return "好呀，打开%s。" % q, {"action": "session_open", "target": q}
            if lookup["unique"] is not None:
                hit = lookup["unique"]
                return "好呀，打开《%s》，我看看里面的消息。" % (hit.get("title") or q), {
                    "action": "session_open", "target": str(hit.get("id") or q)}
            return _session_guidance_reply(q, lookup, kind="open"), None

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
    m = re.match(r"(?:打开|切换到|切到|进入)(?:一下)?(?:会话)?(.+?)(?:会话|对话)?(?:吧|啊|呀)?$", t)
    if m:
        q = m.group(1).strip("：: ")
        if _looks_like_new_session_command(t):
            return None
        if q and q not in ("设置", "审批", "待审批", "首页"):
            if _is_session_reference(q):
                return None
            lookup = _lookup_session(q, ctx)
            if not lookup["has_catalog"]:
                return "好呀，打开%s。" % q, {"action": "session_open", "target": q}
            if lookup["unique"] is not None:
                hit = lookup["unique"]
                return "好呀，打开《%s》。" % (hit.get("title") or q), {
                    "action": "session_open", "target": str(hit.get("id") or q)}
            return _session_guidance_reply(q, lookup, kind="open"), None
    return None
