#!/usr/bin/env python3
"""Minimal mock WatchAgent control-plane WebSocket gateway (stdlib only).

Protocol v1:
  client -> {"v":1,"type":"hello","client":"watchagent","last_seq":N}
  server -> {"v":1,"type":"snapshot","seq":N,"payload":{"sessions":[...],"approvals":[...]}}
  server -> {"v":1,"type":"session.delta","seq":N,"payload":{"session":{...}}}
  server -> {"v":1,"type":"approval.requested","seq":N,"payload":{...}}
  server -> {"v":1,"type":"approval.resolved","seq":N,"payload":{"request_id":"...","decision":"allow_once|deny"}}
  client -> {"v":1,"type":"approval.respond","client_msg_id":"...","payload":{"request_id":"...","decision":"..."}}

Run: python tools/mock-gateway/server.py [--port 8765]
"""
import argparse
import asyncio
import base64
import hashlib
import json
import struct
import sys

GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"


def log(*args):
    print(*args, flush=True)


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


class Gateway:
    def __init__(self):
        self.sessions = make_sessions()
        self.approvals = make_approvals()
        self.seq = 1
        self.clients = set()
        self.sim_started = False

    def session(self, sid):
        for s in self.sessions:
            if s["id"] == sid:
                return s
        return None

    def snapshot(self):
        return {"v": 1, "type": "snapshot", "seq": self.seq,
                "payload": {"sessions": self.sessions, "approvals": self.approvals}}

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
            await self.send(client, self.snapshot())
            if not self.sim_started:
                self.sim_started = True
                asyncio.create_task(self.simulate())
        elif typ == "approval.respond":
            payload = obj.get("payload") or {}
            rid = payload.get("request_id")
            decision = payload.get("decision", "deny")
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
        elif typ == "ping":
            await self.send(client, {"v": 1, "type": "pong"})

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


def make_handler(gateway):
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
        key = headers.get("sec-websocket-key", "")
        accept = base64.b64encode(hashlib.sha1((key + GUID).encode()).digest()).decode()
        writer.write(("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
                      f"Sec-WebSocket-Accept: {accept}\r\n\r\n").encode("latin1"))
        await writer.drain()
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
            writer.close()
            log("client disconnected", peer, "clients:", len(gateway.clients))
    return handle


async def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--port", type=int, default=8765)
    args = ap.parse_args()
    gateway = Gateway()
    server = await asyncio.start_server(make_handler(gateway), "127.0.0.1", args.port)
    log("mock gateway listening ws://127.0.0.1:%d/ws/agent" % args.port)
    async with server:
        await server.serve_forever()


if __name__ == "__main__":
    try:
        asyncio.run(main())
    except KeyboardInterrupt:
        pass
