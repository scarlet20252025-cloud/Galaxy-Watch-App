"""Unit tests for AAP-style incremental DSH state projection in server.Gateway.

Run: python -m unittest test_incremental_sync -v
"""
import asyncio
import json
import struct
import unittest

import server


class FakeClient:
    def __init__(self, name):
        self.name = name
        self.frames = []

    def write(self, data):
        self.frames.append(data)

    async def drain(self):
        pass

    def is_closing(self):
        return False


def decode_frame(frame):
    b1 = frame[1]
    ln = b1 & 0x7F
    off = 2
    if ln == 126:
        ln = struct.unpack(">H", frame[2:4])[0]
        off = 4
    elif ln == 127:
        ln = struct.unpack(">Q", frame[2:10])[0]
        off = 10
    return json.loads(frame[off:off + ln].decode("utf-8"))


class CaptureGateway(server.Gateway):
    def __init__(self):
        super().__init__()
        self.events = []
        self.clients = set()
        self.watch_targets = {}
        self._dsh_prev = None
        self.seq = 1

    async def broadcast(self, obj):
        self.events.append(("broadcast", obj))

    async def send(self, client, obj):
        self.events.append(("send", client, obj))


def sess(sid, title="T", preview="p"):
    return {"id": sid, "title": title, "workspace": "W", "state": "idle",
            "preview": preview, "updated_at": "12:00", "pending_approvals": 0}


def msg(mid, sid, text):
    return {"id": mid, "session_id": sid, "role": "agent", "text": text, "time": "12:00"}


def state(sessions, approvals, messages, changed=True):
    return {"sessions": sessions, "approvals": approvals, "messages": messages, "changed": changed}


class IncrementalSyncTests(unittest.TestCase):
    def run_async(self, coro):
        return asyncio.run(coro)

    def test_initial_snapshot_then_delta_and_scoped_upsert(self):
        async def scenario():
            g = CaptureGateway()
            c1, c2 = FakeClient("watch"), FakeClient("other")
            g.clients = {c1, c2}
            g.watch_targets = {c1: "s1", c2: "s2"}

            # 1) initial state -> full snapshot broadcast
            await g.apply_dsh_state(state([sess("s1"), sess("s2")], [], [msg("m1", "s1", "a")]))
            self.assertEqual(len(g.events), 1)
            kind, obj = g.events[0]
            self.assertEqual(kind, "broadcast")
            self.assertEqual(obj["type"], "snapshot")
            self.assertEqual({x["id"] for x in obj["payload"]["sessions"]}, {"s1", "s2"})

            g.events.clear()
            # 2) s1 changes + new message for s1 -> delta broadcast + upsert only to c1
            await g.apply_dsh_state(state(
                [sess("s1", preview="new"), sess("s2")], [], [msg("m1", "s1", "a"), msg("m2", "s1", "b")]))
            types = [x[1]["type"] for x in g.events if x[0] == "broadcast"]
            self.assertIn("session.delta", types)
            self.assertEqual(len(c1.frames), 1)
            up1 = decode_frame(c1.frames[0])
            self.assertEqual(up1["type"], "message.upsert")
            self.assertEqual(up1["payload"]["message"]["id"], "m2")
            self.assertEqual(c2.frames, [])  # s2 subscriber must not receive s1's message

            g.events.clear()
            c1.frames.clear(); c2.frames.clear()
            # 3) message for s2 only -> c2 gets upsert, c1 does not
            await g.apply_dsh_state(state(
                [sess("s1", preview="new"), sess("s2")], [],
                [msg("m1", "s1", "a"), msg("m2", "s1", "b"), msg("m3", "s2", "c")]))
            self.assertEqual(len(c2.frames), 1)
            self.assertEqual(decode_frame(c2.frames[0])["payload"]["message"]["id"], "m3")
            self.assertEqual(c1.frames, [])

            g.events.clear()
            # 4) approval added -> approval.requested broadcast
            await g.apply_dsh_state(state(
                [sess("s1", preview="new"), sess("s2")],
                [{"id": "a1", "session_id": "s1", "tool": "shell", "summary": "x"}],
                [msg("m1", "s1", "a"), msg("m2", "s1", "b"), msg("m3", "s2", "c")]))
            req = [x[1] for x in g.events if x[0] == "broadcast" and x[1]["type"] == "approval.requested"]
            self.assertEqual(len(req), 1)
            self.assertEqual(req[0]["payload"]["approval"]["id"], "a1")

            g.events.clear()
            # 5) session added -> structural change -> full snapshot broadcast
            await g.apply_dsh_state(state(
                [sess("s1", preview="new"), sess("s2"), sess("s3")], [],
                [msg("m1", "s1", "a"), msg("m2", "s1", "b"), msg("m3", "s2", "c")]))
            snaps = [x[1] for x in g.events if x[0] == "broadcast" and x[1]["type"] == "snapshot"]
            self.assertEqual(len(snaps), 1)
            self.assertEqual({x["id"] for x in snaps[0]["payload"]["sessions"]}, {"s1", "s2", "s3"})

            g.events.clear()
            # 6) message removed -> structural change -> full snapshot
            await g.apply_dsh_state(state(
                [sess("s1", preview="new"), sess("s2"), sess("s3")], [],
                [msg("m1", "s1", "a"), msg("m3", "s2", "c")]))
            snaps = [x[1] for x in g.events if x[0] == "broadcast" and x[1]["type"] == "snapshot"]
            self.assertEqual(len(snaps), 1)

        self.run_async(scenario())

    def test_unchanged_state_emits_nothing(self):
        async def scenario():
            g = CaptureGateway()
            c1 = FakeClient("watch")
            g.clients = {c1}
            g.watch_targets = {c1: "s1"}
            await g.apply_dsh_state(state([sess("s1")], [], [msg("m1", "s1", "a")]))
            g.events.clear(); c1.frames.clear()
            await g.apply_dsh_state(state([sess("s1")], [], [msg("m1", "s1", "a")], changed=False))
            self.assertEqual(g.events, [])
            self.assertEqual(c1.frames, [])
        self.run_async(scenario())


if __name__ == "__main__":
    unittest.main()
