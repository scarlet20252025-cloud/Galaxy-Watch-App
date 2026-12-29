"""Unit tests for the full DSH session directory + focused-session visibility.

Covers:
  * DshBridge.session_index (fields, filtering, 60-entry cap, relay order)
  * DshBridge.ensure_session_visible (dedupe, 5-most-recent cap, log line)
  * _poll_once keeps the 8-session selection limit and appends focused rows
    (with details/messages built and caches retained)
  * refresh_once state carries session_index and directory-only changes
    flip changed=True
  * Gateway.snapshot/apply_dsh_state expose and keep session_index, and a
    directory-only change broadcasts a snapshot
  * watch.session focuses an out-of-selection session, and an unknown id keeps
    its placeholder across polls until DSH really returns it

Run: python -m unittest test_session_directory -v
"""
import asyncio
import json
import unittest

import dsh_bridge
import server
from dsh_bridge import DshBridge, select_sessions_with_workspaces


BASE_MS = 1700000000000


def make_rows(n=70, project="W1"):
    """n non-blank, non-subagent rows in one workspace (newest first)."""
    rows = []
    for i in range(n):
        rows.append({
            "id": "s%02d" % i,
            "title": "会话%02d" % i,
            "running": False,
            "waiting": False,
            "blank": False,
            "subagent": False,
            "project": project,
            "cwd": "E:/ws/" + project,
            "updatedAt": BASE_MS - i * 60000,
            "seq": i,
        })
    return rows


class FakeRelay:
    def __init__(self, rows, details=None, approvals=None, session_state=None):
        self.rows = rows
        self.details = details or {}
        self.approvals = approvals or []
        self.session_state = session_state or {}
        self.session_calls = []

    def get_sessions(self):
        return {"sessions": self.rows}

    def get_session(self, sid, through=None):
        self.session_calls.append((sid, through))
        detail = self.details.get(sid)
        if detail is None:
            return {"messages": [], "hasMore": False, "beforeSeq": 0}
        return detail

    def get_approvals(self):
        return {"approvals": self.approvals}

    def get_session_state(self):
        return self.session_state


class FakeBridgeGateway:
    """Minimal gateway stand-in for direct DshBridge tests."""

    def __init__(self):
        self.applied = []

    async def apply_dsh_state(self, state):
        self.applied.append(state)


def make_bridge(relay, limit=8, logs=None):
    logs = logs if logs is not None else []
    bridge = DshBridge(
        FakeBridgeGateway(), "http://relay.test", token="unit-test",
        session_limit=limit, log=lambda *a: logs.append(" ".join(str(x) for x in a)),
    )
    bridge.client = relay
    return bridge, logs


class FakeClient:
    def __init__(self, name):
        self.name = name

    def write(self, data):
        pass

    async def drain(self):
        pass


class CaptureGateway(server.Gateway):
    def __init__(self):
        super().__init__()
        self.events = []
        self.clients = set()
        self.watch_targets = {}

    async def broadcast(self, obj):
        self.events.append(("broadcast", obj))

    async def send(self, client, obj):
        self.events.append(("send", client, obj))


def sess(sid, title="T", preview="p", workspace="W"):
    return {"id": sid, "title": title, "workspace": workspace, "state": "idle",
            "preview": preview, "updated_at": "12:00", "pending_approvals": 0}


def msg(mid, sid, text):
    return {"id": mid, "session_id": sid, "role": "agent", "text": text, "time": "12:00"}


class SessionDirectoryTests(unittest.TestCase):
    def run_async(self, coro):
        return asyncio.run(coro)

    # ---------- selection + focus ----------

    def test_select_limit_stays_at_eight(self):
        rows = make_rows(70)
        selected = select_sessions_with_workspaces(rows, [], set(), 8)
        self.assertEqual(len(selected), 8)
        bridge, _ = make_bridge(FakeRelay(rows))
        state = bridge.refresh_once()
        self.assertEqual(len(state["sessions"]), 8)
        self.assertEqual([s["id"] for s in state["sessions"]], ["s%02d" % i for i in range(8)])

    def test_focus_appends_once_and_keeps_details_and_messages(self):
        rows = make_rows(70)
        detail = {"messages": [{"seq": 1, "role": "user", "text": "找到我"}],
                  "hasMore": False, "beforeSeq": 0}
        relay = FakeRelay(rows, details={"s40": detail})
        bridge, logs = make_bridge(relay)
        self.assertTrue(bridge.ensure_session_visible("s40"))
        bridge.ensure_session_visible("s40")  # idempotent
        self.assertEqual(bridge._focus_sessions, ["s40"])
        self.assertTrue(any("DSH focus session:" in line and "s40" in line for line in logs))

        state = bridge.refresh_once()
        ids = [s["id"] for s in state["sessions"]]
        self.assertEqual(len(ids), 9)  # 8 selected + 1 focused
        self.assertEqual(ids.count("s40"), 1)
        row = next(s for s in state["sessions"] if s["id"] == "s40")
        self.assertEqual(row["title"], "会话40")
        self.assertEqual(row["workspace"], "W1")
        self.assertTrue(row["updated_at"])
        self.assertTrue(any(m["session_id"] == "s40" and m["text"] == "找到我"
                            for m in state["messages"]))
        self.assertIn("s40", [sid for sid, _ in relay.session_calls])

        # the focused session's caches survive the next poll
        state2 = bridge.refresh_once()
        self.assertFalse(state2["changed"])
        self.assertIn("s40", bridge._msg_cache)

    def test_focus_on_already_selected_session_does_not_duplicate(self):
        rows = make_rows(70)
        bridge, _ = make_bridge(FakeRelay(rows))
        self.assertTrue(bridge.ensure_session_visible("s01"))
        state = bridge.refresh_once()
        ids = [s["id"] for s in state["sessions"]]
        self.assertEqual(len(ids), 8)
        self.assertEqual(ids.count("s01"), 1)

    def test_focus_cap_keeps_latest_five(self):
        rows = make_rows(70)
        bridge, _ = make_bridge(FakeRelay(rows))
        for sid in ["s50", "s51", "s52", "s53", "s54", "s55"]:
            self.assertTrue(bridge.ensure_session_visible(sid))
        self.assertEqual(bridge._focus_sessions, ["s51", "s52", "s53", "s54", "s55"])
        self.assertFalse(bridge.ensure_session_visible(""))
        self.assertFalse(bridge.ensure_session_visible(None))
        self.assertFalse(bridge.ensure_session_visible("   "))

        state = bridge.refresh_once()
        ids = [s["id"] for s in state["sessions"]]
        self.assertEqual(len(ids), 13)  # 8 selected + 5 focused
        self.assertEqual(len(set(ids)), 13)
        for sid in ["s51", "s52", "s53", "s54", "s55"]:
            self.assertIn(sid, ids)
        self.assertNotIn("s50", ids)

        # an unknown (not in raw_list) focus id is kept but not added to sessions;
        # it evicts the oldest focus (s51), so s51 drops out of the selection too
        bridge.ensure_session_visible("no-such-session")
        self.assertEqual(bridge._focus_sessions,
                         ["s52", "s53", "s54", "s55", "no-such-session"])
        state2 = bridge.refresh_once()
        ids2 = [s["id"] for s in state2["sessions"]]
        self.assertEqual(len(ids2), 12)  # 8 selected + 4 still-existing focused
        self.assertNotIn("no-such-session", ids2)
        self.assertNotIn("s51", ids2)

    # ---------- session_index ----------

    def test_session_index_fields_filter_and_cap(self):
        rows = []
        for i in range(72):
            rows.append({
                "id": "v%02d" % i,
                "title": "会话%02d" % i,
                "running": i == 1,
                "waiting": False,
                "blank": False,
                "subagent": False,
                "project": ("W1", "W2", "W3")[i % 3],
                "cwd": "E:/ws/W%d" % (i % 3 + 1),
                "updatedAt": BASE_MS - i * 60000,
                "seq": i,
            })
        rows[0]["title"] = "RCV变声器工具音源调研"
        rows[2]["title"] = ""
        rows[3]["title"] = "长" * 100
        rows[4]["project"] = ""
        rows[4]["cwd"] = "E:/ws/OnlyCwd"
        rows[5]["project"] = "显式项目"
        rows[5]["cwd"] = "E:/ws/ignored"
        rows.insert(6, {"id": "subA", "title": "子代理", "subagent": True, "blank": False,
                        "project": "W1", "cwd": "E:/ws/W1", "updatedAt": BASE_MS, "seq": 1})
        rows.insert(12, {"id": "blankA", "title": "新会话", "subagent": False, "blank": True,
                         "project": "W1", "cwd": "E:/ws/W1", "updatedAt": BASE_MS, "seq": 2})
        rows.insert(40, {"id": "subB", "title": "子代理2", "subagent": True, "blank": True,
                         "project": "W2", "cwd": "E:/ws/W2", "updatedAt": BASE_MS, "seq": 3})
        rows.insert(70, {"id": "blankB", "title": "新会话2", "subagent": False, "blank": True,
                         "project": "W3", "cwd": "E:/ws/W3", "updatedAt": BASE_MS, "seq": 4})
        approvals = [{"eventId": "a1", "sessionId": "v02", "toolName": "shell",
                      "displayReason": "run"}]
        bridge, _ = make_bridge(FakeRelay(rows, approvals=approvals))
        bridge.ensure_session_visible("v61")  # valid row beyond the 60 cap

        state = bridge.refresh_once()
        index = state["session_index"]
        self.assertEqual(len(index), 60)
        self.assertEqual([x["id"] for x in index], ["v%02d" % i for i in range(60)])
        ids = {x["id"] for x in index}
        for skipped in ("subA", "blankA", "subB", "blankB", "v60", "v61"):
            self.assertNotIn(skipped, ids)
        by_id = {x["id"]: x for x in index}
        for item in index:
            self.assertTrue({"id", "title", "workspace", "state", "updated_at"} <= set(item))
            self.assertNotIn("subagent", item)
            self.assertNotIn("blank", item)
        self.assertEqual(by_id["v00"]["title"], "RCV变声器工具音源调研")
        self.assertEqual(by_id["v02"]["title"], "未命名会话")
        self.assertEqual(by_id["v03"]["title"], "长" * 80)
        self.assertEqual(by_id["v04"]["workspace"], "E:/ws/OnlyCwd")
        self.assertEqual(by_id["v05"]["workspace"], "显式项目")
        self.assertEqual(by_id["v00"]["state"], "idle")
        self.assertEqual(by_id["v01"]["state"], "working")
        self.assertEqual(by_id["v02"]["state"], "waiting_approval")
        self.assertEqual(by_id["v00"]["updated_at"],
                         dsh_bridge._fmt_time(rows[0]["updatedAt"]))
        # the focused row past the 60-entry directory cap is still openable;
        # the normal display selection itself still obeys session_limit
        selected_ids = [s["id"] for s in state["sessions"]]
        self.assertEqual(len(selected_ids), 9)  # 8 selected + focused v61
        self.assertIn("v61", selected_ids)
        self.assertNotIn("v61", ids)

    def test_refresh_state_always_has_directory_and_directory_only_change(self):
        rows = make_rows(70)
        bridge, _ = make_bridge(FakeRelay(rows))
        st1 = bridge.refresh_once()
        self.assertTrue(st1["changed"])
        self.assertEqual(len(st1["session_index"]), 60)
        self.assertEqual([s["id"] for s in st1["sessions"]], ["s%02d" % i for i in range(8)])

        st2 = bridge.refresh_once()
        self.assertFalse(st2["changed"])
        self.assertEqual(st2["session_index"], st1["session_index"])

        # rename an older session outside the visible 8 -> directory-only change
        rows[30]["title"] = "目录新标题"
        st3 = bridge.refresh_once()
        self.assertTrue(st3["changed"])
        self.assertEqual(st3["session_index"][30]["title"], "目录新标题")
        self.assertEqual(st3["sessions"], st1["sessions"])

        st4 = bridge.refresh_once()
        self.assertFalse(st4["changed"])
        # beyond the 60 cap and outside the visible 8 -> no change at all
        rows[65]["title"] = "第66个标题"
        st5 = bridge.refresh_once()
        self.assertFalse(st5["changed"])

    # ---------- Gateway ----------

    def test_gateway_snapshot_and_directory_updates(self):
        async def scenario():
            g = CaptureGateway()
            self.assertEqual(g.snapshot()["payload"]["session_index"], [])
            self.assertEqual(g.session_index, [])

            s1 = sess("s1")
            m1 = msg("m1", "s1", "a")
            index1 = [{"id": "s1", "title": "T", "workspace": "W", "state": "idle",
                       "updated_at": "12:00"}]
            await g.apply_dsh_state({"sessions": [s1], "approvals": [], "messages": [m1],
                                     "session_index": index1, "changed": True})
            self.assertEqual(g.session_index, index1)
            snaps = [e[1] for e in g.events if e[0] == "broadcast"
                     and e[1]["type"] == "snapshot"]
            self.assertEqual(len(snaps), 1)
            self.assertEqual(snaps[0]["payload"]["session_index"], index1)

            # empty / missing session_index never wipes the last known directory
            g.events.clear()
            await g.apply_dsh_state({"sessions": [s1], "approvals": [], "messages": [m1],
                                     "session_index": [], "changed": False})
            self.assertEqual(g.session_index, index1)
            await g.apply_dsh_state({"sessions": [s1], "approvals": [], "messages": [m1],
                                     "changed": False})
            self.assertEqual(g.session_index, index1)
            self.assertEqual(g.events, [])

            # directory-only change (changed=True, sessions/messages unchanged)
            index2 = index1 + [{"id": "s2", "title": "T2", "workspace": "W",
                                "state": "idle", "updated_at": "12:01"}]
            await g.apply_dsh_state({"sessions": [s1], "approvals": [], "messages": [m1],
                                     "session_index": index2, "changed": True})
            self.assertEqual(g.session_index, index2)
            snaps = [e[1] for e in g.events if e[0] == "broadcast"
                     and e[1]["type"] == "snapshot"]
            self.assertEqual(len(snaps), 1)
            self.assertEqual(snaps[0]["payload"]["session_index"], index2)

            # directory change even with changed=False still reaches watches
            g.events.clear()
            await g.apply_dsh_state({"sessions": [s1], "approvals": [], "messages": [m1],
                                     "session_index": index1, "changed": False})
            self.assertEqual(g.session_index, index1)
            snaps = [e[1] for e in g.events if e[0] == "broadcast"
                     and e[1]["type"] == "snapshot"]
            self.assertEqual(len(snaps), 1)
            self.assertEqual(snaps[0]["payload"]["session_index"], index1)
        self.run_async(scenario())

    async def _wait_hydration(self, g):
        for _ in range(100):
            if not g._history_hydrating:
                return
            await asyncio.sleep(0.01)

    def test_watch_session_focuses_session_outside_selection(self):
        async def scenario():
            rows = make_rows(70)
            relay = FakeRelay(rows)
            bridge, logs = make_bridge(relay)
            g = CaptureGateway()
            g.dsh = bridge
            bridge.gateway = g
            client = FakeClient("watch")
            await g.handle_text(client, json.dumps(
                {"type": "watch.session", "payload": {"session_id": "s40"}}))
            await self._wait_hydration(g)

            self.assertEqual(bridge._focus_sessions, ["s40"])
            self.assertIn("s40", [s["id"] for s in bridge.session_index])
            self.assertEqual(g.watch_targets[client], "s40")
            self.assertEqual(g.session("s40")["title"], "会话40")
            self.assertEqual(g.session("s40")["workspace"], "W1")
            self.assertEqual(len(g.sessions), 9)  # 8 selected + focused
            self.assertEqual([s["id"] for s in g.sessions].count("s40"), 1)
            self.assertNotIn("s40", g._watch_placeholders)
            self.assertIn("s40", bridge._history_preload_done)

            sends = [e for e in g.events if e[0] == "send" and e[1] is client
                     and e[2]["type"] == "snapshot"]
            self.assertGreaterEqual(len(sends), 1)
            snap = sends[-1][2]
            self.assertIn("s40", [s["id"] for s in snap["payload"]["sessions"]])
            self.assertEqual(len(snap["payload"]["session_index"]), 60)
            self.assertTrue(any("DSH focus session:" in line and "s40" in line
                                for line in logs))
        self.run_async(scenario())

    def test_watch_session_unknown_id_keeps_placeholder(self):
        async def scenario():
            rows = make_rows(70)
            relay = FakeRelay(rows)
            bridge, _ = make_bridge(relay)
            g = CaptureGateway()
            g.dsh = bridge
            bridge.gateway = g
            client = FakeClient("watch")
            await g.handle_text(client, json.dumps(
                {"type": "watch.session", "payload": {"session_id": "ghost"}}))
            await self._wait_hydration(g)

            self.assertEqual(bridge._focus_sessions, ["ghost"])
            self.assertIsNotNone(g.session("ghost"))
            self.assertIn("ghost", g._watch_placeholders)
            self.assertEqual(g.sessions[0]["id"], "ghost")
            self.assertEqual(g.watch_targets[client], "ghost")
            self.assertEqual(len(bridge.session_index), 60)

            # later polls do not drop the placeholder
            await bridge.async_refresh()
            self.assertIsNotNone(g.session("ghost"))
            self.assertIn("ghost", g._watch_placeholders)

            # once DSH really has the session, the real row replaces it
            rows.append({"id": "ghost", "title": "幽灵真身", "running": False,
                         "waiting": False, "blank": False, "subagent": False,
                         "project": "W9", "cwd": "E:/ws/W9",
                         "updatedAt": BASE_MS, "seq": 9})
            await bridge.async_refresh()
            self.assertNotIn("ghost", g._watch_placeholders)
            self.assertEqual(g.session("ghost")["title"], "幽灵真身")
            self.assertIn("ghost", [s["id"] for s in g.sessions])
        self.run_async(scenario())

    def test_mock_mode_snapshot_has_empty_directory(self):
        g = server.Gateway()
        snap = g.snapshot()
        self.assertEqual(snap["payload"]["session_index"], [])
        self.assertGreater(len(snap["payload"]["sessions"]), 0)


if __name__ == "__main__":
    unittest.main()
