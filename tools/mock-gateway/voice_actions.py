"""Fast deterministic voice-command parsing for the watch assistant.

The standalone VoiceAgent can also call the LLM tool `watch_action`, but common
operations (navigation, approvals, sessions, wake-word/volume) are recognized
locally so they work with low latency and without depending on the model.
"""
import json
import re

__all__ = ["parse_fast_command", "normalize", "extract_number", "ALLOWED_ACTIONS"]

ALLOWED_ACTIONS = {
    "navigate", "session_open", "session_current", "session_new", "session_cancel",
    "session_settings", "approval_allow", "approval_deny", "wakeword_on", "wakeword_off",
    "volume_up", "volume_down", "volume_set", "prompt_current", "voice_close",
    "session_rename", "session_pin", "session_unpin", "session_archive", "session_unarchive",
    "session_effort", "session_model", "session_search",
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


def parse_fast_command(text: str, context: dict | None = None):
    """Return (reply, action_dict) when text is a recognized watch command."""
    raw = (text or "").strip()
    t = normalize(raw)
    if not t:
        return None
    ctx = context if isinstance(context, dict) else {}
    has_pending = _ctx_int(ctx, "pending_approvals") > 0
    has_running = _ctx_int(ctx, "running_sessions") > 0
    current_id = str(ctx.get("session_id") or "")

    # ---- navigation
    if re.fullmatch(r"(回到|回|打开|去)?(首页|主页|主界面|会话列表|会话页)", t) or t in ("回首页", "回主页", "返回首页", "返回主页"):
        return "好的，回到首页。", {"action": "navigate", "target": "home"}
    if re.fullmatch(r"(返回|返回上一页|后退|上一页)(吧|啊)?", t):
        return "好的，返回。", {"action": "navigate", "target": "back"}
    if re.fullmatch(r"(打开|去|进入|跳到)?(系统)?设置(页)?", t) or t in ("打开连接设置", "连接设置"):
        return "好的，打开设置。", {"action": "navigate", "target": "settings"}
    if re.fullmatch(r"(打开|去|进入|查看|看看|看)?(待审批|审批中心|审批列表|审批)(页)?", t):
        return "好的，打开审批。", {"action": "navigate", "target": "approvals"}

    # ---- approvals
    if re.fullmatch(r"(允许|允许一次|同意|批准|确认允许)(吧|啊|这一次|这次)?", t):
        if not has_pending:
            return "现在没有待审批的事项。", None
        return "好的，允许这一次。", {"action": "approval_allow"}
    if re.fullmatch(r"(拒绝|不允许|驳回|不同意|不同意执行)(吧|啊|这一次|这次)?", t):
        if not has_pending:
            return "现在没有待审批的事项。", None
        return "好的，已拒绝。", {"action": "approval_deny"}

    # ---- session lifecycle
    m = re.match(r"(?:在)?工作区(.+?)(?:里|中|下)?(?:新建|创建|开)(?:一个|个)?(?:新的?)?(?:会话|对话)(吧|啊)?$", t)
    if m:
        ws = m.group(1).strip("：: ")
        if ws:
            return "好的，在工作区%s新建会话。" % ws, {"action": "session_new", "target": ws}
    if re.fullmatch(r"(新建|创建|开)(一个|个)?(新的?)?(会话|对话)(吧|啊)?", t):
        return "好的，新建一个会话。", {"action": "session_new"}
    if re.fullmatch(r"(停止|停下|停一下|停止生成|停止任务|停止当前任务|取消当前任务)(吧|啊)?", t):
        if not has_running:
            return "现在没有正在运行的任务。", None
        return "好的，停止当前任务。", {"action": "session_cancel"}
    # ---- model switching (DSH session model selection)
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
            return "还没拿到模型列表，请先打开一次会话设置里的模型列表，再让我切换。", None
        hit = _find_model(q, ctx)
        if hit is None:
            return "没有找到模型「%s」，可以说出更完整的模型名。" % q, None
        name = str(hit.get("name") or hit.get("id") or q)
        return "好的，把当前会话模型切换到%s。" % name, {
            "action": "session_model",
            "target": str(hit.get("id") or ""),
            "provider": str(hit.get("provider") or ""),
            "name": name,
        }

    # ---- reasoning effort (DSH session model selection)
    m = re.search(r"(?:思考|推理)?(?:强度|深度|力度|努力程度)(?:调到|设为|设置到|设置成|改成|换到|到)?(关闭|最低|低|均衡|中|高|更高|最高|极致)", t)
    if m:
        label = m.group(1)
        code = {"关闭": "off", "最低": "low", "低": "low", "均衡": "medium", "中": "medium",
                "高": "high", "更高": "xhigh", "最高": "max", "极致": "ultra"}.get(label, "")
        if not code:
            return None
        if not current_id:
            return "现在不在会话里，请先打开一个会话。", None
        return "好的，思考强度调到%s。" % label, {"action": "session_effort", "target": code}

    # ---- current session management (rename / pin / archive)
    m = re.match(r"(?:把)?(?:当前)?(?:会话|对话)(?:重命名为|重命名成|重命名|改名为|改名成|改名|名字改成|命名为|改成)(.+)$", t)
    if not m:
        m = re.match(r"(?:重命名为|重命名|改名为|改名)(?:当前)?(?:会话|对话)?(?:为|成)?(.+)$", t)
    if m:
        title = m.group(1).strip("：: ")
        if not current_id:
            return "现在不在会话里，请先打开一个会话。", None
        if not title:
            return "要改成什么名字？", None
        return "好的，把当前会话改名为%s。" % title, {"action": "session_rename", "text": title}
    if re.fullmatch(r"(?:把)?(?:当前)?(?:会话|对话)置顶(吧|啊)?", t) or re.fullmatch(r"置顶(?:当前)?(?:会话|对话)(吧|啊)?", t):
        if not current_id:
            return "现在不在会话里，请先打开一个会话。", None
        return "好的，置顶当前会话。", {"action": "session_pin"}
    if re.fullmatch(r"(?:取消|解除)(?:当前)?(?:会话|对话)?置顶(?:当前)?(?:会话|对话)?(吧|啊)?", t) or re.fullmatch(r"(?:把)?(?:当前)?(?:会话|对话)(?:取消|解除)置顶(吧|啊)?", t):
        if not current_id:
            return "现在不在会话里，请先打开一个会话。", None
        return "好的，取消置顶。", {"action": "session_unpin"}
    if re.fullmatch(r"(?:把)?(?:当前)?(?:会话|对话)归档(吧|啊)?", t) or re.fullmatch(r"归档(?:当前)?(?:会话|对话)(吧|啊)?", t):
        if not current_id:
            return "现在不在会话里，请先打开一个会话。", None
        return "好的，归档当前会话。", {"action": "session_archive"}
    if re.fullmatch(r"(?:恢复归档|取消归档|恢复)(?:当前)?(?:会话|对话)?(吧|啊)?", t) or re.fullmatch(r"(?:把)?(?:当前)?(?:会话|对话)(?:恢复归档|取消归档)(吧|啊)?", t):
        if not current_id:
            return "现在不在会话里，请先打开一个会话。", None
        return "好的，恢复归档。", {"action": "session_unarchive"}
    if re.fullmatch(r"(打开)?(当前)?(会话设置|聊天设置)(吧|啊)?", t):
        if not current_id:
            return "现在不在会话里，请先打开一个会话。", None
        return "好的，打开当前会话设置。", {"action": "session_settings"}
    if re.fullmatch(r"(打开|回到|查看|看看)?当前会话(吧|啊)?", t):
        if not current_id:
            return "现在不在会话里，请先说出要打开的会话标题。", None
        return "好的，回到当前会话。", {"action": "session_current"}

    # ---- wake word / volume / close
    if re.fullmatch(r"(打开|开启|启用)(语音)?唤醒(词)?(吧|啊)?", t):
        return "好的，打开语音唤醒。", {"action": "wakeword_on"}
    if re.fullmatch(r"(关闭|停用|禁用|关掉)(语音)?唤醒(词)?(吧|啊)?", t):
        return "好的，关闭语音唤醒。", {"action": "wakeword_off"}
    if re.fullmatch(r"(音量|声音)?(大一点|大点|调大|增大|大一些|大声点)(音量)?(吧|啊)?", t) or t in ("大声点", "大点声"):
        return "好的，音量大一点。", {"action": "volume_up"}
    if re.fullmatch(r"(音量|声音)?(小一点|小点|调小|减小|小一些|小声点)(音量)?(吧|啊)?", t) or t in ("小声点", "小点声"):
        return "好的，音量小一点。", {"action": "volume_down"}
    if re.fullmatch(r"(静音|闭嘴|别说话|安静|把声音关掉|关闭声音)(吧|啊)?", t):
        return "好的，已静音。", {"action": "volume_set", "target": "0"}
    if re.fullmatch(r"(取消静音|恢复声音|恢复音量|打开声音)(吧|啊)?", t):
        return "好的，恢复音量。", {"action": "volume_set", "target": "50"}
    m = re.match(r"(音量|声音)(调到|设为|设置到|设置成|到)?(\d{1,3})(%|格|％)?", t)
    if m:
        n = extract_number(m.group(3))
        if n is not None:
            return "好的，音量调到百分之%d。" % min(100, max(0, n)), {"action": "volume_set", "target": str(min(100, max(0, n)))}
    if re.fullmatch(r"(退出语音|关闭语音|关闭助手|退出助手|结束语音|退出|关闭|结束)(吧|啊)?", t):
        return "好的，退出。", {"action": "voice_close"}

    # ---- prompt current session
    m = re.match(r"(?:跟|对|给)?(?:当前)?(?:会话|对话)(?:说|发送|发|告诉它|告诉)(.+)$", t)
    if m:
        text_out = m.group(1).strip("：: ")
        if not text_out:
            return None
        if not current_id:
            return "现在不在会话里，请先打开一个会话。", None
        return "好的，发给当前会话。", {"action": "prompt_current", "text": text_out}
    m = re.match(r"(?:帮我)?(?:发送|发)到(?:当前)?(?:会话|对话)(.+)$", t)
    if m:
        text_out = m.group(1).strip("：: ")
        if text_out:
            if not current_id:
                return "现在不在会话里，请先打开一个会话。", None
            return "好的，发给当前会话。", {"action": "prompt_current", "text": text_out}

    # ---- filter the session list by a keyword (DSH Watch-style history search)
    if re.fullmatch(r"(?:清除|取消|清空)(?:会话)?(?:搜索|筛选)(?:结果|条件)?(?:吧|啊)?", t) or t in ("清除筛选", "取消筛选"):
        return "好的，清除会话筛选。", {"action": "session_search", "target": ""}
    m = re.match(r"(?:搜索|查找|筛选|找一下|找找)(?:会话)?(.+?)(?:的会话)?$", t)
    if m:
        q = re.sub(r"^(?:关于|有关)", "", m.group(1).strip("：: "))
        if q and q not in ("设置", "审批", "待审批", "首页"):
            return "好的，筛选包含「%s」的会话。" % q, {"action": "session_search", "target": q}

    # ---- open a session by title/query (must come after the specific commands above)
    m = re.match(r"(?:打开|切换到|切到|进入)(?:会话)?(.+?)(?:会话)?(?:吧|啊)?$", t)
    if m:
        q = m.group(1).strip("：: ")
        # Do not treat "打开设置" etc. as a session title (already handled above).
        if q and q not in ("设置", "审批", "待审批", "首页"):
            hit = _find_session(q, ctx)
            if hit is not None:
                return "好的，打开%s。" % (hit.get("title") or "会话"), {"action": "session_open", "target": str(hit.get("id") or q)}
            if _session_list(ctx):
                return "没找到叫「%s」的会话，请说更完整的标题。" % q, None
            # Without context (e.g., simple test), still emit the action and let the watch resolve it.
            return "好的，打开%s。" % q, {"action": "session_open", "target": q}
    return None
