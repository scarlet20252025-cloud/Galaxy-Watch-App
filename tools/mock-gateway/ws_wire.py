"""Small stdlib-only WebSocket wire helpers shared by watch_hub.py and the
outbound hub bridge in server.py. No third-party dependencies."""
import asyncio
import base64
import hashlib
import os
import ssl
import struct
import urllib.parse

GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"


def encode_frame(opcode, payload=b"", mask=None):
    header = bytearray([0x80 | opcode])
    n = len(payload)
    mask_bit = 0x80 if mask else 0
    if n < 126:
        header.append(mask_bit | n)
    elif n < 65536:
        header.append(mask_bit | 126)
        header += struct.pack(">H", n)
    else:
        header.append(mask_bit | 127)
        header += struct.pack(">Q", n)
    if mask:
        header += mask
        payload = bytes(b ^ mask[i % 4] for i, b in enumerate(payload))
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


async def write_frame(writer, opcode, payload=b"", mask=None):
    writer.write(encode_frame(opcode, payload, mask))
    await writer.drain()


class WsClient:
    """Minimal RFC6455 client. Raw frames; ping is answered automatically."""

    def __init__(self, reader, writer):
        self.reader = reader
        self.writer = writer
        self.closed = False

    @classmethod
    async def connect(cls, url, token="", ssl_context=None, timeout=10.0):
        u = urllib.parse.urlsplit(url)
        secure = u.scheme in ("wss", "https")
        host = u.hostname or "127.0.0.1"
        port = u.port or (443 if secure else 80)
        path = u.path or "/"
        if u.query:
            path += "?" + u.query
        ctx = ssl_context
        if secure and ctx is None:
            ctx = ssl.create_default_context()
        reader, writer = await asyncio.wait_for(
            asyncio.open_connection(host, port, ssl=ctx, server_hostname=host if secure else None),
            timeout=timeout,
        )
        key = base64.b64encode(os.urandom(16)).decode()
        head = (
            f"GET {path} HTTP/1.1\r\nHost: {host}:{port}\r\n"
            "Upgrade: websocket\r\nConnection: Upgrade\r\n"
            f"Sec-WebSocket-Key: {key}\r\nSec-WebSocket-Version: 13\r\n"
        )
        if token:
            head += f"Authorization: Bearer {token}\r\n"
        writer.write((head + "\r\n").encode("latin1"))
        await writer.drain()
        resp = await asyncio.wait_for(reader.readuntil(b"\r\n\r\n"), timeout=timeout)
        status = resp.split(b"\r\n", 1)[0].decode("latin1", "replace")
        if " 101 " not in status:
            writer.close()
            raise ConnectionError("ws handshake failed: " + status)
        return cls(reader, writer)

    async def send_text(self, text):
        await write_frame(self.writer, 0x1, text.encode("utf-8"), mask=os.urandom(4))

    async def send_binary(self, data):
        await write_frame(self.writer, 0x2, data, mask=os.urandom(4))

    async def close(self, code=1000, reason=""):
        if self.closed:
            return
        self.closed = True
        try:
            await write_frame(
                self.writer, 0x8,
                struct.pack(">H", code) + reason.encode("utf-8", "replace"),
                mask=os.urandom(4),
            )
        except Exception:
            pass
        try:
            self.writer.close()
        except Exception:
            pass

    async def recv(self):
        """Return (opcode, payload) for text/binary/close frames.

        Handles ping/pong internally. Raises EOFError on a clean/abrupt EOF.
        """
        while True:
            try:
                opcode, payload = await read_frame(self.reader)
            except (asyncio.IncompleteReadError, ConnectionError):
                raise EOFError()
            if opcode == 0x9:
                await write_frame(self.writer, 0xA, payload, mask=os.urandom(4))
                continue
            if opcode == 0xA:
                continue
            return opcode, payload
