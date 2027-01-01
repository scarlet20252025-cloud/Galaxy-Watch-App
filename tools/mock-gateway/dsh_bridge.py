#!/usr/bin/env python3
"""Bridge DSH Watch relay REST API into the WatchAgent WebSocket protocol.

The DSH relay (DING-HAO-RAN/dsh-watch) signs DSH cookies, trims the huge DSH
session payloads and exposes simple REST endpoints.  This module polls those
endpoints and maps real DSH sessions/messages/approvals into the JSON shape the
watch expects.  It is intentionally poll-based for the MVP: DSH event streams
stay inside the relay; the watch gets full snapshots whenever state changes.

Supported relay endpoints used here:
  GET  /api/sessions
  GET  /api/session?id=<sessionId>
  GET  /api/approvals
  POST /api/send              {"sessionId", "text"}
  POST /api/approval          {"eventId", "decision": "allowed-once"|"rejected"}
"""
import asyncio
import datetime
import json
import os
import threading
import time
import urllib.parse
import urllib.request
from concurrent.futures import ThreadPoolExecutor


class DshRelayError(RuntimeError):
    pass


class DshRelayClient:
    def __init__(self, base_url, token):
        self.base_url = base_url.rstrip("/")
        self.token = token

    def _request(self, method, path, body=None, timeout=30):
        url = self.base_url + path
        headers = {"Authorization": "Bearer " + self.token, "Accept": "application/json"}
        data = None
        if body is not None:
            data = json.dumps(body).encode("utf-8")
            headers["Content-Type"] = "application/json"
        req = urllib.request.Request(url, data=data, headers=headers, method=method)
        try:
            with urllib.request.urlopen(req, timeout=timeout) as r:
                raw = r.read().decode("utf-8")
                return json.loads(raw) if raw else {}
        except Exception as e:
            close = getattr(e, "close", None)
            if callable(close):
                try:
                    close()
                except Exception:
                    pass
            raise DshRelayError("%s %s failed: %s" % (method, path, e))

    def get(self, path):
        return self._request("GET", path)

    def post(self, path, body):
        return self._request("POST", path, body)

    def upload_file(self, sid, name, base64_data):
        """POST /api/upload {"id", "name", "base64"} -> {"ok", "name", "path", "bytes"}."""
        body = {"id": sid, "name": name, "base64": base64_data}
        return self._request("POST", "/api/upload", body, timeout=90)

    def get_sessions(self):
        return self.get("/api/sessions")

    def get_session(self, sid, through=None):
        url = "/api/session?id=" + urllib.parse.quote(str(sid), safe="")
        if through is not None and int(through) > 0:
            url += "&through=" + str(int(through))
        return self.get(url)

    def get_approvals(self):
        return self.get("/api/approvals")

    def send_prompt(self, sid, text, mode="queue"):
        body = {"sessionId": sid, "text": text}
        if mode in ("queue", "steer"):
            body["mode"] = mode
        return self.post("/api/send", body)

    def cancel(self, sid):
        return self.post("/api/cancel", {"sessionId": sid})

    def _resolve_workspace_cwd(self, workspace):
        """Map a workspace display name (project) to its DSH cwd path."""
        ws = str(workspace or "").strip()
        if not ws:
            return ""
        if ("\\" in ws) or ("/" in ws) or (len(ws) > 2 and ws[1] == ":"):
            return ws
        try:
            rows = (self.get_sessions() or {}).get("sessions") or []
        except Exception:
            rows = []
        for row in rows:
            cwd = str(row.get("cwd") or "")
            project = str(row.get("project") or "")
            if cwd and (project == ws or cwd.replace("\\", "/").rstrip("/").split("/")[-1] == ws):
                return cwd
        return ""

    def create_session(self, workspace=""):
        ws = str(workspace or "").strip()
        if not ws:
            return self.post("/api/create", {})
        # Ask the relay to resolve the workspace name/path to its DSH WorkspaceId
        # and create the Session *inside* that Workspace (joins the workspace
        # table so the DSH desktop UI sees it). Keep cwd as a fallback for older
        # relays that don't understand `workspace`.
        body = {"workspace": ws}
        cwd = self._resolve_workspace_cwd(ws)
        if cwd:
            body["cwd"] = cwd
        return self.post("/api/create", body)

    def set_model(self, sid, provider, model, effort=""):
        body = {"sessionId": sid, "provider": provider, "model": model}
        if effort:
            body["effort"] = effort
        return self.post("/api/model", body)

    def get_models(self):
        return self.get("/api/models")

    def session_action(self, sid, action, title=""):
        body = {"id": sid, "action": action}
        if title:
            body["title"] = title
        return self.post("/api/session/action", body)

    def get_session_state(self):
        return self.get("/api/session-state")

    def rename_session(self, sid, title):
        self.client.session_action(sid, "rename", title=title)
        return True

    def session_action(self, sid, action):
        self.client.session_action(sid, action)
        return True

    def resolve_approval(self, event_id, allowed):
        decision = "allowed-once" if allowed else "rejected"
        return self.post("/api/approval", {"eventId": event_id, "decision": decision})


def load_token(token_file="", token="", base_url="", code="", log=print):
    """Resolve a relay token from file/env/argument, optionally pairing with code."""
    if token:
        return token.strip()
    token_file = token_file or os.environ.get("DSH_RELAY_TOKEN_FILE", "")
    if token_file and os.path.isfile(token_file):
        value = open(token_file, encoding="utf-8").read().strip()
        if value:
            return value
    env_token = os.environ.get("DSH_RELAY_TOKEN", "").strip()
    if env_token:
        return env_token
    pair_code = code or os.environ.get("DSH_RELAY_CODE", "")
    if base_url and pair_code:
        body = json.dumps({"code": pair_code}).encode("utf-8")
        req = urllib.request.Request(
            base_url.rstrip("/") + "/api/pair", data=body,
            headers={"Content-Type": "application/json"}, method="POST")
        with urllib.request.urlopen(req, timeout=20) as r:
            data = json.loads(r.read().decode("utf-8"))
        if not data.get("ok") or not data.get("token"):
            raise DshRelayError("relay pairing failed: %s" % data)
        value = data["token"].strip()
        if token_file:
            try:
                with open(token_file, "w", encoding="utf-8") as f:
                    f.write(value)
            except OSError as e:
                log("could not save relay token:", e)
        return value
    raise DshRelayError("no DSH relay token: provide --dsh-token-file, DSH_RELAY_TOKEN, or --dsh-code")


def _fmt_time(ms):
    try:
        if ms:
            return time.strftime("%H:%M", time.localtime(float(ms) / 1000.0))
    except Exception:
        pass
    return ""


def _collapse(text, limit):
    return " ".join((text or "").split())[:limit]


def select_sessions_with_workspaces(raw_list, created_blank, created_ids, limit):
    """Pick the sessions shown on the watch.

    Keep newly created blank sessions pinned first, then make sure every
    workspace gets its newest representative (preferring a non-blank session
    when one exists), and finally fill remaining slots with the newest
    non-blank sessions. Without the per-workspace step a quiet workspace such
    as 闲聊 or 作业 falls outside the top-N newest list and disappears.
    """
    limit = max(1, int(limit))
    selected = []
    seen = set()

    def add(row):
        sid = str(row.get("id") or "")
        if sid == "" or sid in seen:
            return
        seen.add(sid)
        selected.append(row)

    for row in created_blank:
        if len(selected) >= limit:
            break
        add(row)

    representatives = {}
    for row in raw_list:
        if row.get("subagent") or not row.get("id"):
            continue
        sid = str(row.get("id"))
        if sid in created_ids:
            continue
        key = str(row.get("project") or row.get("projectPath") or "")
        current = representatives.get(key)
        if current is None or (current.get("blank") and not row.get("blank")):
            representatives[key] = row

    for row in representatives.values():
        if len(selected) >= limit:
            break
        add(row)

    for row in raw_list:
        if len(selected) >= limit:
            break
        if row.get("subagent") or row.get("blank") or not row.get("id"):
            continue
        if str(row.get("id")) in created_ids:
            continue
        add(row)

    # Keep the relay's running/newest-first order for everything except the
    # freshly created blank sessions, which stay pinned at the top.
    selected_ids = {str(row.get("id") or "") for row in selected}
    ordered = []
    ordered_ids = set()

    def append_ordered(row):
        sid = str(row.get("id") or "")
        if sid in selected_ids and sid not in ordered_ids:
            ordered_ids.add(sid)
            ordered.append(row)

    for row in created_blank:
        append_ordered(row)
    for row in raw_list:
        append_ordered(row)
    return ordered


class DshBridge:
    def __init__(self, gateway, base_url, token="", token_file="", session_limit=8, poll_seconds=3.0,
                 code="", log=print, use_events=False):
        self.gateway = gateway
        self.log = log
        self.session_limit = max(1, int(session_limit))
        self.poll_seconds = max(1.0, float(poll_seconds))
        token = load_token(token_file=token_file, token=token, base_url=base_url, code=code, log=log)
        self.client = DshRelayClient(base_url, token)
        self.last_key = None
        self._polling = False
        self._wake = None
        self.use_events = bool(use_events)
        self._loop = None
        self._events_stop = threading.Event()
        self._events_connected = False
        self._events_seen = 0
        # Newly-created blank DSH sessions are normally filtered out by the
        # `blank` check; keep them visible until their first message so voice
        # commands like "新建会话" can navigate straight into the new session.
        self._created_sessions = []
        # Full relay session directory for watch-side voice search and session
        # guidance: non-subagent, non-blank rows in relay order (up to 60).
        # Refreshed on every poll; independent from the session_limit watch list.
        self.session_index = []
        # Sessions explicitly opened from the watch (e.g. picked from the full
        # directory via voice search) but outside select_sessions_with_workspaces.
        # Appended to the poll selection until evicted (5 most recent).
        self._focus_sessions = []
        # sid -> (session-row change key, full /api/session detail). SSE events
        # only change one session; without this cache every event re-fetched
        # details for all 8 visible sessions via the relay.
        self._detail_cache = {}
        # Per-session recent message history accumulated from DSH's latest
        # batches (DSH only returns the newest batch, not the whole history).
        # Keep enough messages so leaving/re-entering a watch chat never drops
        # the user's sent message or recent replies.
        self.history_target = 30
        self.history_max = 60
        self._msg_cache = {}
        self._history_cursor = {}
        self._history_preload_done = set()

    @staticmethod
    def _msg_key(msg):
        seq = msg.get("seq")
        if seq is not None:
            return "seq:%s" % seq
        return "raw:%s:%s:%s" % (
            msg.get("role"), msg.get("time"), hash(str(msg.get("text") or "")))

    def _merge_messages(self, sid, msgs):
        cache = self._msg_cache.setdefault(sid, {})
        for m in msgs or []:
            if isinstance(m, dict):
                cache[self._msg_key(m)] = m
        def sort_key(item):
            try:
                return int(item[1].get("seq") or 0)
            except Exception:
                return 0
        ordered = sorted(cache.items(), key=sort_key)
        overflow = len(ordered) - self.history_max
        if overflow > 0:
            for k, _ in ordered[:overflow]:
                cache.pop(k, None)
            ordered = ordered[overflow:]
        return [m for _, m in ordered]

    def _ordered_messages(self, sid):
        cache = self._msg_cache.get(sid) or {}
        def sort_key(item):
            try:
                return int(item[1].get("seq") or 0)
            except Exception:
                return 0
        return [m for _, m in sorted(cache.items(), key=sort_key)]

    def ensure_history(self, sid, target=None, max_pages=32):
        """Hydrate a session's message cache from relay history pages.

        DSH's latest-batch response often contains only one message (e.g. an
        empty assistant placeholder). Older pages are requested through=beforeSeq
        until target messages are cached or no older page exists. Returns True
        when new messages were added.
        """
        target = int(target or self.history_target)
        before_count = len(self._msg_cache.get(sid, {}))
        detail = None
        cached = self._detail_cache.get(sid)
        if cached is not None:
            detail = cached[1]
        if detail is None:
            detail = self._fetch_session(sid)
        if detail:
            self._merge_messages(sid, detail.get("messages") or [])
        if sid in self._history_cursor:
            has_more, before = self._history_cursor[sid]
        else:
            has_more = bool((detail or {}).get("hasMore"))
            before = int((detail or {}).get("beforeSeq") or 0)
        pages = 0
        while (has_more and before > 0 and pages < max_pages and
               len(self._msg_cache.get(sid, {})) < target):
            try:
                older = self.client.get_session(sid, through=before)
            except Exception as e:
                self.log("DSH history preload failed for", sid, ":", e)
                break
            pages += 1
            om = older.get("messages") or []
            self._merge_messages(sid, om)
            nb = int(older.get("beforeSeq") or 0)
            hm = bool(older.get("hasMore"))
            if nb <= 0 or nb >= before:
                has_more = hm and nb > 0 and nb < before
                if nb > 0:
                    before = nb
                break
            before = nb
            has_more = hm
        self._history_cursor[sid] = (has_more, before)
        self._history_preload_done.add(sid)
        after_count = len(self._msg_cache.get(sid, {}))
        if after_count != before_count:
            self.log("DSH history hydrated:", sid[:18], "messages=%d pages=%d" % (after_count, pages))
            return True
        return False

    def _fetch_session(self, sid):
        try:
            return self.client.get_session(sid)
        except Exception as e:
            self.log("DSH session fetch failed for", sid, ":", e)
            return None

    @staticmethod
    def _map_message(sid, msg, fallback_seq):
        text = str(msg.get("text") or "")
        role = str(msg.get("role") or "assistant").lower()
        if role in ("user", "human"):
            role = "user"
        elif role in ("assistant", "agent"):
            role = "agent"
        else:
            role = "system"
        seq = msg.get("seq", fallback_seq)
        try:
            seq_num = int(seq)
        except (TypeError, ValueError):
            seq_num = 0
        tools_raw = msg.get("tools") or []
        tools = []
        if isinstance(tools_raw, list):
            for t in tools_raw[:8]:
                if isinstance(t, str) and t.strip():
                    tools.append(t.strip()[:40])
        return {
            "id": "dsh-%s-%s" % (sid, seq),
            "session_id": sid,
            "role": role,
            "text": text[:6000],
            # Only what the watch needs to explain a blank assistant bubble:
            # a short thinking snippet and the tool names used by the message.
            "thinking": _collapse(str(msg.get("thinking") or ""), 180),
            "tools": tools,
            "time": _fmt_time(msg.get("time")),
            "seq": seq,
        }

    @staticmethod
    def _map_step(st):
        """Compact tool step for the watch timeline (never send full results)."""
        kind = str(st.get("kind") or "")
        seq = st.get("seq") or 0
        try:
            seq = int(seq)
        except (TypeError, ValueError):
            seq = 0
        status = str(st.get("status") or "")
        is_error = bool(st.get("isError"))
        if not status and is_error:
            status = "error"
        label = str(st.get("label") or st.get("name") or "tool")
        detail = _collapse(str(st.get("detail") or ""), 160)
        out = {
            "seq": seq,
            "kind": kind,
            "label": label[:60],
            "detail": detail,
            "status": status,
            "is_error": is_error,
            "time": _fmt_time(st.get("time")),
        }
        if kind == "message":
            out["role"] = str(st.get("role") or "")
            out["thinking"] = _collapse(str(st.get("thinking") or ""), 140)
            out["text"] = _collapse(str(st.get("text") or ""), 140)
            tools = st.get("tools") or []
            out["tools"] = [str(t)[:40] for t in tools[:6]] if isinstance(tools, list) else []
        return out

    def fetch_history(self, sid, before_seq):
        """Fetch one older page (<=40 messages) through the relay's through= cursor."""
        try:
            detail = self.client.get_session(sid, through=before_seq)
        except Exception as e:
            self.log("DSH history fetch failed for", sid, before_seq, ":", e)
            return {"session_id": sid, "messages": [], "has_more": False, "before_seq": int(before_seq or 0)}
        raw = detail.get("messages") or []
        self._merge_messages(sid, raw)
        self._history_cursor[sid] = (bool(detail.get("hasMore")), int(detail.get("beforeSeq") or 0))
        mapped = [self._map_message(sid, m, i) for i, m in enumerate(raw)]
        return {
            "session_id": sid,
            "messages": mapped,
            "has_more": bool(detail.get("hasMore")),
            "before_seq": int(detail.get("beforeSeq") or 0),
        }

    def ensure_session_visible(self, sid):
        """Keep an explicitly opened DSH session in the next poll's selection.

        The watch list only shows `session_limit` selected sessions, but voice
        search can address any session in the full directory. The focused id is
        appended to the selection (its details and messages are built like any
        other visible session) until it falls out of the 5-most-recent focus list.
        """
        sid = str(sid or "").strip()
        if not sid:
            return False
        if sid not in self._focus_sessions:
            self._focus_sessions.append(sid)
            if len(self._focus_sessions) > 5:
                del self._focus_sessions[:-5]
        self.log("DSH focus session:", sid, "(focus=%d)" % len(self._focus_sessions))
        return True

    def _poll_once(self):
        sessions_raw = self.client.get_sessions()
        raw_list = sessions_raw.get("sessions") or []
        # Show the most useful, non-subagent sessions first; /api/sessions is
        # already ordered by running/updatedAt. Keep freshly created blank
        # sessions (from session.create) pinned at the top until they get content.
        by_id = {str(s.get("id")): s for s in raw_list if s.get("id")}
        created_blank = []
        keep_created = []
        for csid in self._created_sessions:
            row = by_id.get(csid)
            if row is None:
                # Relay session index can lag a poll behind; keep the id briefly.
                keep_created.append(csid)
                continue
            if row.get("blank") and not row.get("subagent"):
                keep_created.append(csid)
                created_blank.append(row)
            # Non-blank now: normal visible ordering takes over.
        self._created_sessions = keep_created[:5]
        created_ids = set(self._created_sessions)
        selected = select_sessions_with_workspaces(raw_list, created_blank, created_ids, self.session_limit)
        # Focused sessions ride along after the normal selection: each id at
        # most once, keeping the raw row's state/project/cwd/updatedAt fields.
        if self._focus_sessions:
            selected_ids_now = {str(s.get("id") or "") for s in selected}
            for fsid in list(self._focus_sessions):
                if fsid in selected_ids_now:
                    continue
                row = by_id.get(fsid)
                if row is None:
                    continue
                selected.append(row)
                selected_ids_now.add(fsid)
        sids = [s["id"] for s in selected]

        details = {}
        need = []
        for s in selected:
            sid = s["id"]
            key = (s.get("seq"), s.get("updatedAt"), bool(s.get("running")), bool(s.get("waiting")))
            cached = self._detail_cache.get(sid)
            if cached is not None and cached[0] == key:
                details[sid] = cached[1]
            else:
                need.append((sid, key))
        if need:
            with ThreadPoolExecutor(max_workers=min(4, len(need))) as pool:
                results = pool.map(self._fetch_session, [sid for sid, _ in need])
                for (sid, key), detail in zip(need, results):
                    if detail:
                        self._detail_cache[sid] = (key, detail)
                        details[sid] = detail
                    else:
                        # Keep the last good detail instead of blanking the UI
                        # on a transient relay/HTTP error.
                        old = self._detail_cache.get(sid)
                        if old is not None:
                            details[sid] = old[1]
        # Drop cache entries for sessions that are no longer visible.
        selected_ids = {s["id"] for s in selected}
        for sid in list(self._detail_cache):
            if sid not in selected_ids:
                self._detail_cache.pop(sid, None)
        for sid in list(self._msg_cache):
            if sid not in selected_ids:
                self._msg_cache.pop(sid, None)
                self._history_cursor.pop(sid, None)
                self._history_preload_done.discard(sid)

        try:
            flag_state = self.client.get_session_state() or {}
        except Exception:
            flag_state = {}
        pinned_ids = set(flag_state.get("pinned") or [])
        archived_ids = set(flag_state.get("archived") or [])

        approvals_raw = (self.client.get_approvals() or {}).get("approvals") or []
        approvals = []
        pending_by_session = {}
        now = time.time()
        for a in approvals_raw:
            rid = str(a.get("eventId") or "")
            if not rid:
                continue
            sid = str(a.get("sessionId") or "")
            tool = str(a.get("toolName") or "tool")
            reason = str(a.get("reason") or a.get("displayReason") or tool)
            summary = str(a.get("displayReason") or reason or tool)
            age_ms = a.get("ageMs")
            at = time.strftime("%H:%M", time.localtime(now - float(age_ms) / 1000.0)) if isinstance(age_ms, (int, float)) else ""
            approvals.append({
                "id": rid,
                "session_id": sid,
                "tool": tool,
                "summary": _collapse(summary, 120),
                "detail": reason,
                "requested_at": at,
            })
            pending_by_session[sid] = pending_by_session.get(sid, 0) + 1

        # Complete session directory (max 60) for watch-side voice search and
        # session guidance. Uses the same title/workspace/state/updated_at rules
        # as the visible sessions, keeps the relay's original order, and skips
        # subagent/blank rows. The watch UI list still uses `sessions` below.
        session_index = []
        for s in raw_list:
            sid = str(s.get("id") or "")
            if not sid or s.get("subagent") or s.get("blank"):
                continue
            if len(session_index) >= 60:
                break
            pending = pending_by_session.get(sid, 0)
            running = bool(s.get("running"))
            index_ws = getattr(self, "_created_workspace", {}).get(sid, "")
            session_index.append({
                "id": sid,
                "title": str(s.get("title") or "未命名会话")[:80],
                "workspace": str(s.get("project") or s.get("cwd") or index_ws or ""),
                "state": "waiting_approval" if pending else ("working" if running else "idle"),
                "updated_at": _fmt_time(s.get("updatedAt")),
            })
        self.session_index = session_index

        sessions = []
        messages = []
        for s in selected:
            sid = s["id"]
            detail = details.get(sid) or {}
            msgs_raw = detail.get("messages") or []
            merged_msgs = self._merge_messages(sid, msgs_raw)
            last_preview = ""
            for msg in merged_msgs:
                text = msg.get("text") or ""
                if text.strip():
                    last_preview = _collapse(text, 110)
                mapped = self._map_message(sid, msg, len(messages))
                if not mapped["time"]:
                    mapped["time"] = _fmt_time(s.get("updatedAt"))
                messages.append(mapped)
            pending = pending_by_session.get(sid, 0)
            running = bool(s.get("running"))
            state = "waiting_approval" if pending else ("working" if running else "idle")

            # ---- Current-turn activity + compact step records ----
            # DSH steps carry seq/time/kind/label/detail/status (tool calls) and
            # message markers; only tool steps belong in the watch timeline.
            last_user_seq = 0
            for m in msgs_raw:
                r = str(m.get("role") or "").lower()
                if r in ("user", "human"):
                    try:
                        seq_v = int(m.get("seq") or 0)
                    except (TypeError, ValueError):
                        seq_v = 0
                    if seq_v > last_user_seq:
                        last_user_seq = seq_v
            turn_steps = []
            running_tools = []
            for st in (detail.get("steps") or []):
                if str(st.get("kind") or "") != "tool":
                    continue
                try:
                    st_seq = int(st.get("seq") or 0)
                except (TypeError, ValueError):
                    st_seq = 0
                if st_seq and last_user_seq and st_seq < last_user_seq:
                    continue
                mapped_step = self._map_step(st)
                turn_steps.append(mapped_step)
                if mapped_step["status"] in ("running", "pending", "in_progress"):
                    running_tools.append(mapped_step)
            turn_steps = turn_steps[-8:]
            last_assistant = None
            for m in reversed(msgs_raw):
                if str(m.get("role") or "").lower() in ("assistant", "agent"):
                    last_assistant = m
                    break
            activity = ""
            if pending:
                activity = "等待审批"
            elif running:
                if running_tools:
                    activity = "正在执行 " + running_tools[-1]["label"]
                elif last_assistant and str(last_assistant.get("thinking") or "").strip():
                    activity = "深度求索中…"
                elif last_assistant and str(last_assistant.get("text") or "").strip():
                    activity = "正在回复…"
                else:
                    activity = "正在处理…"
            created_ws = getattr(self, "_created_workspace", {}).get(sid, "")
            sessions.append({
                "id": sid,
                "title": "新会话" if s.get("blank") else str(s.get("title") or "未命名会话")[:80],
                "workspace": str(s.get("project") or s.get("cwd") or created_ws or ""),
                "state": state,
                "preview": last_preview or (
                    str(s.get("model") or "").strip() or "点击查看会话"),
                "updated_at": _fmt_time(s.get("updatedAt")),
                "pending_approvals": pending,
                "has_more": (self._history_cursor.get(sid) or (bool(detail.get("hasMore")), 0))[0],
                "before_seq": (self._history_cursor.get(sid) or (False, int(detail.get("beforeSeq") or 0)))[1],
                "model": str(s.get("model") or detail.get("model") or ""),
                "provider": str(s.get("provider") or detail.get("provider") or ""),
                "effort": str(s.get("effort") or detail.get("effort") or ""),
                "pinned": sid in pinned_ids,
                "archived": sid in archived_ids,
                "activity": activity,
                "steps": turn_steps,
            })

        # session_index is part of the change key so a directory-only change
        # (e.g. an older session renamed outside the visible 8) reaches the
        # watch as a snapshot instead of waiting for a visible session to change.
        new_key = json.dumps([sessions, approvals, messages, session_index], ensure_ascii=False, sort_keys=True)
        payload = {"sessions": sessions, "approvals": approvals, "messages": messages,
                   "session_index": session_index}
        if new_key != self.last_key:
            self.last_key = new_key
            payload["changed"] = True
            return payload
        payload["changed"] = False
        return payload

    def refresh_once(self, broadcast=True):
        state = self._poll_once()
        if state["changed"]:
            self.log("DSH sync [%s]: sessions=%d approvals=%d messages=%d" % (
                time.strftime("%H:%M:%S"), len(state["sessions"]), len(state["approvals"]),
                len(state["messages"])))
        return state

    def request_refresh(self):
        """Called from the event loop to wake the poller early."""
        if self._wake is not None:
            try:
                self._wake.set()
            except Exception:
                pass

    def _event_stream_loop(self):
        """Read relay SSE (/api/events) and wake the async poller on DSH frames."""
        url = self.client.base_url + "/api/events"
        headers = {"Authorization": "Bearer " + self.client.token, "Accept": "text/event-stream"}
        while not self._events_stop.is_set():
            try:
                req = urllib.request.Request(url, headers=headers)
                with urllib.request.urlopen(req, timeout=300) as resp:
                    if not self._events_connected:
                        self._events_connected = True
                        self.log("DSH events connected:", url)
                    while not self._events_stop.is_set():
                        line = resp.readline()
                        if not line:
                            break
                        if line.startswith(b"data:"):
                            self._events_seen += 1
                            if self._events_seen <= 3:
                                self.log("DSH event push #%d at %s -> wake" % (
                                    self._events_seen, time.strftime("%H:%M:%S")))
                            loop = self._loop
                            if loop is not None:
                                try:
                                    loop.call_soon_threadsafe(self._wake.set)
                                except Exception:
                                    pass
                            # Coalesce event bursts: DSH emits many frames while a
                            # turn streams; one refresh per ~0.6s is plenty and
                            # avoids rebuilding 8 sessions of history per token.
                            time.sleep(0.6)
            except Exception as e:
                if self._events_connected:
                    self._events_connected = False
                    self.log("DSH events stream lost:", e)
                if not self._events_stop.is_set():
                    time.sleep(2.0)

    async def run(self):
        self._wake = asyncio.Event()
        self._loop = asyncio.get_running_loop()
        fallback = max(self.poll_seconds, 60.0) if self.use_events else self.poll_seconds
        if self.use_events:
            threading.Thread(target=self._event_stream_loop, daemon=True, name="dsh-events").start()
            self.log("DSH bridge events + fallback poll every %.1fs (limit=%d sessions)" % (
                fallback, self.session_limit))
        else:
            self.log("DSH bridge polling every %.1fs (limit=%d sessions)" % (self.poll_seconds, self.session_limit))
        while True:
            try:
                state = await asyncio.to_thread(self.refresh_once)
                if hasattr(self.gateway, "apply_dsh_state"):
                    await self.gateway.apply_dsh_state(state)
                elif state.get("changed"):
                    self.gateway.seq += 1
                    await self.gateway.broadcast(self.gateway.snapshot())
            except Exception as e:
                self.log("DSH poll failed:", e)
            # With SSE events enabled the poll is only a safety net; idle
            # refreshes every few seconds would keep rebuilding 8 sessions of
            # history for nothing. Events wake the loop immediately.
            try:
                await asyncio.wait_for(self._wake.wait(), timeout=fallback)
            except asyncio.TimeoutError:
                pass
            self._wake.clear()

    async def async_refresh(self):
        state = await asyncio.to_thread(self.refresh_once)
        if hasattr(self.gateway, "apply_dsh_state"):
            await self.gateway.apply_dsh_state(state)
        elif state.get("changed"):
            self.gateway.seq += 1
            await self.gateway.broadcast(self.gateway.snapshot())
        return state.get("changed", False)

    def send_prompt(self, sid, text, mode="queue"):
        self.client.send_prompt(sid, text, mode=mode)
        return True

    def cancel_session(self, sid):
        self.client.cancel(sid)
        return True

    def create_session(self, workspace=""):
        result = self.client.create_session(workspace)
        sid = str(result.get("sessionId") or result.get("session_id") or result.get("id") or "")
        if sid:
            if sid in self._created_sessions:
                self._created_sessions.remove(sid)
            self._created_sessions.insert(0, sid)
            self._created_sessions = self._created_sessions[:5]
            ws = str(workspace or "")
            if ws and (("\\" in ws) or ("/" in ws)):
                ws = ws.replace("\\", "/").rstrip("/").split("/")[-1]
            self._created_workspace = getattr(self, "_created_workspace", {})
            if ws:
                self._created_workspace[sid] = ws
            self.log("DSH session created (visible until first message):", sid, "workspace=", ws or "(default)")
        return sid

    def set_model(self, sid, provider, model, effort=""):
        self.client.set_model(sid, provider, model, effort)
        return True

    def get_models(self):
        return self.client.get_models()

    def resolve_approval(self, event_id, allowed):
        self.client.resolve_approval(event_id, allowed)
        return True

    def upload_file(self, sid, name, base64_data):
        """Upload one file into the session workspace via relay POST /api/upload.

        Returns the normalised result used by the phone protocol:
        {"ok": True, "name": finalName, "path": relativePath, "size": bytes, "error": ""}.
        Raises DshRelayError when the relay rejects the upload.
        """
        result = self.client.upload_file(sid, name, base64_data) or {}
        if not isinstance(result, dict):
            raise DshRelayError("relay upload returned unexpected response")
        if not result.get("ok"):
            raise DshRelayError(str(result.get("error") or "upload rejected by relay"))
        raw_size = result.get("size")
        if raw_size is None:
            raw_size = result.get("bytes")
        try:
            size = int(raw_size or 0)
        except Exception:
            size = 0
        return {
            "ok": True,
            "name": str(result.get("name") or name),
            "path": str(result.get("path") or ""),
            "size": size,
            "error": "",
        }
