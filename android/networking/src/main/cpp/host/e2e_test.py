#!/usr/bin/env python3
"""End-to-end test of the packet engine on Linux. Needs root.

    e2e_test.py <build dir> [--seconds N] [--delay MS] [--loss PERCENT] [--report FILE] [name...]

With --loss, name only scenarios whose limits are below what TCP itself reaches on such a network.
At 40 ms and 0.5% loss, one connection gets about 600 KB/s with or without speed-breaker.

Each scenario builds its own world out of network namespaces:

    phone (tunnel only) --tun--> tunnel_host (the real engine) --veth--> server

Speeds are measured by the programs at the two ends, never by the engine. "Apps" are processes
running under different UIDs.
"""
import argparse
import concurrent.futures
import json
import os
import platform
import signal
import socket
import struct
import subprocess
import sys
import tempfile
import threading
import time

KB = 1000
APP_A, APP_B, APP_C = 10101, 10102, 10103
DATA = bytes(range(256)) * 256
PORT = 8000
HAS_IPV6 = os.path.exists("/proc/net/if_inet6")
WARMUP = 1.0


# --- Programs at the two ends -------------------------------------------------------------------

class Meter:
    """Average speed, leaving out the first second."""

    def __init__(self):
        self.total = 0
        self.start = self.first = None

    def add(self, count):
        now = time.monotonic()
        if self.start is None:
            self.start = now
        self.total += count
        if self.first is None and now - self.start >= WARMUP:
            self.first = (now, self.total)
        self.last = (now, self.total)

    def rate(self):
        if self.first is None or self.last[0] <= self.first[0]:
            return 0
        return (self.last[1] - self.first[1]) / (self.last[0] - self.first[0])


def serve_tcp(conn):
    with conn:
        kind = conn.recv(1)
        try:
            if kind == b"D":  # download until the client leaves
                while True:
                    conn.sendall(DATA)
            elif kind == b"U":  # upload: answer with the speed seen here
                meter = Meter()
                while chunk := conn.recv(1 << 18):
                    meter.add(len(chunk))
                conn.sendall(json.dumps([meter.rate(), meter.total]).encode())
            elif kind == b"T":  # timed upload, for clients that can't close one direction
                meter = Meter()
                answered = False
                while chunk := conn.recv(1 << 18):
                    meter.add(len(chunk))
                    if not answered and time.monotonic() - meter.start > 6:
                        answered = True
                        conn.sendall(json.dumps([meter.rate(), meter.total]).encode() + b"\n")
            elif kind == b"E":  # echo everything after the client's FIN, to test half-close
                parts = []
                while chunk := conn.recv(1 << 18):
                    parts.append(chunk)
                conn.sendall(b"".join(parts))
        except OSError:
            pass


def udp_sender(sock, peer, rate, size, seconds):
    end = time.monotonic() + seconds
    due = time.monotonic()
    while time.monotonic() < end:
        sock.sendto(bytes(size), peer)
        due += size / rate
        time.sleep(max(0, due - time.monotonic()))


def server():
    families = [(socket.AF_INET, "0.0.0.0")]
    if HAS_IPV6:
        families.append((socket.AF_INET6, "::"))
    for family, any_address in families:
        def tcp(family=family, any_address=any_address):
            s = socket.socket(family, socket.SOCK_STREAM)
            if family == socket.AF_INET6:
                s.setsockopt(socket.IPPROTO_IPV6, socket.IPV6_V6ONLY, 1)
            s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
            s.bind((any_address, PORT))
            s.listen(256)
            while True:
                conn, _ = s.accept()
                threading.Thread(target=serve_tcp, args=(conn,), daemon=True).start()

        def udp(port, family=family, any_address=any_address):
            s = socket.socket(family, socket.SOCK_DGRAM)
            if family == socket.AF_INET6:
                s.setsockopt(socket.IPPROTO_IPV6, socket.IPV6_V6ONLY, 1)
            s.bind((any_address, port))
            meters = {}
            reports = {}
            while True:
                data, peer = s.recvfrom(65535)
                if data[:1] == b"D":
                    rate, size, seconds = struct.unpack("!III", data[1:13])
                    threading.Thread(target=udp_sender, args=(s, peer, rate, size, seconds),
                                     daemon=True).start()
                elif data[:1] == b"U":
                    meters.setdefault(peer, Meter()).add(len(data))
                elif data[:1] == b"R":
                    # The answer can be lost, so the client may ask for it again.
                    if peer in meters:
                        m = meters.pop(peer)
                        reports[peer] = json.dumps([m.rate(), m.total]).encode()
                    s.sendto(reports.get(peer, b"[0, 0]"), peer)
                else:  # echo, also used as a stand-in for DNS on port 53
                    s.sendto(data, peer)

        threading.Thread(target=tcp, daemon=True).start()
        threading.Thread(target=udp, args=(PORT,), daemon=True).start()
        threading.Thread(target=udp, args=(53,), daemon=True).start()
    print("ready", flush=True)
    signal.pause()


def connect(host, port=PORT, timeout=5):
    return socket.create_connection((host, port), timeout=timeout)


def udp_socket(host):
    s = socket.socket(socket.AF_INET6 if ":" in host else socket.AF_INET, socket.SOCK_DGRAM)
    s.settimeout(2)
    return s


def client(kind, host, seconds, extra):
    end = time.monotonic() + seconds
    if kind == "down":
        meter = Meter()
        with connect(host) as s:
            s.settimeout(10)
            s.sendall(b"D")
            while time.monotonic() < end:
                chunk = s.recv(1 << 18)
                if not chunk:
                    break
                meter.add(len(chunk))
        return [meter.rate(), meter.total]
    if kind == "up":
        with connect(host) as s:
            s.settimeout(0.2)
            # Keep this side's buffer small, so that the upload ends when we stop sending.
            s.setsockopt(socket.SOL_SOCKET, socket.SO_SNDBUF, 32768)
            s.sendall(b"U")
            while time.monotonic() < end:
                try:
                    s.send(DATA)
                except TimeoutError:
                    pass
            s.shutdown(socket.SHUT_WR)
            s.settimeout(30)
            return json.loads(s.recv(1000))
    if kind == "udpdown":
        meter = Meter()
        s = udp_socket(host)
        request = b"D" + struct.pack("!III", int(extra), 1200, int(seconds) + 1)
        s.sendto(request, (host, PORT))
        try:
            meter.add(len(s.recv(65535)))
        except TimeoutError:  # the request itself can be lost
            s.sendto(request, (host, PORT))
        while time.monotonic() < end:
            meter.add(len(s.recv(65535)))
        return [meter.rate(), meter.total]
    if kind == "udpup":
        s = udp_socket(host)
        due = time.monotonic()
        while time.monotonic() < end:
            s.sendto(b"U" + bytes(1199), (host, PORT))
            due += 1200 / float(extra)
            time.sleep(max(0, due - time.monotonic()))
        time.sleep(0.7)
        for _ in range(5):
            s.sendto(b"R", (host, PORT))
            try:
                return json.loads(s.recv(1000))
            except TimeoutError:
                pass
        return [0, 0]
    if kind == "echo":  # integrity through half-close
        payload = os.urandom(int(extra))
        with connect(host) as s:
            s.settimeout(30)
            threading.Thread(target=lambda: (s.sendall(b"E" + payload),
                                             s.shutdown(socket.SHUT_WR))).start()
            received = bytearray()
            while chunk := s.recv(1 << 18):
                received += chunk
        return bytes(received) == payload
    if kind == "many":  # many short connections at once
        def one(i):
            data = os.urandom(20_000)
            with connect(host, timeout=20) as s:
                s.sendall(b"E" + data)
                s.shutdown(socket.SHUT_WR)
                received = b""
                while chunk := s.recv(65536):
                    received += chunk
            return received == data
        with concurrent.futures.ThreadPoolExecutor(50) as pool:
            return sum(pool.map(one, range(int(extra))))
    if kind == "try":  # how a connection attempt ends, and how fast
        start = time.monotonic()
        try:
            connect(host, int(extra or PORT)).close()
            result = "connected"
        except OSError as error:
            result = type(error).__name__
        return [result, time.monotonic() - start]
    if kind == "udptry":
        s = udp_socket(host)
        s.connect((host, int(extra or PORT)))
        for _ in range(3):  # any single packet can be lost
            try:
                s.send(b"ping")
                return ["reply" if s.recv(100) == b"ping" else "wrong", 0]
            except TimeoutError:
                pass
            except OSError as error:
                return [type(error).__name__, 0]
        return ["TimeoutError", 0]
    if kind == "latency":  # round trips while something else is busy
        times = []
        s = udp_socket(host)
        port = int(extra or PORT)
        while time.monotonic() < end:
            start = time.monotonic()
            try:
                s.sendto(b"ping", (host, port))
                s.recv(100)
                times.append(time.monotonic() - start)
            except TimeoutError:
                times.append(2)
            time.sleep(0.05)
        times.sort()
        return [times[len(times) // 2], times[int(len(times) * 0.95)]]
    raise ValueError(kind)


# --- The test bench -----------------------------------------------------------------------------

def sh(command):
    subprocess.run(command, shell=True, check=True, capture_output=True)


class World:
    def __init__(self, options, index, mtu=None):
        self.options, self.index = options, index
        self.phone, self.server = f"slp{index}", f"sls{index}"
        self.veth = f"slv{index}"
        self.v4, self.v6 = f"198.51.{100 + index}.2", f"2001:db8:{index:x}::2"
        self.hosts = [self.v4] + ([self.v6] if HAS_IPV6 else [])
        self.gateway4 = f"198.51.{100 + index}.1"
        self.mtu = mtu or options.mtu
        self.children = []
        self.engine = None

    def open(self):
        options, index = self.options, self.index
        self.cleanup()
        delay = options.delay / 2
        netem = f"netem delay {delay}ms loss {options.loss}% limit 100000"
        shape = options.delay or options.loss
        ns = f"ip -n {self.server}"
        sh(f"""set -e
            ip netns add {self.phone}; ip netns add {self.server}
            ip link add {self.veth} type veth peer name eth0 netns {self.server}
            ip addr add {self.gateway4}/24 dev {self.veth}
            {f"ip addr add 2001:db8:{index:x}::1/64 dev {self.veth} nodad" if HAS_IPV6 else ""}
            ip link set {self.veth} up
            {ns} addr add {self.v4}/24 dev eth0
            {f"{ns} addr add {self.v6}/64 dev eth0 nodad" if HAS_IPV6 else ""}
            {ns} link set eth0 up; {ns} link set lo up
            {f"tc qdisc add dev {self.veth} root {netem}" if shape else ""}
            {f"tc -n {self.server} qdisc add dev eth0 root {netem}" if shape else ""}
            """)
        self.server_process = self.spawn(["ip", "netns", "exec", self.server, sys.executable,
                                          __file__, "--server"])
        holder = self.spawn(["ip", "netns", "exec", self.phone, "sh", "-c",
                             "echo ready; exec sleep 100000"])
        self.engine = self.spawn(
            [os.path.join(options.build, "tunnel_host"), str(holder.pid), "tun0",
             str(self.mtu), self.v4])
        self.configure_tunnel("tun0", self.mtu)

    def configure_tunnel(self, name, mtu):
        ns = f"ip -n {self.phone}"
        v6 = f"""
            {ns} addr replace fd00:5bee::1/64 dev {name} nodad
            {ns} -6 route replace default dev {name}"""
        sh(f"""set -e
            {ns} link set lo up
            {ns} addr replace 10.111.222.1/24 dev {name}
            {ns} link set {name} mtu {mtu} up
            {ns} route replace default dev {name}
            {v6 if HAS_IPV6 else ""}""")

    def spawn(self, command):
        p = subprocess.Popen(command, stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True)
        self.children.append(p)
        line = p.stdout.readline().strip()
        if line != "ready":
            raise RuntimeError(f"{command} did not start")
        return p

    def command(self, line):
        self.engine.stdin.write(line + "\n")
        self.engine.stdin.flush()
        reply = self.engine.stdout.readline().split()
        assert reply and reply[0] == "ok", f"engine answered {reply}"
        stats = dict(item.split("=") for item in reply[1:4])
        stats = {k: int(v) for k, v in stats.items()}
        stats["apps"] = {int(p[0]): tuple(map(int, p[1:]))
                         for p in (item.split(":") for item in reply[4:])}
        return stats

    def start(self, kind, uid=APP_A, host=None, seconds=None, extra=""):
        seconds = seconds or self.options.seconds
        return subprocess.Popen(
            ["ip", "netns", "exec", self.phone, "setpriv", f"--reuid={uid}", "--clear-groups",
             sys.executable, self.options.script, "--client", kind, host or self.v4, str(seconds),
             str(extra)], stdout=subprocess.PIPE, text=True)

    @staticmethod
    def result(process):
        out, _ = process.communicate(timeout=180)
        assert process.returncode == 0, "client failed"
        return json.loads(out)

    def run(self, *args, **kwargs):
        return self.result(self.start(*args, **kwargs))

    def run_direct(self, kind, seconds):
        """The same transfer over the same network, but without the tunnel and the engine."""
        out = subprocess.run([sys.executable, self.options.script, "--client", kind, self.v4,
                              str(seconds), ""], capture_output=True, text=True, check=True)
        return json.loads(out.stdout)

    def ping(self, host):
        return subprocess.run(["ip", "netns", "exec", self.phone, "ping", "-c", "3", "-i", "0.2",
                               "-W", "2", host], capture_output=True).returncode == 0

    def cleanup(self):
        for name in (self.phone, self.server):
            subprocess.run(["ip", "netns", "del", name], capture_output=True)
        subprocess.run(["ip", "link", "del", self.veth], capture_output=True)

    def close(self):
        code = None
        if self.engine:
            try:
                self.engine.stdin.write("quit\n")
                self.engine.stdin.flush()
                code = self.engine.wait(10)
            except (OSError, subprocess.TimeoutExpired):
                pass
        for child in self.children:
            child.kill()
            child.wait()
        self.cleanup()
        return code


ROWS = []


def check_rate(label, measured, limit, tolerance):
    error = (measured - limit) / limit * 100
    ROWS.append((label, limit / KB, measured / KB, error, tolerance * 100))
    assert abs(error) <= tolerance * 100, (
        f"{label}: {measured / KB:.1f} KB/s, limit {limit / KB:.0f} KB/s ({error:+.1f}%)")


# --- Scenarios ----------------------------------------------------------------------------------

def tcp_limits(w, limit):
    """One connection each way, then four sharing the limit."""
    w.command(f"rules {limit} {limit}")
    # A 64 KB burst can sit in socket buffers, so slow limits get a little more tolerance.
    tolerance = 0.05
    down, up = w.start("down"), w.start("up")  # both directions at once: they are independent
    check_rate("TCP download", w.result(down)[0], limit, tolerance)
    check_rate("TCP upload", w.result(up)[0], limit, tolerance)
    clients = [w.start("down") for _ in range(4)]
    check_rate("TCP download, 4 connections", sum(w.result(c)[0] for c in clients), limit,
               tolerance)


def tcp_64(w): tcp_limits(w, 64 * KB)
def tcp_128(w): tcp_limits(w, 128 * KB)
def tcp_512(w): tcp_limits(w, 512 * KB)
def tcp_1000(w): tcp_limits(w, 1000 * KB)
def tcp_5000(w): tcp_limits(w, 5000 * KB)


def ipv6(w):
    w.command(f"rules {512 * KB} {256 * KB}")
    down, up = w.start("down", host=w.v6), w.start("up", host=w.v6)
    check_rate("TCP download, IPv6", w.result(down)[0], 512 * KB, 0.05)
    check_rate("TCP upload, IPv6", w.result(up)[0], 256 * KB, 0.05)
    check_rate("UDP download, IPv6", w.run("udpdown", host=w.v6, extra=900 * KB)[0], 512 * KB, 0.1)


def udp_limits(w):
    """The sender ignores loss and offers 1.5 times the limit, which is the worst case."""
    for limit in (128 * KB, 1000 * KB):
        w.command(f"rules {limit} {limit}")
        down = w.start("udpdown", extra=limit * 3 // 2)
        up = w.start("udpup", extra=limit * 3 // 2)
        check_rate("UDP download", w.result(down)[0], limit, 0.1)
        check_rate("UDP upload", w.result(up)[0], limit, 0.1)
    assert w.command("stats")["dropped"] > 0


def per_app_limits(w):
    """Limited apps get their limit even while a busy app fills the global limit."""
    w.command(f"rules {1024 * KB} 0 {APP_A}:{256 * KB}:0 {APP_B}:{64 * KB}:0")
    a, b = w.start("down", APP_A), w.start("down", APP_B)
    c = [w.start("down", APP_C) for _ in range(6)]
    check_rate("App A, limited, busy network", w.result(a)[0], 256 * KB, 0.05)
    check_rate("App B, limited, busy network", w.result(b)[0], 64 * KB, 0.05)
    check_rate("App C, takes the rest", sum(w.result(p)[0] for p in c), 704 * KB, 0.05)


def app_limit_without_global(w):
    w.command(f"rules 0 0 {APP_A}:{200 * KB}:{100 * KB}")
    down, up = w.start("down", APP_A), w.start("up", APP_A)
    others = [w.start("down", APP_B, seconds=3) for _ in range(8)]
    free = sum(w.result(p)[0] for p in others)
    check_rate("App limit only, download", w.result(down)[0], 200 * KB, 0.05)
    check_rate("App limit only, upload", w.result(up)[0], 100 * KB, 0.05)
    # Five times the limited app at least. On a lossy network one connection gets only about 600 KB/s
    # with or without speed-breaker, which is why the other app uses several.
    enough = 1000 * KB if w.options.loss or w.options.delay else 5000 * KB
    assert free > enough, f"unlimited app got only {free / KB:.0f} KB/s"


def app_limit_above_global(w):
    w.command(f"rules {200 * KB} 0 {APP_A}:{900 * KB}:0")
    check_rate("App limit above global", w.run("down", APP_A)[0], 200 * KB, 0.05)


def blocking(w):
    w.command(f"rules 0 0 {APP_A}:block")
    for host in w.hosts:
        result, seconds = w.run("try", APP_A, host)
        assert result == "ConnectionRefusedError" and seconds < 1, (host, result, seconds)
        assert w.run("udptry", APP_A, host)[0] == "ConnectionRefusedError"
        assert w.run("try", APP_B, host)[0] == "connected"
        assert w.run("udptry", APP_B, host)[0] == "reply"
    # Blocked name lookups too, while other apps can still look names up.
    assert w.run("udptry", APP_A, "10.111.222.2", extra=53)[0] == "ConnectionRefusedError"
    assert w.run("udptry", APP_B, "10.111.222.2", extra=53)[0] == "reply"
    stats = w.command("stats")
    assert stats["apps"][APP_A][:2] == (0, 0), "a blocked app moved data"
    assert stats["apps"][APP_A][2] > 0
    w.command("rules 0 0")
    assert w.run("try", APP_A)[0] == "connected"


def blocking_ends_open_connections(w):
    w.command("rules 0 0")
    running = w.start("down", APP_A, seconds=30)
    other = w.start("down", APP_B, seconds=4)
    time.sleep(2)
    w.command(f"rules 0 0 {APP_A}:block")
    before = w.command("stats")["apps"][APP_A][0]
    started = time.monotonic()
    running.communicate(timeout=10)
    assert running.returncode != 0 and time.monotonic() - started < 3
    assert w.command("stats")["apps"][APP_A][0] == before
    assert w.result(other)[1] > 0


def changes_while_running(w):
    w.command(f"rules {2000 * KB} 0")
    download = w.start("down", seconds=13)
    time.sleep(2.5)

    def measure(label, limit):
        time.sleep(0.5)
        first, start = w.command("stats")["apps"][APP_A][0], time.monotonic()
        time.sleep(3)
        speed = (w.command("stats")["apps"][APP_A][0] - first) / (time.monotonic() - start)
        check_rate(label, speed, limit, 0.05)

    w.command(f"rules {100 * KB} 0")
    measure("Lowered during a download", 100 * KB)
    w.command(f"rules {1000 * KB} 0")
    measure("Raised during a download", 1000 * KB)
    w.command("rules 0 0")
    total = w.result(download)[1]
    # The limited phases add up to about 9 MB, and staying at the last limit would give 12.5 MB.
    assert total > 15_000 * KB, f"stayed slow after the limit was removed: {total}"


def dns(w):
    """DNS goes to the real server through the virtual address, and doesn't wait in the queue."""
    w.command(f"rules {64 * KB} {64 * KB}")
    busy = [w.start("down", APP_B) for _ in range(3)]
    time.sleep(1)
    median, p95 = w.run("latency", APP_A, "10.111.222.2", seconds=3, extra=53)
    for b in busy:
        w.result(b)
    added = median * 1000 - w.options.delay
    ROWS.append(("DNS while saturated, added ms", 0, added, 0, 0))
    assert added < 10, f"DNS took {median * 1000:.1f} ms, p95 {p95 * 1000:.1f} ms"


def latency_of_other_apps(w):
    w.command(f"rules 0 0 {APP_A}:{128 * KB}:0")
    busy = [w.start("down", APP_A) for _ in range(3)]
    time.sleep(1)
    median, p95 = w.run("latency", APP_B, seconds=3)
    for b in busy:
        w.result(b)
    added = p95 * 1000 - w.options.delay
    ROWS.append(("Other app while one is limited, added ms (95th percentile)", 0, added, 0, 0))
    assert added < 20 or w.options.loss, f"other apps waited {added:.1f} ms"


def integrity(w):
    w.command("rules 0 0")
    for host in w.hosts:
        assert w.run("echo", host=host, extra=5_000_000)
    w.command(f"rules {1000 * KB} {1000 * KB}")
    assert w.run("echo", extra=1_500_000)


def many_connections(w):
    w.command("rules 0 0")
    assert w.run("many", extra=300) == 300
    time.sleep(1)
    assert w.command("stats")["tcp"] == 0, "flows leaked"


def failures_are_truthful(w):
    w.command("rules 0 0")
    result, seconds = w.run("try", extra=9)  # nothing listens there
    assert result == "ConnectionRefusedError" and seconds < 2, (result, seconds)


def ping(w):
    # Android lets every app open ping sockets. Many Linux distributions don't.
    setting = "/proc/sys/net/ipv4/ping_group_range"
    with open(setting) as f:
        original = f.read()
    try:
        with open(setting, "w") as f:
            f.write("0 2147483647")
        w.command("rules 0 0")
        assert all(w.ping(host) for host in w.hosts)
    finally:
        with open(setting, "w") as f:
            f.write(original)


def network_change(w):
    w.command("rules 0 0")
    running = w.start("down", seconds=30)
    time.sleep(1.5)
    w.command("network")
    running.communicate(timeout=10)
    assert running.returncode != 0, "the old connection should have been reset"
    assert w.run("try")[0] == "connected"


def new_tunnel_keeps_connections(w):
    w.command(f"rules {500 * KB} 0")
    running = w.start("down", seconds=7)
    time.sleep(2)
    w.command("open tun1")
    w.configure_tunnel("tun1", w.options.mtu)
    w.command("swap")
    check_rate("Across a tunnel change", w.result(running)[0], 500 * KB, 0.1)


def unlimited_throughput(w):
    """Runs alone. A figure for this computer, not a prediction for phones."""
    w.command("rules 0 0")
    for kind in ("down", "up"):
        cpu = lambda: sum(map(int, open(f"/proc/{w.engine.pid}/stat").read().split()[13:15]))
        direct = w.run_direct(kind, 5)[0] * 8 / 1e6
        before = cpu()
        process = w.start(kind, seconds=5)
        time.sleep(4)
        sockets = subprocess.run(["ip", "netns", "exec", w.server, "ss", "-tinH"],
                                 capture_output=True, text=True).stdout
        speed = w.result(process)[0] * 8 / 1e6
        load = (cpu() - before) / os.sysconf("SC_CLK_TCK") / 5 * 100
        ROWS.append((f"Unlimited {kind}load, Mbit/s (engine CPU {load:.0f}%)", 0, speed, 0, 0))
        ROWS.append((f"The same {kind}load without speed-breaker, Mbit/s", 0, direct, 0, 0))
        # What a single connection reaches on a lossy network is up to chance and to TCP itself.
        if not w.options.sanitized and not w.options.loss:
            # The server's own view tells which side held the transfer back.
            assert speed > min(200, direct * 0.6), \
                f"{kind}: {speed:.0f} of {direct:.0f} Mbit/s\n{sockets}"


PARALLEL = [tcp_64, tcp_128, tcp_512, tcp_1000, tcp_5000, ipv6, udp_limits, per_app_limits,
            app_limit_without_global, app_limit_above_global, blocking,
            blocking_ends_open_connections, changes_while_running, dns, latency_of_other_apps,
            integrity, many_connections, failures_are_truthful, ping, network_change,
            new_tunnel_keeps_connections]
ALONE = [unlimited_throughput]
if not HAS_IPV6:
    PARALLEL.remove(ipv6)


def run_scenario(options, scenario, index):
    error = None
    world = World(options, index)
    try:
        world.open()
        scenario(world)
    except Exception as e:  # report every scenario, not only the first failure
        error = f"{type(e).__name__}: {e}"
    code = world.close()
    if code != 0:
        error = f"{error or ''} engine exit code {code}".strip()
    print(f"{'FAIL' if error else 'ok  '} {scenario.__name__} {error or ''}", flush=True)
    return error is None


def write_report(options, path):
    with open(path, "w") as f:
        f.write(f"Engine on Linux {platform.release()} ({platform.machine()}), MTU {options.mtu}, "
                f"{options.seconds} s per run with the first second left out, "
                f"{options.delay} ms round trip, {options.loss}% loss each way.\n\n")
        f.write("| Scenario | Limit KB/s | Measured KB/s | Error |\n|---|---|---|---|\n")
        for label, limit, measured, error, _ in sorted(r for r in ROWS if r[1]):
            f.write(f"| {label} | {limit:.0f} | {measured:.1f} | {error:+.1f}% |\n")
        f.write("\n| Other measurement | Value |\n|---|---|\n")
        for label, _, value, _, _ in (r for r in ROWS if not r[1]):
            f.write(f"| {label} | {value:.1f} |\n")


def main():
    if sys.argv[1] == "--server":
        return server()
    if sys.argv[1] == "--client":
        kind, host, seconds, extra = sys.argv[2:6]
        print(json.dumps(client(kind, host, float(seconds), extra)))
        return None
    parser = argparse.ArgumentParser()
    parser.add_argument("build")
    parser.add_argument("names", nargs="*")
    parser.add_argument("--seconds", type=int, default=8)
    parser.add_argument("--mtu", type=int, default=1500)
    parser.add_argument("--delay", type=float, default=0, help="round-trip time in ms")
    parser.add_argument("--loss", type=float, default=0, help="percent, each way")
    parser.add_argument("--jobs", type=int, default=4)
    parser.add_argument("--report")
    parser.add_argument("--sanitized", action="store_true", help="don't expect full speed")
    options = parser.parse_args()
    if not HAS_IPV6:
        print("skip IPv6: this kernel doesn't have it")
    # The clients run as other users, who may not be able to read the source folder.
    with tempfile.NamedTemporaryFile(suffix=".py") as copy:
        with open(__file__, "rb") as f:
            copy.write(f.read())
        copy.flush()
        os.chmod(copy.name, 0o644)
        options.script = copy.name
        return run_all(options)


def run_all(options):
    wanted = lambda group: [s for s in group if not options.names or s.__name__ in options.names]
    with concurrent.futures.ThreadPoolExecutor(options.jobs) as pool:
        ok = list(pool.map(lambda pair: run_scenario(options, pair[1], pair[0]),
                           enumerate(wanted(PARALLEL))))
    ok += [run_scenario(options, s, 50) for s in wanted(ALONE)]
    if options.report:
        write_report(options, options.report)
    print(f"{sum(ok)} of {len(ok)} scenarios passed")
    return 0 if all(ok) else 1


if __name__ == "__main__":
    sys.exit(main())
