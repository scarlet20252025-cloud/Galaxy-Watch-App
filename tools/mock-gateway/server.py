#!/usr/bin/env python3
"""Minimal mock WatchAgent control-plane WebSocket gateway (stdlib only).

Protocol v1:
  client -> {"v":1,"type":"hello","client":"watchagent","last_seq":N}
  server -> {"v":1,"type":"snapshot","seq":N,"payload":{"sessions":[...],"approvals":[...]}}
  server -> {"v":1,"type":"session.delta","seq":N,"payload":{"session":{...}}}
  server -> {"v":1,"type":"approval.requested","seq":N,"payload":{...}}
  server -> {"v":1,"type":"approval.resolved","seq":N,"payload":{"request_id":"...","decision":"allow_once|deny"}}
  client -> {"v":1,"type":"approval.respond","client_msg_id":"...","payload":{"request_id":"...","decision":"..."}}
  client -> {"v":1,"type":"session.prompt","client_msg_id":"<uuid>","payload":{"session_id":"s1","text":"继续"}}
  server -> {"v":1,"type":"message.upsert","seq":N,"payload":{"message":{...}}}
  snapshot payload also includes "messages": [...]

Voice WebSocket (/ws/voice, binary PCM16 16k mono):
  client -> {"v":1,"type":"voice.start","turn_id":"...","format":"pcm16","sample_rate":16000,"channels":1}
  client -> binary PCM16 frames (20-100 ms chunks)
  client -> {"v":1,"type":"voice.end","turn_id":"..."}
  server -> {"v":1,"type":"voice.ready"} / voice.transcript / voice.reply
  server -> binary echoed PCM16 chunks
  server -> {"v":1,"type":"voice.done","turn_id":"..."}

Run: python tools/mock-gateway/server.py [--port 8765]
"""
import argparse
import asyncio
import base64
import hashlib
import hmac
import json
import os
import secrets
import ssl
import struct
import sys
import time

from voice_pipeline import is_usable_transcript, make_reply, strip_wake_prefix, synth_tts_pcm, synth_coopanion_stream, synth_sherpa_pcm, synth_gptsovits_pcm, transcribe
from dsh_bridge import DshBridge
from dsh_voice import DshVoiceLoop
from voice_agent import VoiceAgent
from sherpa_asr import SenseVoiceAsr
from ws_wire import WsClient

GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"


def log(*args):
    print(*args, flush=True)


def phone_follow_up(follow_up, phone_mode):
    """In phone mode the watch must always stay listening for the next turn."""
    return True if phone_mode else bool(follow_up)


def make_sessions():
    return [
        {"id": "s1", "title": "修手表配对脚本", "workspace": "Galaxy-Watch-App", "state": "waiting_approval",
         "preview": "需要允许执行 adb connect …", "updated_at": "13:42", "pending_approvals": 1},
        {"id": "s2", "title": "网关 WSS 协议", "workspace": "watch-gateway", "state": "working",
         "preview": "正在实现 snapshot / delta 重连…", "updated_at": "13:40", "pending_approvals": 0},
        {"id": "s3", "title": "语音链路 PoC", "workspace": "voice-poc", "state": "idle",
         "preview": "上次：Opus 24kbps 回放正常", "updated_at": "12:15", "pending_approvals": 0},
        {"id": "s4", "title": "表盘 Agent Pulse", "workspace": "watch-face", "state": "error",
         "preview": "WFF 校验失败：缺少 Preview", "updated_at": "11:02", "pending_approvals": 0},
    ]


def make_approvals():
    return [
        {"id": "a1", "session_id": "s1", "tool": "shell", "summary": "运行 adb connect 192.168.137.184:44357",
         "detail": "adbd 无线调试已打开。允许后会把当前电脑连到手表；\n仅本次生效，不提供「总是允许」。", "requested_at": "13:42"},
        {"id": "a2", "session_id": "s2", "tool": "write_file", "summary": "写入 Gateway.kt 的 snapshot 逻辑",
         "detail": "路径：app/src/main/.../Gateway.kt\n+42 行 / -3 行\n内容：连接后发全量快照，重连带 last_seq。", "requested_at": "13:41"},
    ]


def make_messages():
    return [
        {"id": "m0", "session_id": "s1", "role": "system", "text": "网关快照：会话消息已同步（Mock 网关）", "time": "14:10"},
        {"id": "m1", "session_id": "s1", "role": "user", "text": "帮我把这个端口连上 192.168.137.184:44357", "time": "13:40"},
        {"id": "m2", "session_id": "s1", "role": "agent", "text": "收到。先确认 adbd 正在监听，再执行 adb connect。需要你点一下批准。", "time": "13:41"},
        {"id": "m3", "session_id": "s1", "role": "system", "text": "审批请求已发送：shell / adb connect", "time": "13:42"},
        {"id": "m4", "session_id": "s2", "role": "user", "text": "控制面 WSS 先按快照+增量做，断线要能补齐。", "time": "13:30"},
        {"id": "m5", "session_id": "s2", "role": "agent", "text": "方案：session.snapshot 带 seq；之后 *.delta 带 seq 递增；重连带 last_seq；客户端消息带 client_msg_id 幂等。", "time": "13:34"},
        {"id": "m6", "session_id": "s2", "role": "agent", "text": "正在写 Gateway.kt；写文件前会发审批请求。", "time": "13:40"},
        {"id": "m7", "session_id": "s3", "role": "user", "text": "语音先做按住说话，半双工。", "time": "11:50"},
        {"id": "m8", "session_id": "s3", "role": "agent", "text": "链路：16k PCM → Opus 24kbps/20ms → WSS /ws/voice → ASR/LLM/TTS → 回播。第一版不做 AEC。", "time": "11:55"},
        {"id": "m9", "session_id": "s3", "role": "system", "text": "最近一次：3 秒语音往返 1.8s，回放正常。", "time": "12:15"},
        {"id": "m10", "session_id": "s4", "role": "user", "text": "表盘放状态和待审批数量就行，别在表盘上审批。", "time": "10:50"},
        {"id": "m11", "session_id": "s4", "role": "agent", "text": "收到，按 Agent Pulse 方案做；正在校验 WFF XML。", "time": "10:58"},
        {"id": "m12", "session_id": "s4", "role": "system", "text": "错误：watch_face_info.xml 缺少 Preview 资源", "time": "11:02"},
    ]


UPLOAD_MAX_BASE64 = 16 * 1024 * 1024


def validate_upload_payload(payload):
    """Validate a phone file.upload payload.

    Returns (session_id, name, base64, raw_size). Mirrors the relay safety
    rules (single file name, no path separators / reserved chars) so a bad
    request fails fast without a round trip to the relay.
    """
    sid = str(payload.get("session_id") or "").strip()
    name = str(payload.get("name") or "").strip()
    b64 = payload.get("base64") or ""
    if not sid:
        raise ValueError("session_id 不能为空")
    if not name:
        raise ValueError("文件名 name 不能为空")
    if name in (".", "..") or "/" in name or "\\" in name:
        raise ValueError("文件名不合法：只能是单个文件名，不能含路径分隔符")
    if len(name) > 220 or name.endswith((" ", ".")) or any(
            (ord(ch) < 32) or ch in '<>:"|?*' for ch in name):
        raise ValueError("文件名不合法：含保留字符或过长")
    if not isinstance(b64, str) or not b64.strip():
        raise ValueError("base64 内容不能为空")
    b64 = b64.strip()
    if len(b64) > UPLOAD_MAX_BASE64:
        raise ValueError("文件过大：base64 超过 %d MB 上限" % (UPLOAD_MAX_BASE64 // 1024 // 1024))
    try:
        raw = base64.b64decode(b64, validate=True)
    except Exception:
        raise ValueError("base64 内容无法解码")
    if not raw:
        raise ValueError("文件内容为空")
    return sid, name, b64, len(raw)


class Gateway:
    def __init__(self, voice_mode="tts", vosk_model="", llm_url="", llm_model="gpt-4o-mini", llm_api_key="",
                 tts_backend="sapi", coopanion_runtime="", sherpa_tts_model="", gptsovits_url="", dsh_relay="", dsh_token="", dsh_token_file="",
                 dsh_code="", dsh_session_limit=8, dsh_poll_seconds=3.0, dsh_events=False,
                 dsh_reply_timeout=60.0, dsh_reply_poll=0.3,
                 voice_agent_enabled=False, voice_agent_base_url="",
                 voice_agent_model="", voice_agent_api_key="",
                 voice_agent_credentials="", sherpa_asr_model="",
                 auth_token="", pair_code=""):
        self.auth_token = auth_token or ""
        self.pair_code = str(pair_code or "")
        if self.auth_token and not self.pair_code:
            self.pair_code = "%06d" % secrets.randbelow(1_000_000)
        self.dsh_relay = dsh_relay
        self.dsh = None
        self.dsh_voice = None
        self.voice_agent = None
        self.sensevoice = None
        if sherpa_asr_model:
            try:
                self.sensevoice = SenseVoiceAsr(sherpa_asr_model, num_threads=2)
                log("ASR: SenseVoice int8 loaded from %s" % sherpa_asr_model)
            except Exception as e:
                log("ASR: SenseVoice load failed (%s); falling back to Vosk" % str(e)[:160])
                self.sensevoice = None
        if voice_agent_enabled:
            self.voice_agent = VoiceAgent(
                base_url=voice_agent_base_url, model=voice_agent_model,
                api_key=voice_agent_api_key, credentials_path=voice_agent_credentials,
                log=log,
            )
            log("voice agent: standalone direct-LLM module enabled (model=%s)" % self.voice_agent.model)
            self.voice_memory = None
            memory_file = os.environ.get("VOICE_MEMORY_FILE", "").strip()
            if memory_file:
                try:
                    from voice_memory import VoiceMemoryStore, VoiceMemoryManager, MemoryExtractor
                    mem_store = VoiceMemoryStore(memory_file)
                    mem_extractor = MemoryExtractor(
                        self.voice_agent.base_url, self.voice_agent.model,
                        self.voice_agent.api_key, log=log)
                    self.voice_memory = VoiceMemoryManager(mem_store, mem_extractor, log=log)
                    self.voice_agent.memory = mem_store
                    log("voice memory: enabled file=%s stats=%s" % (
                        memory_file, json.dumps(mem_store.stats(), ensure_ascii=False)))
                except Exception as e:
                    self.voice_memory = None
                    log("voice memory init failed: %s" % str(e)[:200])
        self.sessions = [] if dsh_relay else make_sessions()
        # Full DSH session directory (see DshBridge.session_index) for watch-side
        # voice search; empty in mock mode. Not the session_limit display list.
        self.session_index = []
        self.approvals = [] if dsh_relay else make_approvals()
        self.messages = [] if dsh_relay else make_messages()
        # Optimistic user echoes awaiting the matching DSH history entry. They
        # are merged into snapshots and message.upsert immediately so a sent
        # message never disappears while DSH is still processing/queueing it.
        self.pending_echoes = []
        self._history_hydrating = set()
        # Placeholder rows for watch.session targets still absent from the DSH
        # selection (unknown/stale id). Re-attached after apply_dsh_state so
        # opening such a session does not immediately bounce back Home.
        self._watch_placeholders = {}
        self.seq = 1
        self.clients = set()
        self.watch_targets = {}
        self._dsh_prev = None
        self.sim_started = False
        self.voice_mode = voice_mode
        self.vosk_model = vosk_model
        self.llm_url = llm_url
        self.llm_model = llm_model
        self.llm_api_key = llm_api_key
        self.tts_backend = tts_backend
        self.coopanion_runtime = coopanion_runtime
        self.gptsovits_url = gptsovits_url
        self.sherpa_tts_model = sherpa_tts_model
        # Exact-text PCM cache for non-Qwen backends (GPT-SoVITS HTTP worker has
        # no built-in reply cache; fixed confirmations repeated every turn are
        # expensive). Cleared automatically when the gateway restarts / voice changes.
        self._tts_pcm_cache = {}
        if dsh_relay:
            self.dsh = DshBridge(
                self, dsh_relay, token=dsh_token, token_file=dsh_token_file, code=dsh_code,
                session_limit=dsh_session_limit, poll_seconds=dsh_poll_seconds, log=log,
                use_events=dsh_events,
            )
            self.dsh_voice = DshVoiceLoop(
                self, self.dsh.client, reply_timeout=dsh_reply_timeout,
                poll_interval=dsh_reply_poll, log=log,
            )

    def session(self, sid):
        for s in self.sessions:
            if s["id"] == sid:
                return s
        return None

    def snapshot(self):
        actions = ["session.prompt", "approval.respond", "history.request", "ping"]
        if self.dsh is not None:
            actions += ["session.cancel", "session.create", "session.model", "prompt.queue", "prompt.steer", "session.rename", "session.pin", "session.unpin", "session.archive", "session.unarchive"]
        return {"v": 1, "type": "snapshot", "seq": self.seq,
                "payload": {"sessions": self.sessions, "approvals": self.approvals,
                            "messages": self.messages,
                            "session_index": getattr(self, "session_index", []),
                            "capabilities": {
                                "protocol": 1,
                                "backend": "dsh" if self.dsh is not None else "mock",
                                "actions": actions,
                                "events": self.dsh is not None,
                            },
                            "server_time": int(time.time() * 1000)}}

    async def broadcast(self, obj):
        text = json.dumps(obj, ensure_ascii=False)
        data = encode_frame(0x1, text.encode("utf-8"))
        for c in list(self.clients):
            try:
                c.write(data)
                await c.drain()
            except Exception as e:
                log("broadcast failed:", e)
                self.clients.discard(c)

    async def send(self, client, obj):
        text = json.dumps(obj, ensure_ascii=False)
        client.write(encode_frame(0x1, text.encode("utf-8")))
        await client.drain()

    async def synth_tts_cached(self, text, allow_fallback=True):
        """Synthesize non-Qwen TTS once per exact text and cache PCM in memory.

        GPT-SoVITS fallback to sherpa is intentionally never cached so a
        transient worker outage cannot pin the wrong voice for later turns.
        ``allow_fallback=False`` is used by the startup reply-cache prewarm so a
        dead worker aborts the prewarm instead of filling it with sherpa audio.
        """
        key = (self.tts_backend, (text or "").strip())
        cached = self._tts_pcm_cache.get(key)
        if cached is not None:
            return cached
        if self.tts_backend == "gptsovits":
            try:
                pcm = await asyncio.to_thread(synth_gptsovits_pcm, text, self.gptsovits_url)
            except Exception as exc:
                if allow_fallback and self.sherpa_tts_model:
                    log("gptsovits TTS failed (%s); falling back to sherpa" % str(exc)[:180])
                    return await asyncio.to_thread(synth_sherpa_pcm, text, self.sherpa_tts_model)
                raise
        else:
            pcm = await asyncio.to_thread(
                synth_tts_pcm, text, backend=self.tts_backend,
                coopanion_runtime=self.coopanion_runtime,
                sherpa_tts_model=self.sherpa_tts_model,
                gptsovits_url=self.gptsovits_url)
        if pcm and len(self._tts_pcm_cache) < 256:
            self._tts_pcm_cache[key] = pcm
        return pcm


    def observe_voice_turn(self, transcript, reply_text, action, phone_mode=False, session_id=""):
        """Queue a voice turn for the persistent memory worker (non-blocking)."""
        mgr = getattr(self, "voice_memory", None)
        if mgr is None:
            return
        try:
            text = str(transcript or "")
            action_name = str((action or {}).get("action") or "") if isinstance(action, dict) else ""
            memory_cue = any(k in text for k in ("记住", "别忘", "以后", "我喜欢", "我讨厌", "我习惯", "我是", "我叫"))
            if not phone_mode:
                if action_name and not memory_cue:
                    return
                if len(text) < 8 and not memory_cue:
                    return
            immediate = phone_mode and action_name in ("phone_hangup", "voice_close")
            mgr.submit(text, reply_text, session_id=session_id, phone_mode=phone_mode,
                       action=action, immediate=immediate)
        except Exception as exc:
            log("voice memory submit failed: %s: %s" % (type(exc).__name__, str(exc)[:160]))

    @staticmethod
    def _state_maps(sessions, approvals, messages):
        return {
            "sessions": {str(x.get("id")): x for x in (sessions or []) if x.get("id")},
            "approvals": {str(x.get("id")): x for x in (approvals or []) if x.get("id")},
            "messages": {str(x.get("id")): x for x in (messages or []) if x.get("id")},
        }

    async def apply_dsh_state(self, state):
        """AAP-style incremental projection: full snapshot only on structural change,
        session.delta for changed sessions, message.upsert only for the watched session,
        approval.requested/resolved for approval diffs."""
        sessions = state.get("sessions") or []
        approvals = state.get("approvals") or []
        dsh_messages = state.get("messages") or []
        # Full session directory: updated on every state (changed or not), but
        # a missing/empty value never wipes the last known directory.
        old_index_key = json.dumps(getattr(self, "session_index", []), ensure_ascii=False, sort_keys=True)
        if "session_index" in state:
            incoming_index = state.get("session_index")
            if incoming_index:
                self.session_index = incoming_index
        new_index_key = json.dumps(self.session_index, ensure_ascii=False, sort_keys=True)
        index_changed = new_index_key != old_index_key
        # Drop echoes once DSH history contains the same user message; expire
        # stale ones so a failed prompt cannot stay forever. Merge the rest into
        # the exposed message list so snapshots keep the sent record.
        now_ms = int(time.time() * 1000)
        dsh_user_keys = set()
        for m in dsh_messages:
            if str(m.get("role") or "").lower() in ("user", "human"):
                dsh_user_keys.add((str(m.get("session_id") or ""), str(m.get("text") or "").strip()))
        kept = []
        for e in self.pending_echoes:
            if now_ms - int(e.get("_created") or 0) > 15 * 60 * 1000:
                continue
            if (str(e.get("session_id") or ""), str(e.get("text") or "").strip()) in dsh_user_keys:
                continue
            kept.append(e)
        self.pending_echoes = kept
        messages = list(dsh_messages) + [
            {k: v for k, v in e.items() if not k.startswith("_")} for e in kept
        ]
        self.sessions = sessions
        # Re-attach placeholder rows for watch-opened sessions that DSH still
        # does not return, and drop placeholders once the real row arrives.
        if getattr(self, "_watch_placeholders", None):
            present_ids = {str(s.get("id") or "") for s in sessions}
            for psid in list(self._watch_placeholders):
                if psid in present_ids:
                    self._watch_placeholders.pop(psid, None)
            if self._watch_placeholders:
                self.sessions = list(self._watch_placeholders.values()) + list(sessions)
        self.approvals = approvals
        self.messages = messages
        new = self._state_maps(sessions, approvals, messages)
        if self._dsh_prev is None:
            self._dsh_prev = new
            self.seq += 1
            await self.broadcast(self.snapshot())
            return
        if not state.get("changed", False):
            self._dsh_prev = new
            # A directory-only change (normally reported as changed=True by
            # refresh_once) still needs a snapshot for connected watches.
            if index_changed:
                self.seq += 1
                await self.broadcast(self.snapshot())
            return
        prev = self._dsh_prev
        old_sids = set(prev["sessions"])
        new_sids = set(new["sessions"])
        removed_messages = set(prev["messages"]) - set(new["messages"])
        if old_sids != new_sids or removed_messages or index_changed:
            self._dsh_prev = new
            self.seq += 1
            await self.broadcast(self.snapshot())
            return
        # sessions changed
        delta_count = 0
        msg_count = 0
        approval_count = 0
        for sid, item in new["sessions"].items():
            if prev["sessions"].get(sid) != item:
                self.seq += 1
                delta_count += 1
                await self.broadcast({"v": 1, "type": "session.delta", "seq": self.seq, "payload": {"session": item}})
        # approvals diff
        for aid, item in new["approvals"].items():
            if aid not in prev["approvals"]:
                self.seq += 1
                approval_count += 1
                await self.broadcast({"v": 1, "type": "approval.requested", "seq": self.seq, "payload": {"approval": item}})
        for aid in prev["approvals"]:
            if aid not in new["approvals"]:
                self.seq += 1
                approval_count += 1
                await self.broadcast({"v": 1, "type": "approval.resolved", "seq": self.seq,
                                      "payload": {"request_id": aid, "decision": "resolved"}})
        # message.upsert only for the watched session (per-client subscription)
        if self.clients and any(self.watch_targets.values()):
            for mid, msg in new["messages"].items():
                if prev["messages"].get(mid) == msg:
                    continue
                target = str(msg.get("session_id") or "")
                if not target:
                    continue
                data = None
                for c in list(self.clients):
                    if self.watch_targets.get(c) != target:
                        continue
                    if data is None:
                        data = encode_frame(0x1, json.dumps(
                            {"v": 1, "type": "message.upsert", "seq": self.seq,
                             "payload": {"message": msg}}, ensure_ascii=False).encode("utf-8"))
                    try:
                        c.write(data)
                        await c.drain()
                        msg_count += 1
                    except Exception:
                        self.clients.discard(c)
                        self.watch_targets.pop(c, None)
        if delta_count or msg_count or approval_count:
            log("DSH incremental: session_delta=%d message_upsert=%d approvals=%d" % (delta_count, msg_count, approval_count))
        self._dsh_prev = new

    async def _preload_watch_history(self, client, sid):
        """Hydrate older messages for the session the watch just opened.

        DSH's latest-batch response can be a single placeholder; walking
        through older pages into the bridge cache makes re-entering a chat
        show the user's sent messages and recent replies again.
        """
        try:
            changed = await asyncio.to_thread(self.dsh.ensure_history, sid, 30)
            if changed:
                await self.dsh.async_refresh()
                if client in self.clients:
                    try:
                        await self.send(client, self.snapshot())
                    except Exception:
                        pass
        except Exception as e:
            log("watch history preload failed:", e)
        finally:
            self._history_hydrating.discard(sid)

    async def handle_text(self, client, text):
        try:
            obj = json.loads(text)
        except Exception:
            log("bad json:", text[:200])
            return
        typ = obj.get("type")
        log("recv:", typ, obj.get("client_msg_id", ""))
        if typ == "hello":
            log("hello from", obj.get("client"), "last_seq", obj.get("last_seq"))
            self.watch_targets.setdefault(client, "")
            await self.send(client, self.snapshot())
            if not self.sim_started and self.dsh is None:
                self.sim_started = True
                asyncio.create_task(self.simulate())
        elif typ == "approval.respond":
            payload = obj.get("payload") or {}
            rid = payload.get("request_id")
            decision = payload.get("decision", "deny")
            if self.dsh is not None:
                try:
                    await asyncio.to_thread(self.dsh.resolve_approval, rid, decision.startswith("allow"))
                    log("dsh approval resolved", rid, decision)
                    await self.dsh.async_refresh()
                except Exception as e:
                    log("dsh approval failed:", e)
                return
            approval = next((a for a in self.approvals if a["id"] == rid), None)
            if not approval:
                log("approval not found:", rid)
                return
            self.approvals.remove(approval)
            s = self.session(approval["session_id"])
            if s is not None:
                remaining = sum(1 for a in self.approvals if a["session_id"] == s["id"])
                s["pending_approvals"] = remaining
                s["state"] = "waiting_approval" if remaining > 0 else "working"
                s["preview"] = ("已允许：" if decision.startswith("allow") else "已拒绝：") + approval["summary"]
            self.seq += 1
            await self.broadcast({"v": 1, "type": "approval.resolved", "seq": self.seq,
                                  "payload": {"request_id": rid, "decision": decision}})
            if s is not None:
                await self.broadcast({"v": 1, "type": "session.delta", "seq": self.seq,
                                      "payload": {"session": s}})
            log("resolved", rid, decision, "seq", self.seq)
        elif typ == "watch.session":
            payload = obj.get("payload") or {}
            sid = str(payload.get("session_id") or "")
            self.watch_targets[client] = sid
            log("watch.session ->", sid or "(none)")
            if sid and self.dsh is not None:
                # The target may be outside the default selection (e.g. picked
                # from the full voice-search directory). Pin it in the bridge
                # selection and refresh so this snapshot carries its session row
                # and history instead of only a placeholder.
                try:
                    self.dsh.ensure_session_visible(sid)
                except Exception as e:
                    log("watch.session focus failed:", e)
                try:
                    await self.dsh.async_refresh()
                except Exception as e:
                    log("watch.session refresh failed:", e)
            if sid and self.session(sid) is None:
                # A newly-created session may reach the watch before the next DSH
                # poll, or an id unknown to DSH may never be selected; keep a
                # placeholder so navigation does not bounce back Home, and keep
                # it across polls until DSH shows the real row.
                placeholder = {
                    "id": sid, "title": "新会话", "workspace": "", "state": "idle",
                    "preview": "点击查看会话", "updated_at": time.strftime("%H:%M"),
                    "pending_approvals": 0, "has_more": False, "before_seq": 0,
                    "pinned": False, "archived": False,
                }
                self.sessions.insert(0, placeholder)
                if self.dsh is not None:
                    self._watch_placeholders[sid] = placeholder
                    while len(self._watch_placeholders) > 5:
                        self._watch_placeholders.pop(next(iter(self._watch_placeholders)))
            # Entering a session: deliver one full snapshot so its messages are
            # guaranteed present; subsequent changes are incremental upserts.
            await self.send(client, self.snapshot())
            if sid and self.dsh is not None and sid not in self._history_hydrating:
                self._history_hydrating.add(sid)
                asyncio.create_task(self._preload_watch_history(client, sid))
        elif typ == "ping":
            await self.send(client, {
                "v": 1, "type": "pong", "ts": obj.get("ts", 0),
                "server_ts": int(time.time() * 1000),
            })
        elif typ == "file.upload":
            payload = obj.get("payload") or {}
            cid = str(obj.get("client_msg_id") or "")
            result = {"ok": False, "client_msg_id": cid, "name": str(payload.get("name") or ""),
                      "path": "", "size": 0, "error": ""}
            try:
                if self.dsh is None:
                    raise RuntimeError("backend does not support file.upload")

                def _do_upload():
                    sid, name, b64, raw_size = validate_upload_payload(payload)
                    data = self.dsh.upload_file(sid, name, b64)
                    data = data if isinstance(data, dict) else {}
                    if data and not data.get("ok"):
                        raise RuntimeError(str(data.get("error") or "upload rejected"))
                    try:
                        size = int(data.get("size") or raw_size)
                    except Exception:
                        size = raw_size
                    return {
                        "ok": True, "client_msg_id": cid, "session_id": sid,
                        "name": str(data.get("name") or name),
                        "path": str(data.get("path") or ""),
                        "size": size, "error": "",
                    }

                result = await asyncio.to_thread(_do_upload)
                log("file.upload ok:", result.get("name"), result.get("path"), result.get("size"))
            except Exception as e:
                result["ok"] = False
                result["error"] = str(e) or "upload failed"
                log("file.upload failed:", e)
            await self.send(client, {"v": 1, "type": "file.upload.result", "payload": result})
        elif typ in ("session.cancel", "session.create", "session.model"):
            payload = obj.get("payload") or {}
            sid = payload.get("session_id") or ""
            try:
                if self.dsh is None:
                    raise RuntimeError("backend does not support " + typ)
                if typ == "session.cancel":
                    await asyncio.to_thread(self.dsh.cancel_session, sid)
                    log("dsh cancel sent:", sid)
                elif typ == "session.create":
                    workspace = str(payload.get("workspace") or payload.get("cwd") or "").strip()
                    try:
                        new_sid = await asyncio.to_thread(self.dsh.create_session, workspace)
                    except TypeError:
                        new_sid = await asyncio.to_thread(self.dsh.create_session)
                    ws_name = workspace
                    if ws_name and (("\\" in ws_name) or ("/" in ws_name)):
                        ws_name = ws_name.replace("\\", "/").rstrip("/").split("/")[-1]
                    log("dsh session created:", new_sid, "workspace=", ws_name or "(default)")
                    payload = dict(payload)
                    payload["session_id"] = new_sid
                    if new_sid:
                        # Optimistic placeholder so the watch can navigate into the
                        # new session immediately, before the next DSH poll arrives.
                        self.seq += 1
                        placeholder = {
                            "id": new_sid, "title": "新会话", "workspace": ws_name,
                            "state": "idle", "preview": "点击查看会话",
                            "updated_at": time.strftime("%H:%M"), "pending_approvals": 0,
                            "has_more": False, "before_seq": 0, "pinned": False, "archived": False,
                        }
                        # Also put it into the gateway's session list right away so a
                        # watch.session snapshot triggered by navigation does not drop it.
                        self.sessions = [x for x in self.sessions if x.get("id") != new_sid]
                        self.sessions.insert(0, placeholder)
                        await self.send(client, {"v": 1, "type": "session.delta", "seq": self.seq,
                                                 "payload": {"session": placeholder}})
                else:
                    await asyncio.to_thread(
                        self.dsh.set_model, sid,
                        str(payload.get("provider") or ""), str(payload.get("model") or ""),
                        str(payload.get("effort") or ""))
                    log("dsh model set:", sid, payload.get("provider"), payload.get("model"))
                await self.dsh.async_refresh()
                await self.send(client, {"v": 1, "type": "command.result",
                                         "payload": {"action": typ, "ok": True, **payload}})
            except Exception as e:
                log(typ, "failed:", e)
                await self.send(client, {"v": 1, "type": "command.result",
                                         "payload": {"action": typ, "ok": False, "error": str(e),
                                                     "session_id": sid}})
        elif typ in ("session.rename", "session.pin", "session.unpin", "session.archive", "session.unarchive"):
            payload = obj.get("payload") or {}
            sid = str(payload.get("session_id") or "")
            try:
                if self.dsh is None:
                    raise RuntimeError("backend does not support " + typ)
                if typ == "session.rename":
                    title = str(payload.get("title") or "").strip()
                    if not title:
                        raise RuntimeError("title is empty")
                    await asyncio.to_thread(self.dsh.rename_session, sid, title)
                else:
                    await asyncio.to_thread(self.dsh.session_action, sid, typ.split(".", 1)[1])
                await self.dsh.async_refresh()
                await self.send(client, {"v": 1, "type": "command.result",
                                         "payload": {"action": typ, "ok": True, "session_id": sid}})
            except Exception as e:
                log(typ, "failed:", e)
                await self.send(client, {"v": 1, "type": "command.result",
                                         "payload": {"action": typ, "ok": False, "error": str(e),
                                                     "session_id": sid}})
        elif typ == "models.request":
            try:
                data = await asyncio.to_thread(self.dsh.get_models) if self.dsh is not None else {}
                await self.send(client, {"v": 1, "type": "models.list", "payload": data})
            except Exception as e:
                log("models request failed:", e)
                await self.send(client, {"v": 1, "type": "models.list",
                                         "payload": {"ok": False, "error": str(e), "groups": []}})
        elif typ == "history.request":
            payload = obj.get("payload") or {}
            sid = payload.get("session_id")
            try:
                before = int(payload.get("before_seq") or 0)
            except Exception:
                before = 0
            if self.dsh is not None and sid:
                try:
                    page = await asyncio.to_thread(self.dsh.fetch_history, sid, before)
                except Exception as e:
                    log("history page failed:", e)
                    page = {"session_id": sid, "messages": [], "has_more": False, "before_seq": before}
            else:
                page = {"session_id": sid or "", "messages": [], "has_more": False, "before_seq": before}
            await self.send(client, {"v": 1, "type": "history.page", "payload": page})
            log("history page sent:", sid, "messages=", len(page.get("messages") or []),
                "has_more=", page.get("has_more"), "before_seq=", page.get("before_seq"))
        elif typ == "session.prompt":
            payload = obj.get("payload") or {}
            sid = payload.get("session_id")
            text = payload.get("text", "")
            cid = obj.get("client_msg_id") or ("u-%d" % self.seq)
            if self.dsh is not None:
                try:
                    mode = str(payload.get("mode") or "queue")
                    await asyncio.to_thread(self.dsh.send_prompt, sid, text, mode)
                    log("dsh prompt sent:", sid, repr(text)[:160], "mode=", mode)
                    # Optimistic user echo: DSH may take a while to add the user
                    # message to its projections (especially on a busy turn).
                    # Expose it right away so leaving/re-entering the watch chat
                    # still shows what was sent; dedupe by text when DSH catches up.
                    clean_text = str(text or "")
                    if clean_text.strip():
                        existing = next((e for e in self.pending_echoes if e.get("id") == cid), None)
                        if existing is None:
                            max_seq = 0
                            for m in self.messages:
                                if str(m.get("session_id") or "") == sid:
                                    try:
                                        max_seq = max(max_seq, int(m.get("seq") or 0))
                                    except Exception:
                                        pass
                            echo = {
                                "id": cid, "session_id": sid, "role": "user",
                                "text": clean_text, "thinking": "", "tools": [],
                                "time": time.strftime("%H:%M"), "seq": max_seq + 1,
                            }
                            self.pending_echoes.append({**echo, "_created": int(time.time() * 1000)})
                            self.messages.append(echo)
                            if self._dsh_prev is not None:
                                self._dsh_prev.setdefault("messages", {})[cid] = echo
                            s_echo = self.session(sid)
                            if s_echo is not None:
                                s_echo["preview"] = clean_text.replace("\n", " ")[:64]
                                s_echo["updated_at"] = time.strftime("%H:%M")
                            self.seq += 1
                            for c in list(self.clients):
                                if self.watch_targets.get(c) != sid:
                                    continue
                                try:
                                    await self.send(c, {"v": 1, "type": "message.upsert", "seq": self.seq,
                                                        "payload": {"message": echo}})
                                except Exception:
                                    self.clients.discard(c)
                                    self.watch_targets.pop(c, None)
                            log("optimistic user echo:", sid, cid[:8], repr(clean_text)[:80])
                    await self.dsh.async_refresh()
                except Exception as e:
                    log("dsh prompt failed:", e)
                return
            s = self.session(sid)
            if s is None:
                log("prompt for unknown session:", sid)
                return
            now = time.strftime("%H:%M")
            user_msg = {"id": cid, "session_id": sid, "role": "user", "text": text, "time": now}
            self.messages.append(user_msg)
            s["preview"] = text[:64]
            s["updated_at"] = now
            s["state"] = "working"
            self.seq += 1
            await self.broadcast({"v": 1, "type": "message.upsert", "seq": self.seq,
                                  "payload": {"message": user_msg}})
            await self.broadcast({"v": 1, "type": "session.delta", "seq": self.seq,
                                  "payload": {"session": s}})
            log("prompt from watch:", sid, repr(text), "seq", self.seq)
            asyncio.create_task(self.reply(sid, text))

    async def reply(self, sid, text):
        await asyncio.sleep(1.2)
        s = self.session(sid)
        if s is None:
            return
        now = time.strftime("%H:%M")
        reply_text = "（Mock 网关）收到「%s」；这是控制面联调的自动回复。" % text
        msg = {"id": "asst-%d" % int(time.time() * 1000), "session_id": sid, "role": "agent",
               "text": reply_text, "time": now}
        self.messages.append(msg)
        s["preview"] = reply_text[:64]
        s["updated_at"] = now
        s["state"] = "idle"
        self.seq += 1
        await self.broadcast({"v": 1, "type": "message.upsert", "seq": self.seq,
                              "payload": {"message": msg}})
        await self.broadcast({"v": 1, "type": "session.delta", "seq": self.seq,
                              "payload": {"session": s}})
        log("auto-reply:", sid, "seq", self.seq)

    async def add_voice_messages(self, sid, transcript, reply_text):
        if not sid:
            return
        s = self.session(sid)
        if s is None:
            return
        now = time.strftime("%H:%M")
        base = "voice-%d" % int(time.time() * 1000)
        user_msg = {"id": base + "-u", "session_id": sid, "role": "user",
                    "text": "🎤 " + transcript, "time": now}
        agent_msg = {"id": base + "-a", "session_id": sid, "role": "agent",
                     "text": reply_text, "time": now}
        self.messages.append(user_msg)
        self.messages.append(agent_msg)
        s["preview"] = reply_text[:64]
        s["updated_at"] = now
        s["state"] = "idle"
        self.seq += 1
        await self.broadcast({"v": 1, "type": "message.upsert", "seq": self.seq,
                              "payload": {"message": user_msg}})
        await self.broadcast({"v": 1, "type": "message.upsert", "seq": self.seq,
                              "payload": {"message": agent_msg}})
        await self.broadcast({"v": 1, "type": "session.delta", "seq": self.seq,
                              "payload": {"session": s}})

    async def _voice_partial_loop(self, writer, voice_buffer, turn_id, stop_event):
        """Emit live partial transcripts while audio is still arriving."""
        if self.sensevoice is None:
            return
        last_text = ""
        pending_text = ""
        pending_count = 0
        try:
            while not stop_event.is_set():
                try:
                    await asyncio.wait_for(stop_event.wait(), timeout=0.35)
                    break
                except asyncio.TimeoutError:
                    pass
                if writer.is_closing():
                    break
                data = bytes(voice_buffer)
                if len(data) < 6400:
                    continue
                try:
                    text, _ = await asyncio.to_thread(self.sensevoice.transcribe, data)
                except Exception:
                    continue
                text = text.strip()
                core = "".join(ch for ch in text if ch not in "。？！，,.?!、：:；; ")
                if not text or len(core) < 2 or text == last_text:
                    continue
                # Incremental growth is sent immediately. A genuine revision (shorter
                # text, or a different suffix not explained by one trailing character)
                # must stay identical for two polls (~0.7 s) before replacing the
                # displayed text: this gives dynamic self-correction without flicker.
                common = 0
                for a, b in zip(text, last_text):
                    if a != b:
                        break
                    common += 1
                # Only a true prefix extension is sent immediately. If the suffix
                # changed (ASR rewriting the last character while the sentence keeps
                # growing), it must be stable for two polls too; otherwise the watch
                # subtitle visibly flickers between competing characters.
                is_extension = (not last_text) or text.startswith(last_text)
                should_send = False
                if is_extension:
                    should_send = True
                    pending_text = ""
                    pending_count = 0
                else:
                    if text == pending_text:
                        pending_count += 1
                    else:
                        pending_text = text
                        pending_count = 1
                    if pending_count >= 2:
                        should_send = True
                        pending_text = ""
                        pending_count = 0
                if should_send and not stop_event.is_set() and not writer.is_closing():
                    last_text = text
                    await self.send(writer, {
                        "v": 1, "type": "voice.partial", "turn_id": turn_id, "text": text,
                    })
        except Exception as e:
            log("voice partial error:", e)

    async def handle_voice_speak(self, writer, obj):
        """TTS-only announcement for watch-initiated proactive speech.

        The watch connects to /ws/voice, sends voice.speak {text}, and receives
        voice.reply + PCM frames + voice.done without any ASR/LLM/memory work.
        """
        text = str(obj.get("text") or "").strip()[:300]
        tid = obj.get("turn_id") or ("speak-%d" % int(time.time() * 1000))
        if not text:
            return
        t0 = time.monotonic()
        pcm = b""
        try:
            if self.tts_backend == "gptsovits":
                pcm = await self.synth_tts_cached(text, allow_fallback=True)
            elif self.tts_backend and self.tts_backend != "none":
                pcm = await asyncio.to_thread(
                    synth_tts_pcm, text, backend=self.tts_backend,
                    coopanion_runtime=self.coopanion_runtime,
                    sherpa_tts_model=self.sherpa_tts_model,
                    gptsovits_url=self.gptsovits_url)
        except Exception as e:
            log("voice.speak synth failed: %s: %s" % (type(e).__name__, str(e)[:160]))
            if self.sherpa_tts_model:
                try:
                    pcm = await asyncio.to_thread(synth_sherpa_pcm, text, self.sherpa_tts_model)
                except Exception:
                    pcm = b""
        await self.send(writer, {"v": 1, "type": "voice.reply", "turn_id": tid,
                                 "text": text, "follow_up": False, "announce": True})
        for i in range(0, len(pcm), 3200):
            writer.write(encode_frame(0x2, pcm[i:i + 3200]))
            await writer.drain()
        await self.send(writer, {"v": 1, "type": "voice.done", "turn_id": tid,
                                 "text": text, "follow_up": False, "announce": True})
        log("voice.speak sent text=%r bytes=%d elapsed=%.2fs" % (text, len(pcm), time.monotonic() - t0))

    async def handle_voice(self, reader, writer):
        voice_buffer = bytearray()
        turn_id = None
        voice_session_id = ""
        voice_turn_mode = "assistant"
        voice_context = {}
        voice_phone_mode = False
        voice_idle_count = 0
        partial_task = None
        partial_stop = None
        while True:
            opcode, payload = await read_frame(reader)
            if opcode == 0x1:
                text = payload.decode("utf-8", errors="replace")
                log("voice text:", text[:240])
                try:
                    obj = json.loads(text)
                except Exception:
                    continue
                typ = obj.get("type")
                if typ == "voice.speak":
                    await self.handle_voice_speak(writer, obj)
                    continue
                if typ == "voice.start":
                    if partial_task is not None:
                        partial_stop.set()
                        try:
                            await partial_task
                        except Exception:
                            pass
                        partial_task = None
                    voice_buffer.clear()
                    turn_id = obj.get("turn_id")
                    voice_session_id = obj.get("session_id") or ""
                    voice_turn_mode = str(obj.get("mode") or "assistant")
                    voice_context = obj.get("context") if isinstance(obj.get("context"), dict) else {}
                    if "phone" in obj:
                        voice_phone_mode = bool(obj.get("phone"))
                    if voice_phone_mode:
                        voice_context["phone_mode"] = True
                    await self.send(writer, {"v": 1, "type": "voice.ready", "turn_id": turn_id})
                    if self.voice_mode == "tts" and self.sensevoice is not None:
                        partial_stop = asyncio.Event()
                        partial_task = asyncio.create_task(
                            self._voice_partial_loop(writer, voice_buffer, turn_id, partial_stop))
                elif typ == "voice.end":
                    t = obj.get("turn_id") or turn_id
                    n = len(voice_buffer)
                    dur = n / 32000.0
                    if partial_task is not None:
                        partial_stop.set()
                        try:
                            await partial_task
                        except Exception:
                            pass
                        partial_task = None
                    t_voice = time.monotonic()
                    log("voice.end bytes=%d duration=%.2fs" % (n, dur))
                    idle_turn = bool(obj.get("idle")) and voice_phone_mode
                    if self.voice_mode == "tts":
                        if idle_turn:
                            proactive_ok = bool(voice_context.get("phone_proactive", True))
                            if self.voice_agent is None or not proactive_ok or voice_idle_count >= 3:
                                log("voice phone idle skipped proactive=%s count=%d has_agent=%s" % (
                                    proactive_ok, voice_idle_count, self.voice_agent is not None))
                                await self.send(writer, {"v": 1, "type": "voice.transcript", "turn_id": t, "text": ""})
                                await self.send(writer, {"v": 1, "type": "voice.done", "turn_id": t, "follow_up": True})
                                continue
                            voice_idle_count += 1
                            transcript, engine = "", "idle"
                            t_asr = time.monotonic()
                            log("voice phone idle prompt request count=%d" % voice_idle_count)
                        else:
                            if self.sensevoice is not None:
                                transcript, engine = await asyncio.to_thread(
                                    self.sensevoice.transcribe, bytes(voice_buffer))
                            else:
                                transcript, engine = transcribe(bytes(voice_buffer), self.vosk_model)
                            t_asr = time.monotonic()
                        if voice_turn_mode == "transcribe":
                            usable = is_usable_transcript(transcript, engine)
                            final_text = transcript.strip() if usable else ""
                            log("voice transcribe-only mode asr=%s transcript=%r usable=%s asr_s=%.2fs" % (
                                engine, transcript, usable, t_asr - t_voice))
                            await self.send(writer, {"v": 1, "type": "voice.transcript", "turn_id": t, "text": final_text})
                            await self.send(writer, {"v": 1, "type": "voice.done", "turn_id": t, "mode": "transcribe"})
                            continue
                        if self.voice_agent is not None:
                            # Standalone direct-LLM voice agent: independent of DSH
                            # sessions/relay; own memory and tools. Never writes to DSH.
                            # LLM tokens are streamed and each complete sentence is
                            # sent to Qwen TTS immediately (sentence-level overlap).
                            follow_up = False
                            stripped = strip_wake_prefix(transcript)
                            usable_user = is_usable_transcript(transcript, engine) and is_usable_transcript(stripped, engine)
                            if idle_turn or usable_user:
                                if idle_turn:
                                    t_agent0 = time.monotonic()
                                else:
                                    voice_idle_count = 0
                                    if stripped != transcript:
                                        log("voice wake prefix stripped: %r -> %r" % (transcript, stripped))
                                    transcript = stripped
                                    t_agent0 = time.monotonic()
                                    await self.send(writer, {"v": 1, "type": "voice.transcript", "turn_id": t, "text": transcript})
                                loop = asyncio.get_running_loop()
                                ev_q = asyncio.Queue()
                                tts_q = asyncio.Queue()

                                def _push_event(ev):
                                    loop.call_soon_threadsafe(ev_q.put_nowait, ev)

                                def _on_sentence(sentence):
                                    if sentence:
                                        _push_event(("sentence", str(sentence)))

                                def _agent_worker():
                                    try:
                                        if idle_turn and hasattr(self.voice_agent, "proactive_reply_stream"):
                                            res = self.voice_agent.proactive_reply_stream(
                                                voice_context, _on_sentence, voice_idle_count)
                                        elif hasattr(self.voice_agent, "reply_with_action_stream"):
                                            res = self.voice_agent.reply_with_action_stream(
                                                transcript, voice_session_id, voice_context, _on_sentence)
                                        elif hasattr(self.voice_agent, "reply_with_action"):
                                            res = self.voice_agent.reply_with_action(transcript, voice_session_id, voice_context)
                                        else:
                                            ans, fu = self.voice_agent.reply_ex(transcript, voice_session_id)
                                            res = (ans, fu, None)
                                        _push_event(("result", res))
                                    except Exception as exc:
                                        _push_event(("error", exc))

                                tts_stats = {"bytes": 0, "first_pcm": None, "t0": None, "sentences": 0, "errors": 0}

                                async def _send_pcm_frames(pcm):
                                    for i in range(0, len(pcm), 3200):
                                        writer.write(encode_frame(0x2, pcm[i:i + 3200]))
                                    await writer.drain()

                                async def _tts_sentence(sentence):
                                    if self.tts_backend == "none" or not sentence:
                                        return
                                    if tts_stats["t0"] is None:
                                        tts_stats["t0"] = time.monotonic()
                                    tts_stats["sentences"] += 1
                                    if self.tts_backend == "qwen" and self.coopanion_runtime:
                                        pcm_q = asyncio.Queue()

                                        def _on_pcm(chunk):
                                            loop.call_soon_threadsafe(pcm_q.put_nowait, chunk)

                                        def _stream_worker():
                                            try:
                                                synth_coopanion_stream(sentence, self.coopanion_runtime, _on_pcm)
                                                loop.call_soon_threadsafe(pcm_q.put_nowait, None)
                                            except Exception as exc:
                                                loop.call_soon_threadsafe(pcm_q.put_nowait, exc)

                                        fut = loop.run_in_executor(None, _stream_worker)
                                        err = None
                                        sent_here = 0
                                        try:
                                            while True:
                                                item = await pcm_q.get()
                                                if item is None:
                                                    break
                                                if isinstance(item, Exception):
                                                    err = item
                                                    break
                                                if tts_stats["first_pcm"] is None:
                                                    tts_stats["first_pcm"] = time.monotonic()
                                                sent_here += len(item)
                                                tts_stats["bytes"] += len(item)
                                                for i in range(0, len(item), 3200):
                                                    writer.write(encode_frame(0x2, item[i:i + 3200]))
                                                await writer.drain()
                                            await fut
                                        except Exception as exc:
                                            err = exc
                                        if err is not None:
                                            tts_stats["errors"] += 1
                                            log("voice standalone qwen stream failed:", err)
                                            if sent_here == 0 and self.sherpa_tts_model:
                                                try:
                                                    fb = await asyncio.to_thread(
                                                        synth_sherpa_pcm, sentence, self.sherpa_tts_model)
                                                    if fb:
                                                        if tts_stats["first_pcm"] is None:
                                                            tts_stats["first_pcm"] = time.monotonic()
                                                        tts_stats["bytes"] += len(fb)
                                                        await _send_pcm_frames(fb)
                                                    log("voice standalone tts fallback=sherpa pcm_bytes=%d" % len(fb))
                                                except Exception as e:
                                                    log("voice standalone tts fallback failed:", e)
                                    else:
                                        try:
                                            pcm = await self.synth_tts_cached(sentence)
                                        except Exception as e:
                                            log("voice standalone tts failed:", e)
                                            pcm = b""
                                        if pcm:
                                            if tts_stats["first_pcm"] is None:
                                                tts_stats["first_pcm"] = time.monotonic()
                                            tts_stats["bytes"] += len(pcm)
                                            await _send_pcm_frames(pcm)

                                async def _tts_worker():
                                    while True:
                                        sentence = await tts_q.get()
                                        if sentence is None:
                                            break
                                        try:
                                            await _tts_sentence(sentence)
                                        except Exception as e:
                                            log("voice standalone tts worker error:", e)

                                tts_task = asyncio.create_task(_tts_worker()) if self.tts_backend != "none" else None
                                loop.run_in_executor(None, _agent_worker)
                                reply_text = ""
                                voice_action = None
                                first_reply_sent = False
                                first_reply_t = None
                                agent_finished_at = None
                                try:
                                    for _ in range(64):
                                        kind, payload = await ev_q.get()
                                        if kind == "sentence":
                                            sentence = str(payload or "").strip()
                                            if not sentence:
                                                continue
                                            if not first_reply_sent:
                                                first_reply_sent = True
                                                first_reply_t = time.monotonic()
                                                await self.send(writer, {
                                                    "v": 1, "type": "voice.reply", "turn_id": t,
                                                    "text": sentence, "follow_up": bool(voice_phone_mode),
                                                    "streaming": True,
                                                })
                                            else:
                                                await self.send(writer, {
                                                    "v": 1, "type": "voice.reply.append", "turn_id": t,
                                                    "delta": sentence,
                                                })
                                            if tts_task is not None:
                                                await tts_q.put(sentence)
                                        elif kind == "result":
                                            reply_text, follow_up, voice_action = payload
                                            agent_finished_at = time.monotonic()
                                            break
                                        elif kind == "error":
                                            raise payload
                                    else:
                                        log("voice standalone event loop exceeded")
                                    # Phone mode always keeps the mic open, no matter
                                    # what the agent returned (or if it never did).
                                    follow_up = phone_follow_up(follow_up, voice_phone_mode)
                                    log("voice pipeline standalone transcript=%r reply=%r follow_up=%s action=%s phone=%d" % (
                                        transcript, reply_text, follow_up, voice_action, int(voice_phone_mode)))
                                    self.observe_voice_turn(
                                        transcript, reply_text, voice_action,
                                        bool(voice_phone_mode), voice_session_id)
                                    if not first_reply_sent and reply_text:
                                        first_reply_t = time.monotonic()
                                        first_reply_sent = True
                                        payload = {
                                            "v": 1, "type": "voice.reply", "turn_id": t,
                                            "text": reply_text, "follow_up": bool(follow_up),
                                        }
                                        if voice_action:
                                            payload["action"] = voice_action
                                        await self.send(writer, payload)
                                        if tts_task is not None:
                                            await tts_q.put(reply_text)
                                    elif voice_action:
                                        await self.send(writer, {
                                            "v": 1, "type": "voice.action", "turn_id": t, "action": voice_action,
                                        })
                                    if tts_task is not None:
                                        await tts_q.put(None)
                                        await tts_task
                                    t_done = time.monotonic()
                                    await self.send(writer, {
                                        "v": 1, "type": "voice.done", "turn_id": t,
                                        "follow_up": bool(follow_up), "text": reply_text,
                                    })
                                    tts_s = (t_done - tts_stats["t0"]) if tts_stats["t0"] is not None else 0.0
                                    first_pcm_s = ((tts_stats["first_pcm"] - tts_stats["t0"])
                                                   if (tts_stats["first_pcm"] is not None and tts_stats["t0"] is not None) else -1.0)
                                    log("voice timing standalone wall=%s asr=%.2fs agent=%.2fs first_text_s=%.2fs phone=%d" % (
                                        time.strftime("%H:%M:%S"), t_asr - t_voice, (agent_finished_at or t_agent0) - t_agent0,
                                        ((first_reply_t - t_asr) if first_reply_t is not None else -1.0),
                                        int(voice_phone_mode)))
                                    log("voice standalone reply sent wall=%s transcript=%r follow_up=%s tts=%s pcm_bytes=%d sentences=%d tts_s=%.2f first_pcm_s=%.2f phone=%d" % (
                                        time.strftime("%H:%M:%S"), transcript, follow_up, self.tts_backend,
                                        tts_stats["bytes"], tts_stats["sentences"], tts_s, first_pcm_s,
                                        int(voice_phone_mode)))
                                except Exception as e:
                                    log("voice standalone streaming failed:", e)
                                    if tts_task is not None:
                                        try:
                                            await tts_q.put(None)
                                            await tts_task
                                        except Exception:
                                            pass
                                    if not first_reply_sent:
                                        await self.send(writer, {
                                            "v": 1, "type": "voice.reply", "turn_id": t,
                                            "text": "语音助手暂时出错了，请稍后再试。",
                                            "follow_up": bool(voice_phone_mode),
                                        })
                                    done_payload = {"v": 1, "type": "voice.done", "turn_id": t}
                                    if voice_phone_mode:
                                        done_payload["follow_up"] = True
                                    await self.send(writer, done_payload)
                            else:
                                # Noise / silence / placeholder: silently end the turn.
                                # No LLM call and no TTS "didn't catch that" prompt.
                                log("voice pipeline standalone skip noise asr=%s transcript=%r phone=%d" % (
                                    engine, transcript, int(voice_phone_mode)))
                                await self.send(writer, {"v": 1, "type": "voice.transcript", "turn_id": t, "text": ""})
                                await self.send(writer, {
                                    "v": 1, "type": "voice.done", "turn_id": t,
                                    "follow_up": bool(voice_phone_mode),
                                })
                            continue
                        if self.dsh_voice is not None:
                            # Real DSH mode: send the transcript to the mapped DSH
                            # session, wait for a fresh assistant message, and
                            # return its text.  No PC-side TTS (the watch speaks
                            # locally); messages are synced via the bridge snapshot.
                            if is_usable_transcript(transcript, engine):
                                reply_text = await asyncio.to_thread(
                                    self.dsh_voice.turn, voice_session_id, transcript)
                                t_dsh = time.monotonic()
                                log("voice pipeline dsh=1 asr=%s transcript=%r reply=%r" % (
                                    engine, transcript, reply_text))
                                log("voice timing wall=%s asr=%.2fs dsh_wait=%.2fs end_to_reply=%.2fs" % (
                                    time.strftime("%H:%M:%S"), t_asr - t_voice,
                                    t_dsh - t_asr, t_dsh - t_voice))
                            else:
                                reply_text = "没有识别到有效语音，未发送到 DSH。"
                                t_dsh = time.monotonic()
                                log("voice pipeline dsh=skip asr=%s transcript=%r" % (
                                    engine, transcript))
                            await self.send(writer, {"v": 1, "type": "voice.transcript", "turn_id": t, "text": transcript})
                            await self.send(writer, {"v": 1, "type": "voice.reply", "turn_id": t, "text": reply_text})
                            await self.send(writer, {"v": 1, "type": "voice.done", "turn_id": t})
                            log("voice dsh reply sent wall=%s transcript=%r reply=%r" % (
                                time.strftime("%H:%M:%S"), transcript, reply_text))
                            # The reply is already on the wire. Refresh the
                            # control-plane snapshot only afterwards so the
                            # multi-session relay fetch never adds voice latency.
                            if is_usable_transcript(transcript, engine):
                                try:
                                    await self.dsh.async_refresh()
                                    log("voice timing: post-reply refresh=%.2fs" % (time.monotonic() - t_dsh))
                                except Exception as e:
                                    log("DSH refresh after voice failed:", e)
                            continue
                        reply_text = make_reply(
                            transcript,
                            llm_url=self.llm_url,
                            llm_api_key=self.llm_api_key,
                            llm_model=self.llm_model,
                        )
                        try:
                            pcm = await asyncio.to_thread(
                                synth_tts_pcm, reply_text, backend=self.tts_backend,
                                coopanion_runtime=self.coopanion_runtime,
                                sherpa_tts_model=self.sherpa_tts_model, gptsovits_url=self.gptsovits_url)
                        except Exception as e:
                            log("tts failed, fallback to echo:", e)
                            pcm = bytes(voice_buffer)
                            reply_text = reply_text + "（TTS 失败，回退为回显音频）"
                        log("voice pipeline asr=%s llm=%s tts=%s transcript=%r reply=%r pcm_bytes=%d" % (
                            engine, self.llm_model if self.llm_url else "placeholder", self.tts_backend,
                            transcript, reply_text, len(pcm)))
                    else:
                        transcript = "(Mock) 收到 %.1f 秒音频" % dur
                        reply_text = "(Mock TTS) 回传 %d 字节 PCM16" % n
                        pcm = bytes(voice_buffer)
                    await self.add_voice_messages(voice_session_id, transcript, reply_text)
                    await self.send(writer, {"v": 1, "type": "voice.transcript", "turn_id": t, "text": transcript})
                    await self.send(writer, {"v": 1, "type": "voice.reply", "turn_id": t, "text": reply_text})
                    for i in range(0, len(pcm), 3200):
                        writer.write(encode_frame(0x2, pcm[i:i + 3200]))
                        await writer.drain()
                    await self.send(writer, {"v": 1, "type": "voice.done", "turn_id": t})
                    log("voice audio sent bytes=%d" % len(pcm))
            elif opcode == 0x2:
                voice_buffer.extend(payload)
                if len(voice_buffer) % 32000 < len(payload):
                    log("voice audio received bytes=%d" % len(voice_buffer))
            elif opcode == 0x8:
                if partial_task is not None:
                    partial_stop.set()
                    try:
                        await partial_task
                    except Exception:
                        pass
                    partial_task = None
                log("voice client close")
                break
            elif opcode == 0x9:
                writer.write(encode_frame(0xA, payload))
                await writer.drain()
            elif opcode == 0xA:
                pass

    async def simulate(self):
        await asyncio.sleep(4)
        s = self.session("s2")
        if s:
            self.seq += 1
            s["preview"] = "delta：重连补齐 last_seq 已实现"
            s["updated_at"] = "13:59"
            await self.broadcast({"v": 1, "type": "session.delta", "seq": self.seq, "payload": {"session": s}})
            log("sim: session.delta s2 seq", self.seq)
        await asyncio.sleep(4)
        target = self.session("s3")
        if target and not any(a["session_id"] == "s3" for a in self.approvals):
            self.seq += 1
            target["state"] = "waiting_approval"
            target["pending_approvals"] = 1
            target["preview"] = "需要允许执行 adb shell dumpsys battery"
            approval = {"id": "a3", "session_id": "s3", "tool": "shell",
                        "summary": "运行 adb shell dumpsys battery",
                        "detail": "读取电量基线；只读命令，仅本次生效。", "requested_at": "14:00"}
            self.approvals.append(approval)
            await self.broadcast({"v": 1, "type": "approval.requested", "seq": self.seq, "payload": approval})
            await self.broadcast({"v": 1, "type": "session.delta", "seq": self.seq, "payload": {"session": target}})
            log("sim: approval.requested a3 seq", self.seq)


def encode_frame(opcode, payload=b""):
    header = bytearray([0x80 | opcode])
    n = len(payload)
    if n < 126:
        header.append(n)
    elif n < 65536:
        header.append(126)
        header += struct.pack(">H", n)
    else:
        header.append(127)
        header += struct.pack(">Q", n)
    return bytes(header) + payload


async def read_frame(reader):
    hdr = await reader.readexactly(2)
    b0, b1 = hdr[0], hdr[1]
    opcode = b0 & 0x0F
    masked = bool(b1 & 0x80)
    ln = b1 & 0x7F
    if ln == 126:
        ln = struct.unpack(">H", await reader.readexactly(2))[0]
    elif ln == 127:
        ln = struct.unpack(">Q", await reader.readexactly(8))[0]
    mask = await reader.readexactly(4) if masked else None
    payload = await reader.readexactly(ln) if ln else b""
    if mask:
        payload = bytes(payload[i] ^ mask[i % 4] for i in range(len(payload)))
    return opcode, payload


async def _pump_ws(src, dst):
    """Forward text/binary frames from one WS endpoint to another."""
    while True:
        opcode, payload = await src.recv()
        if opcode == 0x8:
            return
        if opcode == 0x1:
            await dst.send_text(payload.decode("utf-8", errors="replace"))
        elif opcode == 0x2:
            await dst.send_binary(payload)


async def run_hub_bridge(hub_url, channel, local_url, token, ssl_ctx):
    """Outbound-only bridge: public hub backend <-> this server's local WS endpoint.

    Keeps the hub backend connection alive independently of the watch; it
    reconnects both legs with a short backoff when either side drops.
    """
    suffix = {"agent": "/ws/agent-backend", "phone": "/ws/phone-backend", "voice": "/ws/voice-backend"}.get(channel, "/ws/agent-backend")
    backend_url = hub_url.rstrip("/") + suffix
    while True:
        hub = None
        local = None
        try:
            hub = await WsClient.connect(backend_url, token, ssl_ctx)
            log("hub bridge: backend connected", backend_url)
            local = await WsClient.connect(local_url, token, ssl_ctx)
            log("hub bridge: local connected", local_url)
            tasks = [
                asyncio.create_task(_pump_ws(hub, local)),
                asyncio.create_task(_pump_ws(local, hub)),
            ]
            done, pending = await asyncio.wait(tasks, return_when=asyncio.FIRST_COMPLETED)
            for t in pending:
                t.cancel()
            for t in done:
                try:
                    t.result()
                except Exception as e:
                    log("hub bridge pump ended:", e)
        except Exception as e:
            log("hub bridge error:", e)
        finally:
            if local is not None:
                await local.close()
            if hub is not None:
                await hub.close()
        await asyncio.sleep(2.0)


def make_handler(gateway):
    async def send_http(writer, status, body_obj):
        body = json.dumps(body_obj, ensure_ascii=False).encode("utf-8")
        reason = {200: "OK", 400: "Bad Request", 401: "Unauthorized", 404: "Not Found"}.get(status, "Error")
        head = (f"HTTP/1.1 {status} {reason}\r\nContent-Type: application/json; charset=utf-8\r\n"
                f"Content-Length: {len(body)}\r\nConnection: close\r\n\r\n").encode("utf-8")
        writer.write(head + body)
        await writer.drain()

    async def handle(reader, writer):
        peer = writer.get_extra_info("peername")
        try:
            request = await reader.readuntil(b"\r\n\r\n")
        except Exception as e:
            log("handshake read failed:", e)
            writer.close()
            return
        headers = {}
        for line in request.decode("latin1").split("\r\n")[1:]:
            if ":" in line:
                k, v = line.split(":", 1)
                headers[k.strip().lower()] = v.strip()
        request_line = request.decode("latin1").split("\r\n", 1)[0]
        parts = request_line.split(" ")
        method = parts[0] if parts else "GET"
        path = parts[1] if len(parts) > 1 else "/"

        # Pairing: POST /pair {"code":"123456"} -> {"ok":true,"token":"..."}.
        # The short code is single-use and rotates after every successful pairing;
        # the long token is required on every WebSocket upgrade when auth is enabled.
        if path.split("?", 1)[0] == "/pair" and method == "POST":
            try:
                length = int(headers.get("content-length", "0") or "0")
                body = await reader.readexactly(length) if length > 0 else b"{}"
                obj = json.loads(body.decode("utf-8"))
            except Exception:
                await send_http(writer, 400, {"ok": False, "error": "bad json"})
                writer.close()
                return
            code = str(obj.get("code") or "").strip()
            if not gateway.auth_token:
                await send_http(writer, 400, {"ok": False, "error": "pairing disabled"})
            elif code and gateway.pair_code and hmac.compare_digest(code, gateway.pair_code):
                token = gateway.auth_token
                gateway.pair_code = "%06d" % secrets.randbelow(1_000_000)
                log("pairing ok; new pairing code: %s" % gateway.pair_code)
                await send_http(writer, 200, {"ok": True, "token": token})
            else:
                log("pairing failed from", peer)
                await send_http(writer, 401, {"ok": False, "error": "invalid pairing code"})
            writer.close()
            return
        if path.split("?", 1)[0] == "/health" and method == "GET":
            await send_http(writer, 200, {"ok": True, "auth": bool(gateway.auth_token)})
            writer.close()
            return
        if gateway.auth_token:
            supplied = headers.get("authorization", "")
            expected = "Bearer " + gateway.auth_token
            if not hmac.compare_digest(supplied, expected):
                log("unauthorized ws attempt from", peer, "path", path.split('?', 1)[0])
                await send_http(writer, 401, {"ok": False, "error": "unauthorized"})
                writer.close()
                return
        key = headers.get("sec-websocket-key", "")
        if not key:
            await send_http(writer, 400, {"ok": False, "error": "not a websocket request"})
            writer.close()
            return
        accept = base64.b64encode(hashlib.sha1((key + GUID).encode()).digest()).decode()
        writer.write(("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
                      f"Sec-WebSocket-Accept: {accept}\r\n\r\n").encode("latin1"))
        await writer.drain()
        if path.startswith("/ws/voice"):
            log("voice client connected", peer)
            try:
                await gateway.handle_voice(reader, writer)
            except asyncio.IncompleteReadError:
                pass
            except Exception as e:
                log("voice error:", e)
            finally:
                writer.close()
                log("voice disconnected", peer)
            return
        gateway.clients.add(writer)
        log("client connected", peer, "clients:", len(gateway.clients))
        try:
            while True:
                opcode, payload = await read_frame(reader)
                if opcode == 0x1:
                    await gateway.handle_text(writer, payload.decode("utf-8", errors="replace"))
                elif opcode == 0x8:
                    log("client close", peer)
                    break
                elif opcode == 0x9:
                    writer.write(encode_frame(0xA, payload))
                    await writer.drain()
                elif opcode == 0xA:
                    pass
        except asyncio.IncompleteReadError:
            pass
        except Exception as e:
            log("client error:", e)
        finally:
            gateway.clients.discard(writer)
            gateway.watch_targets.pop(writer, None)
            writer.close()
            log("client disconnected", peer, "clients:", len(gateway.clients))
    return handle


async def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--host", default=os.environ.get("WATCH_GATEWAY_HOST", "127.0.0.1"),
                    help="listen address; use 0.0.0.0 when watch connects over LAN directly")
    ap.add_argument("--port", type=int, default=8765)
    ap.add_argument("--voice-mode", choices=["tts", "echo"], default="tts")
    ap.add_argument("--vosk-model", default="")
    ap.add_argument("--sherpa-asr-model", default=os.environ.get("VOICE_SHERPA_ASR_MODEL", ""),
                    help="SenseVoice int8 model dir (model.int8.onnx + tokens.txt); overrides Vosk when set")
    ap.add_argument("--llm-url", default=os.environ.get("WATCH_LLM_URL", ""), help="OpenAI-compatible base URL or full /chat/completions URL")
    ap.add_argument("--llm-model", default=os.environ.get("WATCH_LLM_MODEL", "gpt-4o-mini"))
    ap.add_argument("--llm-api-key", default=os.environ.get("WATCH_LLM_API_KEY", ""))
    ap.add_argument("--tts-backend", choices=["sapi", "qwen", "sherpa", "gptsovits", "none"], default="sapi",
                    help="sapi=Windows Huihui; qwen=coopanion Qwen3-TTS; sherpa=server sherpa-onnx xiao_ya; gptsovits=GPT-SoVITS HTTP worker; none=text only")
    ap.add_argument("--gptsovits-url", default=os.environ.get("VOICE_GPTSOVITS_URL", ""),
                    help="base URL of the GPT-SoVITS HTTP worker (for --tts-backend gptsovits), e.g. http://10.113.65.5:18801")
    ap.add_argument("--coopanion-runtime", default=os.environ.get("COOPANION_TTS_RUNTIME", ""),
                    help="portable coopanion-soft-voice runtime directory (required for qwen backend)")
    ap.add_argument("--sherpa-tts-model", default=os.environ.get("VOICE_SHERPA_TTS_MODEL", ""),
                    help="directory with zh_CN-xiao_ya-medium.onnx/lexicon.txt/tokens.txt (for --tts-backend sherpa)")
    ap.add_argument("--dsh-relay", default=os.environ.get("WATCH_DSH_RELAY", ""),
                    help="DSH watch relay base URL, e.g. http://127.0.0.1:19390; enables real DSH mode")
    ap.add_argument("--dsh-token", default=os.environ.get("WATCH_DSH_TOKEN", ""))
    ap.add_argument("--dsh-token-file", default=os.environ.get("WATCH_DSH_TOKEN_FILE", ""))
    ap.add_argument("--dsh-code", default=os.environ.get("WATCH_DSH_CODE", ""),
                    help="relay pairing code when no token is available")
    ap.add_argument("--dsh-session-limit", type=int, default=8)
    ap.add_argument("--dsh-poll-seconds", type=float, default=3.0)
    ap.add_argument("--dsh-events", action="store_true",
                    help="subscribe to relay SSE /api/events for immediate DSH refresh (fallback poll remains)")
    ap.add_argument("--dsh-reply-timeout", type=float, default=60.0,
                    help="seconds to wait for a new DSH assistant reply after a voice prompt")
    ap.add_argument("--dsh-reply-poll", type=float, default=0.3,
                    help="seconds between /api/session polls while waiting for a DSH reply")
    ap.add_argument("--voice-agent", action="store_true",
                    help="use standalone direct-LLM voice agent (independent of DSH; own memory/tools)")
    ap.add_argument("--voice-agent-base-url", default=os.environ.get("VOICE_AGENT_BASE_URL", ""))
    ap.add_argument("--voice-agent-model", default=os.environ.get("VOICE_AGENT_MODEL", ""))
    ap.add_argument("--voice-agent-api-key", default=os.environ.get("VOICE_AGENT_API_KEY", ""))
    ap.add_argument("--voice-agent-credentials", default="",
                    help="credentials file used to read ALIYUN_DFY_API_KEY when no env/API key is given")
    ap.add_argument("--tls-cert", default=os.environ.get("WATCH_TLS_CERT", ""),
                    help="PEM certificate path; enables WSS/TLS on every listener when set with --tls-key")
    ap.add_argument("--tls-key", default=os.environ.get("WATCH_TLS_KEY", ""))
    ap.add_argument("--auth-token", default=os.environ.get("WATCH_AUTH_TOKEN", ""))
    ap.add_argument("--auth-token-file", default=os.environ.get("WATCH_AUTH_TOKEN_FILE", ""))
    ap.add_argument("--pair-code", default=os.environ.get("WATCH_PAIR_CODE", ""),
                    help="6-digit one-time pairing code; random when omitted and auth is enabled")
    ap.add_argument("--hub-url", default=os.environ.get("WATCH_HUB_URL", ""),
                    help="public WatchAgent hub base URL, e.g. wss://39.108.93.52:10020; enables outbound bridge (no frp)")
    ap.add_argument("--hub-channel", default=os.environ.get("WATCH_HUB_CHANNEL", "agent"),
                    help="hub channel(s) this server bridges: agent (watch/legacy), phone (mobile app), voice; comma separated e.g. agent,phone")
    args = ap.parse_args()
    if args.tts_backend == "qwen" and not args.coopanion_runtime:
        ap.error("--tts-backend qwen requires --coopanion-runtime or COOPANION_TTS_RUNTIME")
    if args.tts_backend == "gptsovits" and not args.gptsovits_url:
        ap.error("--tts-backend gptsovits requires --gptsovits-url or VOICE_GPTSOVITS_URL")
    auth_token = (args.auth_token or "").strip()
    if not auth_token and args.auth_token_file:
        try:
            auth_token = open(args.auth_token_file, encoding="utf-8").read().strip()
        except Exception as e:
            log("auth token file read failed:", e)
    ssl_ctx = None
    if args.tls_cert or args.tls_key:
        if not (args.tls_cert and args.tls_key):
            ap.error("--tls-cert and --tls-key must be given together")
        ssl_ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        ssl_ctx.minimum_version = ssl.TLSVersion.TLSv1_2
        ssl_ctx.load_cert_chain(args.tls_cert, args.tls_key)
    gateway = Gateway(
        args.voice_mode,
        args.vosk_model,
        llm_url=args.llm_url,
        llm_model=args.llm_model,
        llm_api_key=args.llm_api_key,
        tts_backend=args.tts_backend,
        coopanion_runtime=args.coopanion_runtime,
        sherpa_tts_model=args.sherpa_tts_model,
        gptsovits_url=args.gptsovits_url,
        dsh_relay=args.dsh_relay,
        dsh_token=args.dsh_token,
        dsh_token_file=args.dsh_token_file,
        dsh_code=args.dsh_code,
        dsh_session_limit=args.dsh_session_limit,
        dsh_poll_seconds=args.dsh_poll_seconds,
        dsh_events=args.dsh_events,
        dsh_reply_timeout=args.dsh_reply_timeout,
        dsh_reply_poll=args.dsh_reply_poll,
        voice_agent_enabled=args.voice_agent,
        voice_agent_base_url=args.voice_agent_base_url,
        voice_agent_model=args.voice_agent_model,
        voice_agent_api_key=args.voice_agent_api_key,
        voice_agent_credentials=args.voice_agent_credentials,
        sherpa_asr_model=args.sherpa_asr_model,
        auth_token=auth_token,
        pair_code=args.pair_code,
    )
    if gateway.auth_token:
        log("auth: token required; pairing code: %s (POST /pair, single-use)" % gateway.pair_code)
    if gateway.dsh is not None:
        try:
            state = await asyncio.to_thread(gateway.dsh.refresh_once, False)
            await gateway.apply_dsh_state(state)
            log("DSH initial state: sessions=%d approvals=%d messages=%d" % (
                len(gateway.sessions), len(gateway.approvals), len(gateway.messages)))
        except Exception as e:
            log("DSH initial refresh failed:", e)
    if gateway.tts_backend == "sherpa" and gateway.sherpa_tts_model:
        try:
            t_warm = time.monotonic()
            await asyncio.to_thread(
                synth_tts_pcm, "你好", backend="sherpa",
                sherpa_tts_model=gateway.sherpa_tts_model, gptsovits_url=gateway.gptsovits_url)
            log("sherpa TTS prewarmed in %.2fs" % (time.monotonic() - t_warm))
        except Exception as e:
            log("sherpa TTS prewarm failed:", e)
    if gateway.tts_backend == "qwen" and gateway.coopanion_runtime:
        try:
            t_warm = time.monotonic()
            await asyncio.to_thread(
                synth_tts_pcm, "小腕正在预热声音，马上就好啦。", backend="qwen",
                coopanion_runtime=gateway.coopanion_runtime,
                sherpa_tts_model=gateway.sherpa_tts_model, gptsovits_url=gateway.gptsovits_url)
            log("coopanion TTS prewarmed in %.2fs" % (time.monotonic() - t_warm))
        except Exception as e:
            log("coopanion TTS prewarm failed:", e)
    if gateway.tts_backend == "gptsovits" and gateway.gptsovits_url:
        try:
            t_warm = time.monotonic()
            # 直连 GPT-SoVITS worker：失败就是失败，不能用 sherpa 回退冒充预热成功。
            await asyncio.to_thread(
                synth_gptsovits_pcm, "你好呀。", gateway.gptsovits_url)
            log("gptsovits TTS prewarmed in %.2fs" % (time.monotonic() - t_warm))
        except Exception as e:
            log("gptsovits TTS prewarm failed:", e)
    hosts = [h.strip() for h in str(args.host).split(",") if h.strip()]
    servers = []
    scheme = "wss" if ssl_ctx else "ws"
    for host in hosts:
        try:
            srv = await asyncio.start_server(make_handler(gateway), host, args.port, ssl=ssl_ctx)
            servers.append(srv)
            log("mock gateway listening %s://%s:%d/ws/agent (voice-mode=%s%s%s)" % (
                scheme,
                host,
                args.port, args.voice_mode,
                ", voice-agent=standalone" if gateway.voice_agent is not None else "",
                (", dsh=" + args.dsh_relay + ", reply-timeout=%.1fs" % args.dsh_reply_timeout)
                if gateway.dsh is not None else ""))
        except OSError as e:
            log("mock gateway bind failed on %s:%d: %s" % (host, args.port, e))
    if not servers:
        raise RuntimeError("could not bind any gateway address")
    dsh_task = asyncio.create_task(gateway.dsh.run()) if gateway.dsh is not None else None
    bridge_task = None
    if args.hub_url:
        if not auth_token:
            log("hub bridge: not starting (no auth token configured)")
        else:
            local_scheme = "wss" if ssl_ctx else "ws"
            bridge_ssl = ssl.create_default_context(cafile=args.tls_cert) if ssl_ctx else None
            channels = [c.strip() for c in str(args.hub_channel).split(",") if c.strip()]
            bridge_tasks = []
            for ch in channels:
                local_path = "/ws/voice" if ch == "voice" else "/ws/agent"
                local_url = f"{local_scheme}://127.0.0.1:{args.port}{local_path}"
                log("hub bridge: enabled ->", args.hub_url, "channel=", ch, "local=", local_url)
                bridge_tasks.append(asyncio.create_task(
                    run_hub_bridge(args.hub_url, ch, local_url, auth_token, bridge_ssl)))
            bridge_task = bridge_tasks
    if (gateway.tts_backend == "qwen" and gateway.coopanion_runtime) or (
            gateway.tts_backend == "gptsovits" and gateway.gptsovits_url):
        async def _prewarm_reply_cache():
            phrases = [
                "你在哪个城市呀？告诉我，我帮你查。",
                "能再说具体一点吗？",
                "没听清呢，你再说一遍好吗？",
                "嗯？我没太听懂，能再说具体一点吗？",
                "好呀，确认啦。",
                "好的，已取消。",
                "好呀，我们重新开始。",
                "我是小腕呀，能陪你聊天，也能帮你操作手表。",
                "好呀，打开啦。要对它说什么？",
                "好，发过去啦。",
                "好呀，那先不发了。",
                "好呀，调大啦。",
                "好呀，调小啦。",
                "好呀，已静音。",
                "好呀，打开设置。",
                "好呀，回到首页。",
                "好呀，打开天气。",
                "好呀，打开音乐。",
                "好呀，打开审批。",
                "好呀，手电筒亮啦。",
                "好呀，手电筒关啦。",
                "好呀，打开系统设置。",
                "好呀，打开WiFi设置。",
                "好呀，打开勿扰模式。",
                "好呀，关闭勿扰模式。",
                "好呀，调亮屏幕。",
                "好呀，调暗屏幕。",
                "好呀，正在重新连接。",
                "好呀，退出。",
                "好呀，新建一个会话。",
                "好呀，打开当前会话设置。",
                "好呀，回到当前会话。",
                "好呀，打开诊断。",
                "好呀，上一首。",
                "好呀，下一首。",
                "好呀，停止当前任务。",
                "好呀，停止播放。",
                "好呀，允许这一次。",
                "好呀，关于你的长期记忆都清空啦，我们重新认识吧。",
                "好呀，关于这个的记忆我忘掉啦。",
                "好呀，关闭健康监测和主动健康提醒。",
                "好呀，关闭语音唤醒。",
                "好呀，切换手电筒。",
                "好呀，发给当前会话。",
                "好呀，取消所有提醒。",
                "好呀，取消置顶。",
                "好呀，已拒绝。",
                "好呀，开启健康监测。",
                "好呀，开启健康监测；手表会带你授权，按提示允许后我就能看到健康数据啦。",
                "好呀，归档当前会话。",
                "好呀，恢复归档。",
                "好呀，恢复音量。",
                "好呀，我会主动和你聊的。",
                "好呀，我先安静听着。",
                "好呀，我理顺了，发过去啦。",
                "好呀，打开会话并发出去啦。",
                "好呀，打开时钟。",
                "好呀，打开语音唤醒。",
                "好呀，打开闹钟。",
                "好呀，拜拜，回头再聊。",
                "好呀，挂啦。",
                "好呀，接通啦。",
                "好呀，播放。",
                "好呀，暂停。",
                "好呀，清除会话筛选。",
                "好呀，置顶当前会话。",
                "好呀，让手表刷新一下最新的健康数据。",
                "好呀，语音播报已关闭。",
                "好呀，语音播报已开启。",
                "好呀，返回。",
                "好呀，这就关掉手电筒。",
                "好呀，这就关闭勿扰模式。",
                "好呀，这就切换手电筒。",
                "好呀，这就打开勿扰模式。",
                "好呀，这就打开手电筒。",
                "好呀，这就调亮屏幕。",
                "好呀，这就调暗屏幕。",
                "好呀，那先不发。",
                "好呀，那先不开始。",
                "好呀，那先聊到这儿，拜拜啦。",
                "你在哪个城市呀？",
                "告诉我，我帮你查。",
                "要对它说什么？",
                "嗯？",
                "铃声挑好了吗？",
                "都零点多了，还不睡呀？",
                "都一点多了，闹钟定好了就早点睡吧。",
                "那今天出门，记得加件外套呀。",
                "这会儿都快两点了，看完早点睡呀。",
                "这么晚还醒着，是手机太好玩了，还是睡不着呀？",
                "这么晚还没睡，是在忙项目还是刷手机呀？",
                "这一步测通啦，接下来还要验证别的吗？",
                "诶，还在吗？",
                "诶，你下午这会儿忙不忙呀？",
                "这个操作要确认一下，确定吗？说“确认”或“取消”。",
                "刚才的操作还等你确认哦。",
                "嗯……我刚刚有点走神，你再跟我说一遍好不好？",
                "我没有听清，请再说一次。",
                "那句没听清，再说一次好吗？",
                "你想定在几点呀？",
                "你想问的是哪个时间呀？",
                "你想让我分析哪一个项目或会话呀？我还没确定目标呢。",
                "好，已确认。",
                "晚安呀，做个好梦。",
                "睡得太晚啦，今晚早点休息哦。",
                "睡得有点少，中午记得补个觉呀。",
                "怎么这么安静呀，是在想事情吗？",
                "我还在听着呢，想聊什么都可以呀。",
                "那我先安静陪着你，想聊了叫我一声呀。",
                "我才刚认识你不久，还没记住什么呢，多和我聊聊呀。",
                "我查了一下，暂时没找到明确答案，换个更具体的问法试试？",
                "你好呀，有什么想让我帮忙的吗？",
                "要设几点的闹钟呀？说个“七点半”就行。",
                "屏幕现在亮着。",
                "屏幕现在关着。",
                "现在没有正在运行的任务。",
                "手表还没读到电量信息，稍后再试。",
                "要不要我帮你看看健康权限开没开呀？",
                "要不要听听我随便说点啥？",
                "明天不是要回家嘛。",
                "我没想好怎么回答，请再说一次。",
                "我是小腕呀，陪你聊天，也帮你操作手表。",
                "好呀，语音助手音量调大啦。",
                "好呀，打开《接管会话并规避敏感信息》啦。",
                "好呀，打开《RCV变声器工具音源调研》啦。",
                "健康数据要是不太准，要不要我帮你核对下权限呀？",
                "不想查也没关系。",
            ]
            t0 = time.monotonic()
            done = 0
            for phrase in phrases:
                try:
                    if gateway.tts_backend == "qwen":
                        await asyncio.to_thread(
                            synth_tts_pcm, phrase, backend="qwen",
                            coopanion_runtime=gateway.coopanion_runtime,
                            sherpa_tts_model=gateway.sherpa_tts_model, gptsovits_url=gateway.gptsovits_url)
                    else:
                        # gptsovits prewarms directly into the gateway PCM cache
                        # (synth_gptsovits_pcm fails rather than silently caching
                        # a sherpa fallback when the worker is unavailable).
                        await gateway.synth_tts_cached(phrase, allow_fallback=False)
                    done += 1
                except Exception as e:
                    log("%s reply cache prewarm failed at phrase %d/%d: %s" % (
                        gateway.tts_backend, done + 1, len(phrases), e))
                    break
            log("%s reply cache prewarmed: %d/%d phrases in %.2fs" % (
                gateway.tts_backend, done, len(phrases), time.monotonic() - t0))
        asyncio.create_task(_prewarm_reply_cache())
    await asyncio.gather(*(srv.serve_forever() for srv in servers))


if __name__ == "__main__":
    try:
        asyncio.run(main())
    except KeyboardInterrupt:
        pass
