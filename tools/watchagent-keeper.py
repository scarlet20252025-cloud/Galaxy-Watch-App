#!/usr/bin/env python3
"""Keep WatchAgent's local control-plane chain alive.

Chain: current DSH Web port -> dsh-relay (:19390) -> mock-gateway (:8765, TLS) -> public Hub (agent channel) -> watch.

The keeper is intended to run hidden at logon (and is safe to run repeatedly: a
named mutex enforces a single instance). Every few seconds it:
  1. discovers the current DSH GUI port by probing the DeepSeek Harness process's
     listening ports (the port changes every time DSH restarts);
  2. makes sure the relay runs on :19390 against that DSH port;
  3. makes sure the gateway runs on :8765 with the hub bridge and the current relay;
  4. watches the public Hub /health; if our backend disappears for two checks it
     restarts the gateway (its outbound bridge auto-reconnects, this covers hangs).
Existing healthy processes are adopted, so the keeper can be restarted freely.
"""
import ctypes
import json
import os
import re
import ssl
import subprocess
import sys
import time
import urllib.request
import urllib.error
from datetime import datetime

import psutil

PROJECT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
WORK = r"E:/肥鱼不乐园"
LOG_DIR = os.path.join(WORK, "gateway-relay")
STATE_DIR = os.path.join(WORK, "gateway-relay")
KEEPER_LOG = os.path.join(LOG_DIR, "keeper.log")
RELAY_LOG = os.path.join(LOG_DIR, "relay.log")
GATEWAY_LOG = os.path.join(LOG_DIR, "gateway.log")
STATE_FILE = os.path.join(WORK, "dsh-relay-state.json")
RELAY_TOKEN_FILE = r"C:/Users/63526/.dsh-watch-relay-token"
WATCH_PUBLIC = os.path.join(WORK, "watch-public")
TLS_CERT = os.path.join(WATCH_PUBLIC, "agent-cert.pem")
TLS_KEY = os.path.join(WATCH_PUBLIC, "agent-key.pem")
AUTH_TOKEN_FILE = os.path.join(WATCH_PUBLIC, "auth-token.txt")
HUB_HEALTH = "https://39.108.93.52:10020/health"
RELAY_PORT = 19390
GATEWAY_PORT = 8765
NODE = r"D:/nodejs/node.exe"
PY = sys.executable
CREATE_NO_WINDOW = 0x08000000 if os.name == "nt" else 0
DSH_MARKERS = (b"dsh web authentication required", b"DeepSeek Harness", b"__DSH_BOOT__")


def log(msg):
    os.makedirs(LOG_DIR, exist_ok=True)
    line = f"[{datetime.now().strftime('%Y-%m-%d %H:%M:%S')}] {msg}"
    try:
        with open(KEEPER_LOG, "a", encoding="utf-8") as f:
            f.write(line + "\n")
    except Exception:
        pass


def rotate(path, limit=4 * 1024 * 1024):
    try:
        if os.path.exists(path) and os.path.getsize(path) > limit:
            os.replace(path, path + ".1")
    except Exception:
        pass


def listening_pids():
    out = {}
    try:
        for c in psutil.net_connections(kind="tcp"):
            if c.status == psutil.CONN_LISTEN and c.laddr:
                out.setdefault(c.laddr.port, set()).add(c.pid)
    except Exception:
        pass
    return out


def pid_cmdline(pid):
    try:
        return " ".join(psutil.Process(pid).cmdline())
    except Exception:
        return ""


def kill_pid_tree(pid):
    try:
        p = psutil.Process(pid)
        for child in p.children(recursive=True):
            try:
                child.kill()
            except Exception:
                pass
        p.kill()
        try:
            p.wait(timeout=3)
        except Exception:
            pass
    except Exception:
        pass


def kill_port(port):
    pids = listening_pids().get(port, set())
    for pid in pids:
        if pid and pid != os.getpid():
            kill_pid_tree(pid)
    if pids:
        time.sleep(0.5)


def http_get(url, timeout=3.0, unverified=False, headers=None):
    ctx = ssl._create_unverified_context() if unverified else None
    req = urllib.request.Request(url, headers=headers or {})
    with urllib.request.urlopen(req, timeout=timeout, context=ctx) as r:
        return r.status, r.read(4096)


_cached_dsh_port = None


def _probe_dsh(port, timeout=1.2):
    try:
        with urllib.request.urlopen(f"http://127.0.0.1:{port}/", timeout=timeout) as r:
            status, body = r.status, r.read(4096)
    except urllib.error.HTTPError as e:
        try:
            status, body = e.code, e.read(4096)
        except Exception:
            return False
    except Exception:
        return False
    return bool(any(m in body for m in DSH_MARKERS) or (status in (200, 401, 403) and b"dsh" in body.lower()))


def _relay_dsh_port_hint():
    """Port the currently running relay points at (survives keeper restarts)."""
    for pid in listening_pids().get(RELAY_PORT, set()):
        cmd = pid_cmdline(pid)
        if "dsh-relay" in cmd or "server.mjs" in cmd:
            m = re.search(r"--dsh-port\s+(\d+)", cmd)
            if m:
                return int(m.group(1))
    return None


def find_dsh_port():
    """Return the current DSH Web port.

    DSH's GUI port changes on every restart. While DSH is busy executing a turn
    its HTTP root can take longer than a short timeout, so the port is also
    accepted when it is still owned by a running DeepSeek Harness process or is
    the port the already-running relay points at.
    """
    global _cached_dsh_port
    dsh_ports = set()
    for p in psutil.process_iter(["pid", "name"]):
        try:
            name = (p.info.get("name") or "").lower()
            if "deepseek harness" not in name and "dsh" not in name:
                continue
            for c in psutil.Process(p.info["pid"]).net_connections(kind="tcp"):
                if c.status == psutil.CONN_LISTEN and c.laddr and c.laddr.port > 1024:
                    dsh_ports.add(c.laddr.port)
        except Exception:
            continue
    listening = listening_pids()
    relay_hint = _relay_dsh_port_hint()
    ordered = []
    for port in (_cached_dsh_port, relay_hint):
        if port and port not in ordered:
            ordered.append(port)
    for port in sorted(dsh_ports):
        if port not in ordered:
            ordered.append(port)
    for port in listening:
        if port not in ordered and port not in (RELAY_PORT, GATEWAY_PORT) and 1024 < port < 65536:
            ordered.append(port)
    # Fast path first: HTTP root identifies the DSH GUI reliably.
    for port in ordered[:12]:
        if _probe_dsh(port, timeout=1.5):
            _cached_dsh_port = port
            return port
    # Busy DSH: keep a port that is definitely still DSH's (cached, relay's, or
    # one of the DSH process listeners) instead of flapping and restarting the
    # relay/gateway against a dead port.
    for port in (_cached_dsh_port, relay_hint):
        if port and port in listening and (port in dsh_ports or _probe_dsh(port, timeout=2.5)):
            _cached_dsh_port = port
            return port
    # Last resort: probe all remaining listeners (the old fallback path).
    for port in ordered[12:]:
        if _probe_dsh(port, timeout=1.5):
            _cached_dsh_port = port
            return port
    return None


def relay_ok(port_expected):
    pids = listening_pids().get(RELAY_PORT, set())
    for pid in pids:
        cmd = pid_cmdline(pid)
        if "dsh-relay" not in cmd or "server.mjs" not in cmd:
            continue
        m = re.search(r"--dsh-port\s+(\d+)", cmd)
        if not m or int(m.group(1)) != port_expected:
            continue
        # verify API with the relay token
        try:
            tok = open(RELAY_TOKEN_FILE, encoding="utf-8").read().strip()
            status, body = http_get(f"http://127.0.0.1:{RELAY_PORT}/api/sessions", timeout=4.0,
                                    headers={"Authorization": "Bearer " + tok})
            if status == 200:
                return True
        except Exception:
            return False
    return False


def wait_port(port, timeout=8.0):
    deadline = time.time() + timeout
    while time.time() < deadline:
        if port in listening_pids():
            return True
        time.sleep(0.4)
    return False


def start_relay(dsh_port):
    rotate(RELAY_LOG)
    with open(RELAY_LOG, "ab") as lf:
        lf.write(f"\n=== keeper start relay -> DSH {dsh_port} @ {datetime.now()} ===\n".encode())
    kill_port(RELAY_PORT)
    cmd = [NODE, "tools/dsh-relay/src/server.mjs", "--port", str(RELAY_PORT),
           "--dsh-port", str(dsh_port), "--state-file", STATE_FILE]
    subprocess.Popen(cmd, cwd=PROJECT, stdin=subprocess.DEVNULL, stdout=open(RELAY_LOG, "ab"),
                     stderr=subprocess.STDOUT, creationflags=CREATE_NO_WINDOW, close_fds=True)
    wait_port(RELAY_PORT)
    log(f"relay started for DSH port {dsh_port}")


def gateway_ok(dsh_port):
    pids = listening_pids().get(GATEWAY_PORT, set())
    for pid in pids:
        cmd = pid_cmdline(pid)
        if "mock-gateway" not in cmd or "server.py" not in cmd:
            continue
        if f"--port {GATEWAY_PORT}" not in cmd and f"--port {GATEWAY_PORT} ".strip() not in cmd:
            # cmdline renders as separate args; check both forms
            if f"--port" not in cmd:
                continue
        if "--hub-channel agent" not in cmd or "--hub-url" not in cmd:
            continue
        if "--dsh-relay" not in cmd:
            continue
        return True
    return False


def start_gateway():
    rotate(GATEWAY_LOG)
    with open(GATEWAY_LOG, "ab") as lf:
        lf.write(f"\n=== keeper start gateway @ {datetime.now()} ===\n".encode())
    kill_port(GATEWAY_PORT)
    env = os.environ.copy()
    env["PYTHONIOENCODING"] = "utf-8"
    cmd = [PY, "tools/mock-gateway/server.py",
           "--host", "127.0.0.1,192.168.137.1", "--port", str(GATEWAY_PORT),
           "--voice-mode", "tts", "--tts-backend", "none",
           "--tls-cert", TLS_CERT, "--tls-key", TLS_KEY,
           "--auth-token-file", AUTH_TOKEN_FILE,
           "--dsh-relay", f"http://127.0.0.1:{RELAY_PORT}",
           "--dsh-token-file", RELAY_TOKEN_FILE,
           "--dsh-session-limit", "8", "--dsh-poll-seconds", "10", "--dsh-events",
           "--hub-url", "wss://39.108.93.52:10020", "--hub-channel", "agent"]
    subprocess.Popen(cmd, cwd=PROJECT, stdin=subprocess.DEVNULL, stdout=open(GATEWAY_LOG, "ab"),
                     stderr=subprocess.STDOUT, creationflags=CREATE_NO_WINDOW, env=env, close_fds=True)
    wait_port(GATEWAY_PORT)
    log("gateway started (hub bridge -> agent channel)")


def hub_backend_up():
    try:
        status, body = http_get(HUB_HEALTH, timeout=6.0, unverified=True)
        if status == 200:
            return bool(json.loads(body.decode("utf-8")).get("backend"))
    except Exception:
        return None  # unknown (network/hub down)
    return None


def single_instance():
    if os.name != "nt":
        return True
    handle = ctypes.windll.kernel32.CreateMutexW(None, False, "WatchAgentKeeperMutex_v1")
    if ctypes.windll.kernel32.GetLastError() == 183:  # ERROR_ALREADY_EXISTS
        return False
    single_instance._handle = handle
    return True


def main():
    if not single_instance():
        return
    os.makedirs(LOG_DIR, exist_ok=True)
    log("keeper starting")
    last_dsh = None
    hub_fail = 0
    warned_no_dsh = 0
    while True:
        try:
            dsh = find_dsh_port()
            if dsh is None:
                warned_no_dsh += 1
                if warned_no_dsh == 1 or warned_no_dsh % 30 == 0:
                    log("DSH Web port not found (waiting for DeepSeek Harness)")
                time.sleep(4)
                continue
            warned_no_dsh = 0
            if dsh != last_dsh:
                log(f"DSH Web port = {dsh} (was {last_dsh})")
                # a new DSH port usually means a DSH restart: both processes must follow
                if not relay_ok(dsh):
                    start_relay(dsh)
                    time.sleep(1.5)
                    hub_fail = 0
                    start_gateway()
                elif not gateway_ok(dsh):
                    start_gateway()
                last_dsh = dsh
            else:
                if not relay_ok(dsh):
                    log("relay unhealthy -> restart")
                    start_relay(dsh)
                    time.sleep(1.5)
                    hub_fail = 0
                    start_gateway()
                elif not gateway_ok(dsh):
                    log("gateway not running -> start")
                    start_gateway()
            # hub bridge watchdog (only while both local services are up)
            if relay_ok(dsh) and gateway_ok(dsh):
                if not os.path.exists(os.path.join(STATE_DIR, "gateway_started_at")):
                    pass
                up = hub_backend_up()
                if up is False:
                    hub_fail += 1
                    log(f"hub backend down ({hub_fail}/2)")
                    if hub_fail >= 2:
                        log("hub backend unavailable twice -> restart gateway")
                        start_gateway()
                        hub_fail = 0
                elif up is True:
                    if hub_fail:
                        log("hub backend restored")
                    hub_fail = 0
        except Exception as e:
            log(f"loop error: {type(e).__name__}: {e}")
        time.sleep(4)


if __name__ == "__main__":
    main()
