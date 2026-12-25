#!/usr/bin/env python3
"""Voice transcript -> real DSH session -> real assistant reply.

This is the server-side bridge between the WatchAgent voice WebSocket and the
DSH watch relay REST API.  It resolves the session id sent by the watch,
sends the transcript through ``/api/send``, and polls ``/api/session`` until a
new assistant message appears (or a timeout expires).

It is deliberately synchronous: the asyncio gateway runs each voice turn in a
worker thread so the WebSocket event loop stays responsive while we wait.

Concurrency rule: at most one pending prompt per DSH session.  A second voice
turn for the same session gets an immediate busy fallback instead of sending a
second prompt.  The command-line gateway only processes one voice turn per
connection serially, but concurrent connections share this lock.
"""
import threading
import time


def _seq_of(msg):
    """Return an integer message seq, or None when the relay did not send one."""
    value = msg.get("seq")
    if isinstance(value, bool):
        return None
    if isinstance(value, (int, float)):
        return int(value)
    if isinstance(value, str) and value.strip().isdigit():
        return int(value.strip())
    return None


def _fingerprint(msg):
    """Stable fallback identity for relays/messages without a numeric seq."""
    role = str(msg.get("role") or "").lower()
    seq = msg.get("seq")
    if seq is None:
        seq = msg.get("time") or ""
    return "%s|%s|%s" % (role, seq, str(msg.get("text") or "")[:160])


def _short_error(exc, limit=120):
    text = " ".join(str(exc).split())
    return text[:limit]


class DshVoiceLoop:
    def __init__(self, gateway, client, reply_timeout=60.0, poll_interval=0.3, log=print):
        self.gateway = gateway
        self.client = client
        self.reply_timeout = max(0.05, float(reply_timeout))
        self.poll_interval = max(0.01, float(poll_interval))
        self._log_sink = log
        self.log = self._emit
        self._pending = set()
        self._pending_lock = threading.Lock()

    def _emit(self, *args):
        # Accept the same multi-argument style as the gateway's log(); tests can
        # inject list.append or any other single-string callable safely.
        self._log_sink(" ".join(str(a) for a in args))

    # -- session id resolution ------------------------------------------------
    def resolve_session(self, requested):
        """Map a watch session id to a real DSH session id.

        Returns ``(session_id, how)`` where ``how`` is one of:

        * ``exact``          - watch sent the real DSH session id directly;
        * ``message``        - watch sent a bridge message id (``dsh-<sid>-<seq>``)
                              present in the current snapshot;
        * ``message-prefix`` - ``dsh-<sid>-<seq>`` stripped against known ids;
        * ``relay-list``     - exact id found in the relay's full session list
                              (it may be outside the bridge's session_limit);
        * ``fallback``       - no mapping; use the first available session;
        * ``none``           - no usable session at all.
        """
        req = str(requested or "").strip()
        sessions = list(getattr(self.gateway, "sessions", []) or [])
        messages = list(getattr(self.gateway, "messages", []) or [])
        known_ids = [str(s.get("id")) for s in sessions if s.get("id")]
        message_sids = []
        for m in messages:
            msid = str(m.get("session_id") or "").strip()
            if msid and msid not in message_sids:
                message_sids.append(msid)

        if req and req in known_ids:
            return req, "exact"

        if req:
            # A watch client may accidentally send the message id of a row
            # (DshBridge names rows ``dsh-<sid>-<seq>``) instead of the session id.
            for m in messages:
                if str(m.get("id") or "") == req:
                    sid = str(m.get("session_id") or "").strip()
                    if sid:
                        return sid, "message"
            if req.startswith("dsh-"):
                for sid in known_ids + [s for s in message_sids if s not in known_ids]:
                    prefix = "dsh-%s-" % sid
                    if req.startswith(prefix) and req[len(prefix):].isdigit():
                        return sid, "message-prefix"
            # The id may be real but hidden from the bridge snapshot by
            # --dsh-session-limit; ask the relay's full list before falling back.
            try:
                raw = self.client.get_sessions() or {}
                for s in raw.get("sessions") or []:
                    if str(s.get("id") or "") == req:
                        return req, "relay-list"
            except Exception as e:
                self.log("DSH voice: session list lookup failed:", e)

        for s in sessions:
            sid = str(s.get("id") or "").strip()
            if sid:
                return sid, "fallback"

        try:
            raw = self.client.get_sessions() or {}
            for s in raw.get("sessions") or []:
                if s.get("subagent") or s.get("blank"):
                    continue
                sid = str(s.get("id") or "").strip()
                if sid:
                    return sid, "fallback"
        except Exception as e:
            self.log("DSH voice: fallback session list failed:", e)
        return None, "none"

    # -- baseline / reply detection ------------------------------------------
    def _baseline_from_detail(self, detail):
        msgs = [m for m in (detail.get("messages") or []) if isinstance(m, dict)]
        seqs = []
        fingerprints = set()
        for msg in msgs:
            seq = _seq_of(msg)
            if seq is not None:
                seqs.append(seq)
            fingerprints.add(_fingerprint(msg))
        return {
            "max_seq": max(seqs) if seqs else None,
            "fingerprints": fingerprints,
        }

    def _baseline(self, sid):
        try:
            return self._baseline_from_detail(self.client.get_session(sid) or {})
        except Exception as e:
            self.log("DSH voice: baseline fetch failed for", sid, ":", e)
            return None

    def _is_new_assistant(self, msg, baseline):
        role = str(msg.get("role") or "").lower()
        if role not in ("assistant", "agent"):
            return False
        if not str(msg.get("text") or "").strip():
            return False
        seq = _seq_of(msg)
        max_seq = baseline.get("max_seq")
        if seq is not None and max_seq is not None:
            return seq > max_seq
        return _fingerprint(msg) not in baseline.get("fingerprints", set())

    def _wait_for_reply(self, sid, baseline):
        deadline = time.monotonic() + self.reply_timeout
        last_error_log = 0.0
        while True:
            try:
                detail = self.client.get_session(sid) or {}
            except Exception as e:
                now = time.monotonic()
                if now - last_error_log > 5.0:
                    self.log("DSH voice: reply poll failed for", sid, ":", e)
                    last_error_log = now
            else:
                msgs = [m for m in (detail.get("messages") or []) if isinstance(m, dict)]
                fresh = [m for m in msgs if self._is_new_assistant(m, baseline)]
                if fresh:
                    fresh.sort(key=lambda m: (
                        _seq_of(m) if _seq_of(m) is not None else -1,
                        m.get("time") if isinstance(m.get("time"), (int, float)) else 0,
                    ))
                    return str(fresh[-1].get("text") or "").strip()
            remaining = deadline - time.monotonic()
            if remaining <= 0:
                return None
            time.sleep(min(self.poll_interval, remaining))

    # -- concurrency guard ----------------------------------------------------
    def _acquire(self, sid):
        with self._pending_lock:
            if sid in self._pending:
                return False
            self._pending.add(sid)
            return True

    def _release(self, sid):
        with self._pending_lock:
            self._pending.discard(sid)

    # -- public entry point ---------------------------------------------------
    def turn(self, watch_session_id, transcript):
        """Send one voice transcript to DSH and return the reply text.

        Always returns a string (a real reply or a short fallback) so the
        gateway can send ``voice.reply`` even on timeout/relay failures.
        """
        text = str(transcript or "").strip()
        if not text:
            return "没有识别到语音内容，未发送到 DSH。"

        sid, how = self.resolve_session(watch_session_id)
        if not sid:
            self.log("DSH voice: no session available for", repr(watch_session_id))
            return "没有可用的 DSH 会话，语音未发送。"
        if how == "fallback":
            self.log("DSH voice: no session mapping for %r; fallback to %s" % (
                watch_session_id, sid))
        else:
            self.log("DSH voice: session %r -> %s (%s)" % (watch_session_id, sid, how))

        if not self._acquire(sid):
            self.log("DSH voice: session", sid, "already has a pending prompt; rejecting")
            return "这个会话的上一个语音请求还在等待 DSH 回复，请稍后再试。"

        try:
            try:
                t_turn = time.monotonic()
                baseline = self._baseline(sid)
                if baseline is None:
                    baseline = self._baseline(sid)
                if baseline is None:
                    self.log("DSH voice: no baseline for", sid, "- not sending")
                    return "无法读取 DSH 会话状态，语音未发送，请稍后再试。"
                t_base = time.monotonic()

                try:
                    self.client.send_prompt(sid, text)
                except Exception as e:
                    self.log("DSH voice: send failed:", e)
                    return "发送到 DSH 会话失败：%s" % _short_error(e)
                t_send = time.monotonic()

                reply = self._wait_for_reply(sid, baseline)
                t_wait = time.monotonic()
                if reply is None:
                    self.log("DSH voice: timeout waiting for reply in", sid,
                             "after %.1fs" % self.reply_timeout)
                    self.log("DSH voice timing wall=%s baseline=%.2fs send=%.2fs wait=%.2fs total=%.2fs polls_interval=%.2fs" % (
                        time.strftime("%H:%M:%S"), t_base - t_turn, t_send - t_base,
                        t_wait - t_send, t_wait - t_turn, self.poll_interval))
                    return "已把语音发给 DSH，但 %.0f 秒内没收到助手回复；请稍后在手表会话里查看。" % (
                        self.reply_timeout)
                self.log("DSH voice timing wall=%s baseline=%.2fs send=%.2fs wait=%.2fs total=%.2fs reply_len=%d polls_interval=%.2fs" % (
                    time.strftime("%H:%M:%S"), t_base - t_turn, t_send - t_base,
                    t_wait - t_send, t_wait - t_turn, len(reply), self.poll_interval))
                return reply
            except Exception as e:
                self.log("DSH voice: unexpected error:", e)
                return "语音处理失败：%s" % _short_error(e)
        finally:
            self._release(sid)
