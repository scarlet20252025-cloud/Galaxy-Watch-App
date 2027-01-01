#!/usr/bin/env python3
"""WatchAgent public hub (Agents-Anywhere-style outbound relay).

Both the watch and the PC/voice backends connect OUTBOUND over WSS to this
process running on a public host (Alibaba Cloud ECS). No frp, no inbound ports
on the PC or voice LAN host.

Ports / paths (TLS + Bearer token required for /ws/*):
  agent port (default 10020):
    /ws/agent            watch / phone control-plane clients (multiple)
    /ws/agent-backend    PC gateway outbound bridge (server.py --hub-url)
    POST /pair           {"code":"123456"} -> {"ok":true,"token":"..."}
  voice port (default 10021):
    /ws/voice            watch voice client (single active client)
    /ws/voice-backend    voice server outbound bridge (server.py --hub-url)
  GET /health on each port reports backend/client connection state.

The agent channel supports multiple concurrent clients (watch + phone) since
2027-01-01: backend frames are broadcast to every connected client and each
client's frames are serialized onto the backend connection. The local gateway
([Gateway.clients] / watch_targets) already handles multiple clients. The voice
channel keeps the original single-client replacement semantics.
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
import time

from ws_wire import GUID, encode_frame, read_frame, write_frame


def log(*args):
    print(time.strftime("%H:%M:%S"), *args, flush=True)


class Channel:
    def __init__(self, name):
        self.name = name
        self.backend = None  # (reader, writer)
        self.clients = {}  # id(writer) -> (reader, writer, peer)
        self.multi = (name == "agent")
        self.backend_write_lock = asyncio.Lock()

    @property
    def client(self):
        if not self.clients:
            return None
        c = next(iter(self.clients.values()))
        return (c[0], c[1])


class Hub:
    def __init__(self, auth_token="", pair_code=""):
        self.auth_token = auth_token or ""
        self.pair_code = str(pair_code or "")
        if self.auth_token and not self.pair_code:
            self.pair_code = "%06d" % secrets.randbelow(1_000_000)
        self.channels = {"agent": Channel("agent"), "phone": Channel("phone"), "voice": Channel("voice")}


async def send_http(writer, status, obj):
    body = json.dumps(obj, ensure_ascii=False).encode("utf-8")
    reason = {200: "OK", 400: "Bad Request", 401: "Unauthorized", 404: "Not Found", 503: "Service Unavailable"}.get(status, "Error")
    head = (
        f"HTTP/1.1 {status} {reason}\r\nContent-Type: application/json; charset=utf-8\r\n"
        f"Content-Length: {len(body)}\r\nConnection: close\r\n\r\n"
    ).encode("utf-8")
    writer.write(head + body)
    await writer.drain()


def make_handler(hub, channel_name=None):
    """Build a request handler.

    channel_name=None is the shared agent port: it serves both the watch/legacy
    channel (/ws/agent + /ws/agent-backend) and the phone channel (/ws/phone +
    /ws/phone-backend), so the two devices get independent local gateway
    backend connections and independent watch_targets.  A non-None value (the
    voice port) keeps the fixed single-channel paths.
    """
    fixed = channel_name is not None
    if fixed:
        client_path = "/ws/agent" if channel_name == "agent" else "/ws/voice"
        backend_path = "/ws/agent-backend" if channel_name == "agent" else "/ws/voice-backend"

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
        first = request.decode("latin1").split("\r\n", 1)[0]
        parts = first.split(" ")
        method = parts[0] if parts else "GET"
        path = (parts[1] if len(parts) > 1 else "/").split("?", 1)[0]

        if path == "/health" and method == "GET":
            if fixed:
                ch = hub.channels[channel_name]
                await send_http(writer, 200, {
                    "ok": True, "channel": channel_name, "auth": bool(hub.auth_token),
                    "backend": ch.backend is not None, "client": bool(ch.clients),
                    "clients": len(ch.clients),
                    "backend_peer": str(ch.backend[1].get_extra_info("peername")) if ch.backend else None,
                })
            else:
                a = hub.channels["agent"]
                ph = hub.channels["phone"]
                await send_http(writer, 200, {
                    "ok": True, "channel": "agent", "auth": bool(hub.auth_token),
                    "backend": a.backend is not None, "client": bool(a.clients),
                    "clients": len(a.clients),
                    "backend_peer": str(a.backend[1].get_extra_info("peername")) if a.backend else None,
                    "phone": {"backend": ph.backend is not None, "client": bool(ph.clients),
                              "clients": len(ph.clients),
                              "backend_peer": str(ph.backend[1].get_extra_info("peername")) if ph.backend else None},
                    "voice": {"backend": hub.channels["voice"].backend is not None,
                              "client": bool(hub.channels["voice"].clients)},
                })
            writer.close()
            return

        if path == "/pair" and method == "POST":
            if fixed and channel_name == "voice":
                await send_http(writer, 404, {"ok": False, "error": "not found"})
                writer.close()
                return
            try:
                length = int(headers.get("content-length", "0") or "0")
                body = await reader.readexactly(length) if length > 0 else b"{}"
                obj = json.loads(body.decode("utf-8"))
            except Exception:
                await send_http(writer, 400, {"ok": False, "error": "bad json"})
                writer.close()
                return
            code = str(obj.get("code") or "").strip()
            if not hub.auth_token:
                await send_http(writer, 400, {"ok": False, "error": "pairing disabled"})
            elif code and hub.pair_code and hmac.compare_digest(code, hub.pair_code):
                hub.pair_code = "%06d" % secrets.randbelow(1_000_000)
                log("pairing ok; new pairing code:", hub.pair_code)
                await send_http(writer, 200, {"ok": True, "token": hub.auth_token})
            else:
                log("pairing failed from", peer)
                await send_http(writer, 401, {"ok": False, "error": "invalid pairing code"})
            writer.close()
            return

        if fixed:
            ch = hub.channels[channel_name]
            cpath, bpath = client_path, backend_path
            valid = (path == cpath or path == bpath)
        else:
            if path in ("/ws/phone", "/ws/phone-backend"):
                ch = hub.channels["phone"]
                cpath, bpath = "/ws/phone", "/ws/phone-backend"
                valid = True
            elif path in ("/ws/agent", "/ws/agent-backend"):
                ch = hub.channels["agent"]
                cpath, bpath = "/ws/agent", "/ws/agent-backend"
                valid = True
            else:
                valid = False
        if not valid:
            await send_http(writer, 404, {"ok": False, "error": "not found"})
            writer.close()
            return
        if hub.auth_token:
            expected = "Bearer " + hub.auth_token
            if not hmac.compare_digest(headers.get("authorization", ""), expected):
                log("unauthorized", ch.name, "attempt from", peer, "path", path)
                await send_http(writer, 401, {"ok": False, "error": "unauthorized"})
                writer.close()
                return
        key = headers.get("sec-websocket-key", "")
        if not key:
            await send_http(writer, 400, {"ok": False, "error": "not websocket"})
            writer.close()
            return
        is_backend = path == bpath
        if not is_backend and ch.backend is None:
            await send_http(writer, 503, {"ok": False, "error": "backend offline"})
            writer.close()
            return
        accept = base64.b64encode(hashlib.sha1((key + GUID).encode()).digest()).decode()
        writer.write((
            "HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
            f"Sec-WebSocket-Accept: {accept}\r\n\r\n"
        ).encode("latin1"))
        await writer.drain()

        if is_backend:
            await run_backend(ch, reader, writer, peer)
        else:
            await run_client(ch, reader, writer, peer)

    return handle


async def run_backend(ch, reader, writer, peer):
    old = ch.backend
    ch.backend = (reader, writer)
    if old is not None:
        try:
            old[1].close()
        except Exception:
            pass
    log(f"[{ch.name}] backend connected {peer}")
    try:
        while True:
            try:
                opcode, payload = await asyncio.wait_for(read_frame(reader), timeout=25)
            except asyncio.TimeoutError:
                await write_frame(writer, 0x9, b"hb")
                continue
            if opcode in (0x1, 0x2):
                # Fan out control-plane frames to every client (watch + phone).
                for key, c in list(ch.clients.items()):
                    try:
                        await write_frame(c[1], opcode, payload)
                    except Exception:
                        ch.clients.pop(key, None)
                        try:
                            c[1].close()
                        except Exception:
                            pass
            elif opcode == 0x9:
                await write_frame(writer, 0xA, payload)
            elif opcode == 0x8:
                break
    except (asyncio.IncompleteReadError, ConnectionError, OSError):
        pass
    except Exception as e:
        log(f"[{ch.name}] backend error:", e)
    finally:
        if ch.backend is not None and ch.backend[1] is writer:
            ch.backend = None
        try:
            writer.close()
        except Exception:
            pass
        log(f"[{ch.name}] backend disconnected {peer}")
        # Only drop clients when no replacement backend took over.
        if ch.backend is None and ch.clients:
            for key, c in list(ch.clients.items()):
                ch.clients.pop(key, None)
                try:
                    await write_frame(c[1], 0x8, struct.pack(">H", 1011) + b"backend offline")
                    c[1].close()
                except Exception:
                    pass


async def run_client(ch, reader, writer, peer):
    if not ch.multi:
        # Voice keeps single-client replacement semantics.
        for old in list(ch.clients.values()):
            try:
                old[1].close()
            except Exception:
                pass
        ch.clients.clear()
    ch.clients[id(writer)] = (reader, writer, peer)
    log(f"[{ch.name}] client connected {peer} (clients={len(ch.clients)})")
    try:
        while True:
            try:
                opcode, payload = await asyncio.wait_for(read_frame(reader), timeout=25)
            except asyncio.TimeoutError:
                await write_frame(writer, 0x9, b"hb")
                continue
            if opcode in (0x1, 0x2):
                b = ch.backend
                if b is None:
                    break
                try:
                    # Multiple client coroutines share one backend connection: frame writes must not interleave.
                    async with ch.backend_write_lock:
                        b = ch.backend
                        if b is None:
                            break
                        await write_frame(b[1], opcode, payload)
                except Exception:
                    break
            elif opcode == 0x9:
                await write_frame(writer, 0xA, payload)
            elif opcode == 0x8:
                break
    except (asyncio.IncompleteReadError, ConnectionError, OSError):
        pass
    except Exception as e:
        log(f"[{ch.name}] client error:", e)
    finally:
        cur = ch.clients.get(id(writer))
        if cur is not None and cur[1] is writer:
            ch.clients.pop(id(writer), None)
        try:
            writer.close()
        except Exception:
            pass
        log(f"[{ch.name}] client disconnected {peer} (clients={len(ch.clients)})")


async def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--host", default="0.0.0.0")
    ap.add_argument("--agent-port", type=int, default=10020)
    ap.add_argument("--voice-port", type=int, default=10021)
    ap.add_argument("--tls-cert", default=os.environ.get("WATCH_TLS_CERT", ""))
    ap.add_argument("--tls-key", default=os.environ.get("WATCH_TLS_KEY", ""))
    ap.add_argument("--auth-token", default=os.environ.get("WATCH_AUTH_TOKEN", ""))
    ap.add_argument("--auth-token-file", default=os.environ.get("WATCH_AUTH_TOKEN_FILE", ""))
    ap.add_argument("--pair-code", default=os.environ.get("WATCH_PAIR_CODE", ""))
    args = ap.parse_args()
    token = (args.auth_token or "").strip()
    if not token and args.auth_token_file:
        token = open(args.auth_token_file, encoding="utf-8").read().strip()
    if not token:
        raise SystemExit("auth token is required for the public hub")
    if not (args.tls_cert and args.tls_key):
        raise SystemExit("TLS cert/key are required for the public hub")
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    ctx.minimum_version = ssl.TLSVersion.TLSv1_2
    ctx.load_cert_chain(args.tls_cert, args.tls_key)
    hub = Hub(token, args.pair_code)
    log("auth: token required; pairing code:", hub.pair_code, "(POST /pair, single-use)")
    agent = await asyncio.start_server(make_handler(hub, None), args.host, args.agent_port, ssl=ctx)
    voice = await asyncio.start_server(make_handler(hub, "voice"), args.host, args.voice_port, ssl=ctx)
    log(f"watch hub listening wss://{args.host}:{args.agent_port} (agent) and :{args.voice_port} (voice)")
    await asyncio.gather(agent.serve_forever(), voice.serve_forever())


if __name__ == "__main__":
    try:
        asyncio.run(main())
    except KeyboardInterrupt:
        pass
