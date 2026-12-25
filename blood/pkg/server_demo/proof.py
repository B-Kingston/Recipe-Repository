#!/usr/bin/env python3
"""End-to-end proof for the Blood HTTP server spike (S2).

Runs the Blood demo binary in this container on loopback and prints measured answers for every
point in the brief. Uses no external packages. Run from the `blood/` directory with a raised
file-descriptor limit:

    ulimit -n 8192; python3 pkg/server_demo/proof.py
"""
import concurrent.futures
import os
import re
import resource
import signal
import socket
import subprocess
import sys
import time

BIN = "./pkg/server_demo/demo"
HOST = "127.0.0.1"
# The demo's one session.
ANN = "Cookie: recipe_session=ann-token"


def rss_kb(pid):
    with open(f"/proc/{pid}/status") as f:
        for line in f:
            if line.startswith("VmRSS:"):
                return int(line.split()[1])
    return 0


def fd_count(pid):
    return len(os.listdir(f"/proc/{pid}/fd"))


class Server:
    def __init__(self, port, *args):
        self.port = port
        self.args = list(args)
        self.p = subprocess.Popen(
            [BIN, "--port", str(port), *self.args],
            stdout=subprocess.DEVNULL,
            stderr=subprocess.PIPE,
            text=True,
        )
        self.startline = self.p.stderr.readline().strip()

    def wait_ready(self, timeout=5.0):
        deadline = time.time() + timeout
        while time.time() < deadline:
            if self.p.poll() is not None:
                return False
            try:
                st, h, b = req(self.port, "GET /healthz", read_timeout=0.4)
                if st == 200:
                    return True
            except OSError:
                pass
            time.sleep(0.02)
        return False

    def stats(self):
        st, h, b = req(self.port, "GET /stats", read_timeout=2.0)
        import json
        return json.loads(b)

    def stop(self, sig=signal.SIGTERM, timeout=15.0):
        if self.p.poll() is None:
            self.p.send_signal(sig)
        try:
            code = self.p.wait(timeout=timeout)
        except subprocess.TimeoutExpired:
            self.p.kill()
            code = self.p.wait()
        rest = self.p.stderr.read()
        return code, rest.strip()


def read_http_response(sock, read_timeout=2.0):
    sock.settimeout(read_timeout)
    buf = b""
    while b"\r\n\r\n" not in buf:
        chunk = sock.recv(65536)
        if not chunk:
            break
        buf += chunk
    if b"\r\n\r\n" not in buf:
        return None, [], buf, b""
    head, rest = buf.split(b"\r\n\r\n", 1)
    lines = head.decode("latin1").split("\r\n")
    status = int(lines[0].split()[1])
    headers = {}
    for line in lines[1:]:
        if ":" in line:
            k, v = line.split(":", 1)
            headers.setdefault(k.strip().lower(), []).append(v.strip())
    cl = None
    if "content-length" in headers:
        cl = int(headers["content-length"][0])
    if "transfer-encoding" in headers and "chunked" in headers["transfer-encoding"][0].lower():
        # read until terminating chunk
        while b"\r\n0\r\n" not in rest and b"\r\n0\r\n\r\n" not in rest:
            chunk = sock.recv(65536)
            if not chunk:
                break
            rest += chunk
        return status, headers, rest, b""
    if cl is not None:
        while len(rest) < cl:
            chunk = sock.recv(65536)
            if not chunk:
                break
            rest += chunk
        return status, headers, rest[:cl], rest[cl:]
    # no length: read to EOF
    while True:
        try:
            chunk = sock.recv(65536)
        except socket.timeout:
            break
        if not chunk:
            break
        rest += chunk
    return status, headers, rest, b""


def req(port, line, headers=None, body=b"", read_timeout=2.0, follow=True):
    if isinstance(body, str):
        body = body.encode()
    hdrs = list(headers or [])
    if not any(h.lower().startswith("host:") for h in hdrs):
        hdrs.insert(0, f"Host: {HOST}:{port}")
    if not any(h.lower().startswith("connection:") for h in hdrs):
        hdrs.append("Connection: close")
    if body and not any(h.lower().startswith(("content-length:", "transfer-encoding:")) for h in hdrs):
        hdrs.append(f"Content-Length: {len(body)}")
    raw = f"{line} HTTP/1.1\r\n" + "".join(h + "\r\n" for h in hdrs) + "\r\n"
    s = socket.create_connection((HOST, port), timeout=5.0)
    s.settimeout(read_timeout)
    s.sendall(raw.encode() + body)
    if not follow:
        time.sleep(0.05)
        return s, raw
    status, hs, b, _ = read_http_response(s, read_timeout)
    s.close()
    return status, hs, b


def hget(h, name, default=""):
    v = h.get(name.lower())
    return v[0] if v else default


def header_values(h, name):
    return h.get(name.lower(), [])


def show(label, value):
    print(f"  {label}: {value}")


def check(ok, label, detail=""):
    print(f"[{'PASS' if ok else 'FAIL'}] {label}" + (f" -- {detail}" if detail else ""))
    return ok


def main():
    if sys.argv[1:]:
        port = int(sys.argv[1])
    else:
        port = 18100
    results = []

    print("== Point 1/2/6: worker pool, limits, stateful pool, background loops ==")
    srv = Server(port, "--workers", "32", "--max-inflight", "64", "--pool-max", "4")
    assert srv.wait_ready(), "server did not start"
    results.append(check("workers=32" in srv.startline and "max_workers=190" in srv.startline, "startup limits", srv.startline))
    print("  startup:", srv.startline)

    # 20 handlers sleeping 5 s must not delay a fast worker handler.
    with concurrent.futures.ThreadPoolExecutor(max_workers=32) as ex:
        futures = [ex.submit(req, port, "GET /sleep?ms=5000", read_timeout=8.0) for _ in range(20)]
        time.sleep(0.35)
        t0 = time.time()
        st_fast, _, b_fast = req(port, "GET /fast", read_timeout=2.0)
        fast_ms = (time.time() - t0) * 1000.0
        t0 = time.time()
        st_sync, _, b_sync = req(port, "GET /healthz", read_timeout=2.0)
        sync_ms = (time.time() - t0) * 1000.0
        sleeps = [f.result() for f in futures]
    print(f"  20x /sleep 5s: slow statuses={[x[0] for x in sleeps]}, fast worker={st_fast} in {fast_ms:.1f} ms, reactor /healthz={st_sync} in {sync_ms:.1f} ms")
    results.append(check(all(x[0] == 200 for x in sleeps) and st_fast == 200 and fast_ms < 500.0, "20 sleeping handlers do not delay /fast", f"fast_ms={fast_ms:.1f}"))

    # Stand-in pooled DB service: 8 concurrent 200 ms bumps with pool size 4 => ~2 batches.
    def bump(i):
        return req(port, f"GET /kv/bump?key=pool&ms=200", read_timeout=4.0)
    t0 = time.time()
    with concurrent.futures.ThreadPoolExecutor(max_workers=8) as ex:
        vals = list(ex.map(bump, range(8)))
    pool_ms = (time.time() - t0) * 1000.0
    vals_ok = all(v[0] == 200 for v in vals)
    nums = sorted(int(v[2].decode().strip().split("=")[1]) for v in vals if v[0] == 200)
    print(f"  8 concurrent /kv/bump 200ms with pool-max=4: elapsed={pool_ms:.1f} ms, statuses_ok={vals_ok}, values={nums}")
    results.append(check(vals_ok and 350.0 <= pool_ms <= 650.0 and nums == list(range(1, 9)), "pooled stand-in service bounds concurrency and shares state", f"elapsed={pool_ms:.1f} ms"))
    stats = srv.stats()
    print(f"  /stats: {stats}")
    results.append(check(stats["kv_max"] == 4 and stats["kv_acquired"] >= 8, "stats reports pool/state", str(stats)))

    # Handler-started job outlives the request; background loops tick.
    before = srv.stats()
    t0 = time.time()
    st_job, _, b_job = req(port, "GET /job/start", read_timeout=2.0)
    job_req_ms = (time.time() - t0) * 1000.0
    time.sleep(1.3)
    after = srv.stats()
    print(f"  /job/start returned {st_job} in {job_req_ms:.1f} ms; ticks {before['ticks']}->{after['ticks']} prunes {before['prunes']}->{after['prunes']} jobs_done {before['jobs_done']}->{after['jobs_done']}")
    results.append(check(st_job == 200 and job_req_ms < 200.0 and after["jobs_done"] == before["jobs_done"] + 1 and after["ticks"] > before["ticks"] and after["prunes"] > before["prunes"], "handler-started job and background loops", f"req={job_req_ms:.1f} ms"))

    # Graceful stop while a 2 s request is in flight.
    print("== Point 6: graceful SIGTERM drain with in-flight request ==")
    with concurrent.futures.ThreadPoolExecutor(max_workers=2) as ex:
        slow_f = ex.submit(req, port, "GET /sleep?ms=2000", read_timeout=6.0)
        time.sleep(0.25)
        t_sig = time.time()
        srv.p.send_signal(signal.SIGTERM)
        st_slow, _, b_slow = slow_f.result()
        code, rest = srv.stop()
        drain_s = time.time() - t_sig
    print(f"  SIGTERM during /sleep?ms=2000: in-flight status={st_slow} body={b_slow!r}; process exit={code} after {drain_s:.2f} s")
    results.append(check(st_slow == 200 and b_slow == b"slept 2000 ms\n" and code == 0 and drain_s < 4.0, "in-flight request finishes during graceful SIGTERM drain", f"drain={drain_s:.2f} s"))

    # Worker limit rejection.
    bad = Server(port + 1, "--workers", "100000")
    ready = bad.wait_ready(timeout=1.0)
    code_bad = bad.p.wait(timeout=5.0)
    err_bad = (bad.startline + "\n" + bad.p.stderr.read()).strip()
    results.append(check(code_bad == 2 and "exceeds this host's limit" in err_bad, "workers above max_workers rejected", f"exit={code_bad} msg={err_bad}"))
    print("  workers above limit:", code_bad, err_bad)

    # Queue/limit behavior: 4 workers, max_inflight=4, 20 slow requests -> 4 run, 16 fast 503.
    srv_l = Server(port + 2, "--workers", "4", "--max-inflight", "4")
    assert srv_l.wait_ready()
    with concurrent.futures.ThreadPoolExecutor(max_workers=24) as ex:
        futs = [ex.submit(req, port + 2, "GET /sleep?ms=1500", read_timeout=4.0) for _ in range(20)]
        time.sleep(0.25)
        t0 = time.time()
        st_shed, hs_shed, b_shed = req(port + 2, "GET /fast", read_timeout=2.0)
        shed_ms = (time.time() - t0) * 1000.0
        outs = [f.result() for f in futs]
    codes = [o[0] for o in outs]
    print(f"  workers=4 max_inflight=4: statuses={sorted(codes)}, /fast at cap => {st_shed} {hget(hs_shed,'retry-after')} in {shed_ms:.1f} ms body={b_shed!r}")
    results.append(check(codes.count(200) == 4 and codes.count(503) == 16 and st_shed == 503 and hget(hs_shed, "retry-after") == "1", "max_in_flight sheds 503 immediately with Retry-After", f"200={codes.count(200)} 503={codes.count(503)}"))
    # contrast: 4 workers, 20 slow requests delay /fast
    srv_l2 = Server(port + 3, "--workers", "4", "--max-inflight", "64")
    assert srv_l2.wait_ready()
    with concurrent.futures.ThreadPoolExecutor(max_workers=32) as ex:
        futs = [ex.submit(req, port + 3, "GET /sleep?ms=300", read_timeout=5.0) for _ in range(20)]
        time.sleep(0.25)
        t0 = time.time()
        st_delayed, _, _ = req(port + 3, "GET /fast", read_timeout=5.0)
        delayed_ms = (time.time() - t0) * 1000.0
        _ = [f.result() for f in futs]
    print(f"  contrast workers=4 max_inflight=64: /fast delayed {delayed_ms:.1f} ms (status {st_delayed})")
    results.append(check(delayed_ms > 500.0, "undersized pool delays fast worker handlers", f"delayed={delayed_ms:.1f} ms"))
    srv_l.stop()
    srv_l2.stop()

    print("== Point 3: SSE 200 idle streams on 2 workers, disconnect, keepalive, events ==")
    srv_s = Server(port + 4, "--workers", "2", "--max-inflight", "4")
    assert srv_s.wait_ready()
    sse_socks = []
    t0 = time.time()
    for i in range(200):
        s = socket.create_connection((HOST, port + 4), timeout=5.0)
        s.sendall(f"GET /events?topic=idle&hb=0 HTTP/1.1\r\nHost: {HOST}:{port + 4}\r\n\r\n".encode())
        head = b""
        s.settimeout(3.0)
        while b"\r\n\r\n" not in head:
            chunk = s.recv(4096)
            if not chunk:
                break
            head += chunk
        if b"200 OK" not in head.split(b"\r\n", 1)[0]:
            print("  SSE open failed:", head[:120])
            break
        # preserve any bytes after the head by wrapping? heartbeat disabled, so none expected
        sse_socks.append(s)
    open_s = time.time() - t0
    time.sleep(0.2)
    st_s = srv_s.stats()
    # workers still free?
    t0 = time.time()
    st_fast2, _, _ = req(port + 4, "GET /fast", read_timeout=2.0)
    fast2_ms = (time.time() - t0) * 1000.0
    print(f"  opened {len(sse_socks)} idle SSE streams on workers=2/max_inflight=4 in {open_s:.2f} s; sse_idle={st_s['sse_idle']}; /fast={st_fast2} in {fast2_ms:.1f} ms")
    results.append(check(len(sse_socks) == 200 and st_s["sse_idle"] == 200 and st_fast2 == 200 and fast2_ms < 300.0, "200 idle SSE streams use no workers", f"idle={st_s['sse_idle']} fast={fast2_ms:.1f} ms"))

    # Keepalive comment bytes.
    s = socket.create_connection((HOST, port + 4), timeout=5.0)
    s.sendall(f"GET /events?topic=idle&hb=500 HTTP/1.1\r\nHost: {HOST}:{port + 4}\r\n\r\n".encode())
    s.settimeout(0.6)
    buf = b""
    t0 = time.time()
    while time.time() - t0 < 1.25:
        try:
            chunk = s.recv(4096)
            if not chunk:
                break
            buf += chunk
        except socket.timeout:
            pass
    s.close()
    print(f"  heartbeat bytes sample: {buf[:260]!r}")
    results.append(check(b": keepalive\n\n" in buf, "SSE heartbeat comment is ': keepalive' (axum default is ':')", repr(buf[:200])))

    # Live event delivery from background loop.
    s = socket.create_connection((HOST, port + 4), timeout=5.0)
    s.sendall(f"GET /events?topic=events&hb=15000 HTTP/1.1\r\nHost: {HOST}:{port + 4}\r\n\r\n".encode())
    s.settimeout(2.5)
    ev = b""
    t0 = time.time()
    while time.time() - t0 < 2.0 and b"data: tick " not in ev:
        try:
            chunk = s.recv(4096)
            if not chunk:
                break
            ev += chunk
        except socket.timeout:
            break
    s.close()
    results.append(check(b"data: tick " in ev, "background SSE event reaches subscriber", repr(ev[:160])))

    # Disconnect noticed: close one stream, poll stats.
    before = srv_s.stats()
    t_close = time.time()
    sse_socks[0].close()
    detected_ms = None
    while time.time() - t_close < 2.0:
        now = srv_s.stats()
        if now["sse_idle"] == before["sse_idle"] - 1:
            detected_ms = (time.time() - t_close) * 1000.0
            break
        time.sleep(0.02)
    after = srv_s.stats()
    print(f"  close one SSE: sse_idle {before['sse_idle']}->{after['sse_idle']}, detected in {detected_ms:.1f} ms")
    results.append(check(detected_ms is not None, "client disconnect noticed", f"in {detected_ms:.1f} ms" if detected_ms else ""))
    for s in sse_socks[1:]:
        s.close()
    time.sleep(0.3)
    after_all = srv_s.stats()
    results.append(check(after_all["sse_idle"] == 0, "all SSE disconnects unsubscribed", f"idle={after_all['sse_idle']}"))

    # Slowloris with short idle limit on another server.
    print("== Point 8: slowloris, header limits, 1000 keepalive, 200k requests ==")
    srv_slow = Server(port + 5, "--workers", "8", "--max-inflight", "32", "--idle-ms", "800")
    assert srv_slow.wait_ready()
    slow = socket.create_connection((HOST, port + 5), timeout=5.0)
    slow.sendall(b"GET /healthz HTTP/1.1\r\nHost: slow\r\n")
    t0 = time.time()
    st_h, _, _ = req(port + 5, "GET /healthz", read_timeout=2.0)
    fast_h_ms = (time.time() - t0) * 1000.0
    slow.settimeout(2.0)
    closed_ms = None
    try:
        while True:
            chunk = slow.recv(1024)
            if not chunk:
                closed_ms = (time.time() - t0) * 1000.0
                break
    except socket.timeout:
        pass
    slow.close()
    print(f"  slowloris half-header: /healthz still {st_h} in {fast_h_ms:.1f} ms; half-open closed after {closed_ms:.1f} ms (idle_ms=800)")
    results.append(check(st_h == 200 and fast_h_ms < 200.0 and closed_ms is not None and closed_ms < 2000.0, "slowloris does not block fast requests and is timed out", f"close={closed_ms:.1f} ms" if closed_ms else ""))
    srv_slow.stop()

    srv_h = Server(port + 6, "--workers", "8")
    assert srv_h.wait_ready()
    # req() adds Host and Connection to the field count.
    ask = lambda hs: req(port + 6, "GET /healthz", hs)[0]
    got = [ask([f"X-Big: {'a' * n}"]) for n in (9000, 32000, 33000)]
    counts = [ask([f"X-H{i}: v" for i in range(n)]) for n in (34, 98, 99)]
    print(f"  head of 9000/32000/33000 bytes => {got}; 36/100/101 fields => {counts}")
    results.append(check(got == [200, 200, 431] and counts == [200, 200, 431], "header limits: 32 KiB and 100 fields", f"{got} {counts}"))
    srv_h.stop()

    # 1000 idle keep-alive connections and 200k requests.
    srv_k = Server(port + 7, "--workers", "8", "--max-inflight", "64")
    assert srv_k.wait_ready()
    pid = srv_k.p.pid
    base_rss, base_fd = rss_kb(pid), fd_count(pid)
    keep_socks = []
    t0 = time.time()
    ok1000 = 0
    for i in range(1000):
        s = socket.create_connection((HOST, port + 7), timeout=5.0)
        s.settimeout(3.0)
        s.sendall(f"GET /healthz HTTP/1.1\r\nHost: {HOST}:{port + 7}\r\n\r\n".encode())
        status, hs, body, rest = read_http_response(s, 3.0)
        if status == 200 and body == b"ok" and not any(x.lower() == "close" for x in hs.get("connection", [])):
            ok1000 += 1
            keep_socks.append(s)
        else:
            s.close()
    open_s = time.time() - t0
    time.sleep(0.2)
    rss_1k, fd_1k = rss_kb(pid), fd_count(pid)
    st_still, _, _ = req(port + 7, "GET /healthz", read_timeout=2.0)
    print(f"  1000 idle keep-alive: ok={ok1000} in {open_s:.2f} s, /healthz while open={st_still}, fd {base_fd}->{fd_1k}, RSS {base_rss}->{rss_1k} KiB (+{rss_1k-base_rss} KiB)")
    results.append(check(ok1000 == 1000 and st_still == 200 and fd_1k >= base_fd + 999, "1000 idle keep-alive connections", f"fd={fd_1k} rss_delta={rss_1k-base_rss} KiB"))
    for s in keep_socks:
        s.close()
    time.sleep(0.5)
    rss_closed, fd_closed = rss_kb(pid), fd_count(pid)
    print(f"  after closing 1000: fd {fd_1k}->{fd_closed}, RSS {rss_1k}->{rss_closed} KiB")

    # 200,000 requests over 8 keep-alive connections.
    base_rss, base_fd = rss_kb(pid), fd_count(pid)
    before_stats = srv_k.stats()
    N_THREADS = 8
    PER = 200_000 // N_THREADS
    req_bytes = f"GET /healthz HTTP/1.1\r\nHost: {HOST}:{port + 7}\r\n\r\n".encode()

    def hammer(n):
        s = socket.create_connection((HOST, port + 7), timeout=5.0)
        s.settimeout(5.0)
        buf = b""
        ok = 0
        for _ in range(n):
            s.sendall(req_bytes)
            while b"\r\n\r\n" not in buf:
                buf += s.recv(65536)
            head, buf = buf.split(b"\r\n\r\n", 1)
            while len(buf) < 2:
                buf += s.recv(65536)
            if b"200 OK" in head.split(b"\r\n", 1)[0]:
                ok += 1
            buf = buf[2:]
        s.close()
        return ok

    t0 = time.time()
    with concurrent.futures.ThreadPoolExecutor(max_workers=N_THREADS) as ex:
        counts = list(ex.map(hammer, [PER] * N_THREADS))
    elapsed = time.time() - t0
    after_stats = srv_k.stats()
    rss_200k, fd_200k = rss_kb(pid), fd_count(pid)
    total_ok = sum(counts)
    print(f"  200k requests: ok={total_ok}/{PER*N_THREADS} in {elapsed:.2f} s = {total_ok/elapsed:.0f} req/s; requests counter {before_stats['requests']}->{after_stats['requests']} (+{after_stats['requests']-before_stats['requests']}); fd {base_fd}->{fd_200k}; RSS {base_rss}->{rss_200k} KiB (+{rss_200k-base_rss} KiB)")
    results.append(check(total_ok == PER * N_THREADS and fd_200k <= base_fd + 16 and (rss_200k - base_rss) < 20_000, "200,000 requests served without fd leak / large RSS growth", f"{total_ok/elapsed:.0f} req/s, rss_delta={rss_200k-base_rss} KiB"))
    code, rest = srv_k.stop()
    results.append(check(code == 0, "server exits cleanly after load", f"exit={code}"))

    print("== Point 7: stopping does not wait for a handler that never ends ==")
    srv_s = Server(port + 8, "--workers", "8")
    assert srv_s.wait_ready()
    stuck = socket.create_connection((HOST, port + 8), timeout=30.0)
    stuck.sendall(f"GET /sleep?ms=60000 HTTP/1.1\r\nHost: {HOST}:{port + 8}\r\nConnection: close\r\n\r\n".encode())
    time.sleep(0.3)
    t_stop = time.time()
    srv_s.p.send_signal(signal.SIGTERM)
    try:
        code_stop = srv_s.p.wait(timeout=30.0)
    except subprocess.TimeoutExpired:
        srv_s.p.kill()
        code_stop = "killed"
    stop_s = time.time() - t_stop
    stuck.close()
    results.append(check(code_stop == 0 and 7.0 < stop_s < 9.0, "SIGTERM with a 60 s handler: gone after 5 s of draining and 3 s of grace", f"exit={code_stop} after {stop_s:.2f} s"))

    print("== Point 7: one runtime trap in a handler ==")
    srv_t = Server(port + 8, "--workers", "8")
    assert srv_t.wait_ready()
    # an in-flight request when the trap fires
    inflight = socket.create_connection((HOST, port + 8), timeout=5.0)
    inflight.sendall(f"GET /sleep?ms=3000 HTTP/1.1\r\nHost: {HOST}:{port + 8}\r\nConnection: close\r\n\r\n".encode())
    time.sleep(0.25)
    trap = socket.create_connection((HOST, port + 8), timeout=5.0)
    t_trap = time.time()
    trap.sendall(f"GET /trap?d=0 HTTP/1.1\r\nHost: {HOST}:{port + 8}\r\nConnection: close\r\n\r\n".encode())
    trap.settimeout(3.0)
    trap_recv = b""
    try:
        while True:
            c = trap.recv(4096)
            if not c:
                break
            trap_recv += c
    except (socket.timeout, ConnectionResetError, OSError):
        pass
    trap_close_ms = (time.time() - t_trap) * 1000.0
    try:
        code_trap = srv_t.p.wait(timeout=5.0)
    except subprocess.TimeoutExpired:
        srv_t.p.kill()
        code_trap = srv_t.p.wait()
    trap_exit_ms = (time.time() - t_trap) * 1000.0
    err_trap = srv_t.p.stderr.read().strip()
    # in-flight socket should be dropped without a response
    inflight.settimeout(1.0)
    try:
        inflight_recv = inflight.recv(4096)
    except (socket.timeout, ConnectionResetError, OSError):
        inflight_recv = b"<closed>"
    inflight.close()
    trap.close()
    print(f"  /trap?d=0: trap connection closed after {trap_close_ms:.1f} ms with {trap_recv!r}; process exit={code_trap} after {trap_exit_ms:.1f} ms; in-flight other request got {inflight_recv!r}")
    print("  trap stderr tail:", " | ".join(err_trap.splitlines()[-3:]))
    results.append(check(code_trap != 0 and trap_recv == b"" and inflight_recv == b"", "handler trap kills whole process, drops trap and other requests", f"exit={code_trap}"))
    # restart time until a fresh process answers
    t_restart = time.time()
    srv_r = Server(port + 8, "--workers", "8")
    ready = srv_r.wait_ready(timeout=5.0)
    restart_ms = (time.time() - t_restart) * 1000.0
    print(f"  restarted process answered /healthz after {restart_ms:.1f} ms (ready={ready})")
    results.append(check(ready and restart_ms < 2000.0, "restarted process answers quickly", f"{restart_ms:.1f} ms"))
    srv_r.stop()

    print("== Point 4/5/9: bodies, peer, headers, cookies, routing, static, ETag ==")
    srv2 = Server(port + 9, "--workers", "8", "--max-inflight", "64")
    assert srv2.wait_ready()
    P = port + 9
    # bodies
    big = b"x" * (2 * 1024 * 1024 + 1)
    st, hs, b = req(P, "POST /echo", headers=[ANN], body=big, read_timeout=4.0)
    print(f"  POST /echo 2MiB+1 => {st} {hget(hs,'content-type')} {b!r}")
    results.append(check(st == 413 and b == b"Content Too Large\n", "default 2 MiB body limit rejects 2MiB+1", f"{st} {b!r}"))
    up = b"y" * (8 * 1024 * 1024)
    st, hs, b = req(P, "POST /upload", headers=[ANN], body=up, read_timeout=8.0)
    print(f"  POST /upload 8MiB => {st} {b!r}")
    results.append(check(st == 200 and b == b"upload len=8388608\n", "8 MiB route accepts 8 MiB", f"{st} {b!r}"))
    up2 = b"y" * (8 * 1024 * 1024 + 1)
    st, hs, b = req(P, "POST /upload", headers=[ANN], body=up2, read_timeout=8.0)
    print(f"  POST /upload 8MiB+1 => {st} {hget(hs,'content-type')} {b!r}")
    results.append(check(st == 413 and b == b"Content Too Large\n", "8 MiB route rejects 8MiB+1", f"{st} {b!r}"))
    st, hs, b = req(P, "POST /upload", headers=[ANN, "Transfer-Encoding: chunked"], body=b"5\r\nhello\r\n6\r\n world\r\n0\r\n\r\n", read_timeout=3.0)
    print(f"  chunked POST /upload => {st} {b!r}")
    results.append(check(st == 200 and b == b"upload len=11\n", "chunked upload dechunked and accepted", f"{st} {b!r}"))
    # Expect 100-continue raw
    s = socket.create_connection((HOST, P), timeout=5.0)
    s.settimeout(0.5)
    s.sendall(f"POST /echo HTTP/1.1\r\nHost: {HOST}:{P}\r\nContent-Length: 5\r\n{ANN}\r\nExpect: 100-continue\r\nConnection: close\r\n\r\n".encode())
    try:
        interim = s.recv(256)
    except socket.timeout:
        interim = b"<timeout>"
    s.close()
    print(f"  Expect: 100-continue interim => {interim!r}")
    results.append(check(interim == b"HTTP/1.1 100 Continue\r\n\r\n", "Expect: 100-continue gets interim 100", repr(interim)))
    # peer / headers / cookies
    st, hs, b = req(P, "GET /peer")
    print(f"  /peer => {b!r}")
    results.append(check(b == b"peer=127.0.0.1 client=127.0.0.1\n", "peer address available in handler", repr(b)))
    st, hs, b = req(P, "GET /headers", ["X-Test: one", "X-Test: two"])
    results.append(check(b == b"first=one\ncount=2\nall=one|two\n", "repeated request headers all preserved", repr(b)))
    st, hs, b = req(P, "GET /cookies", ["Cookie: c=1; c=2"])
    sc = header_values(hs, "set-cookie")
    print(f"  /cookies => {b!r}, Set-Cookie={sc}")
    results.append(check(b == b"c=1|2\n" and len(sc) == 2, "repeated cookies and several Set-Cookie headers", f"{b!r} {sc}"))
    for path, want in [("/hello/a%20b", b"hello a b\n"), ("/hello/%E2%9C%93", "hello ✓\n".encode()), ("/hello/a%2Fb", b"hello a/b\n")]:
        st, hs, b = req(P, f"GET {path}")
        results.append(check(st == 200 and b == want, f"path parameter {path} decoded", repr(b)))
    st, hs, b = req(P, "GET /hello/x/")
    results.append(check(st == 404 and b == b"", "trailing slash is 404 empty like axum", f"{st} {b!r}"))
    st, hs, b = req(P, "PUT /hello/x")
    print(f"  PUT /hello/x => {st} Allow={hget(hs,'allow')!r} body={b!r}")
    results.append(check(st == 405 and hget(hs, "allow") == "GET,HEAD" and b == b"", "405 with axum-style Allow and empty body", f"{st} {hget(hs,'allow')!r}"))
    st, hs, b = req(P, "HEAD /hello/x")
    results.append(check(st == 200 and hget(hs, "content-length") == "8" and b == b"", "HEAD keeps Content-Length and omits body", f"{st} cl={hget(hs,'content-length')}"))
    # same-origin / htmx / v1
    st, hs, b = req(P, "POST /mw/post", ["Origin: http://evil.test"], body=b"")
    print(f"  cross-origin POST /mw/post => {st} {b!r}")
    results.append(check(st == 403, "same-origin middleware refuses cross-origin POST", str(st)))
    st, hs, b = req(P, "POST /mw/post", [f"Origin: http://{HOST}:{P}"], body=b"")
    results.append(check(st == 200 and b == b"posted\n", "same-origin POST allowed", f"{st}"))
    st, hs, b = req(P, "POST /v1/echo", ["Origin: http://evil.test"], body=b"abc")
    results.append(check(st == 200 and b == b"v1 len=3\n", "/v1 outside web middleware (cross-origin allowed)", f"{st} {b!r}"))
    st, hs, b = req(P, "POST /htmx-post", ["HX-Request: true", "Cookie: recipe_flash=saved"], body=b"")
    sc = header_values(hs, "set-cookie")
    results.append(check(st == 200 and hget(hs, "hx-push-url") == "false" and any(x.startswith("recipe_flash=;") for x in sc), "htmx layer clears flash and sets hx-push-url", f"sc={sc}"))
    st, hs, b = req(P, "POST /htmx-error", ["HX-Request: true"], body=b"")
    results.append(check(st == 500 and hget(hs, "hx-retarget") == ".app-shell" and hget(hs, "hx-reswap") == "outerHTML show:top" and hget(hs, "hx-push-url") == "false", "htmx error headers applied", f"{st} {hget(hs,'hx-retarget')}"))
    # etag / image / not_modified
    st, hs, b = req(P, "GET /etag", ['If-None-Match: "abc123"'])
    results.append(check(st == 304 and hget(hs, "etag") == '"abc123"' and len(header_values(hs, "set-cookie")) == 1, "If-None-Match turns 200 ETag into 304 preserving headers", f"{st} {hs}"))
    st, hs, b = req(P, "GET /image")
    etag = hget(hs, "etag")
    st2, hs2, b2 = req(P, "GET /image", [f"If-None-Match: {etag}"])
    print(f"  /image => {st} {hget(hs,'content-type')} ETag={etag} body={len(b)}; revalidate => {st2}")
    results.append(check(st == 200 and hget(hs, "content-type") == "image/jpeg" and hget(hs, "cache-control") == "private, no-cache" and etag.startswith('W/') is False and st2 == 304, "image_response headers and 304", f"{etag}"))
    # static
    st, hs, b = req(P, "GET /static/data.txt")
    lm = hget(hs, "last-modified")
    st_ims, hs_ims, b_ims = req(P, "GET /static/data.txt", [f"If-Modified-Since: {lm}"])
    st_inm, _, _ = req(P, "GET /static/data.txt", [f"If-None-Match: {hget(hs,'etag')}"])
    print(f"  static data.txt => {st} {hget(hs,'content-type')} ETag={hget(hs,'etag')} Last-Modified={lm}; IMS same => {st_ims}; INM => {st_inm}")
    results.append(check(st == 200 and lm and hget(hs, "accept-ranges") == "bytes" and st_ims == 304 and st_inm == 304, "static Last-Modified/If-Modified-Since and ETag/304", f"{st_ims}/{st_inm}"))
    for path, want_ct in [("/static/index.html", "text/html"), ("/static/app.css", "text/css"), ("/static/tiny.bin", "application/octet-stream")]:
        st, hs, b = req(P, f"GET {path}")
        print(f"  {path} => {st} {hget(hs,'content-type')} ({len(b)} bytes)")
        results.append(check(st == 200 and hget(hs, "content-type").startswith(want_ct), f"static content type {path}", hget(hs, "content-type")))
    unsafe = ["/static/../outside.txt", "/static/%2e%2e/outside.txt", "/static/%2e%2e%2foutside.txt", "/static/..%2foutside.txt", "/static/%252e%252e/outside.txt", "/static/%2e%2e%5coutside.txt", "/static/sub/../../outside.txt"]
    for path in unsafe:
        s = socket.create_connection((HOST, P), timeout=5.0)
        s.sendall(f"GET {path} HTTP/1.1\r\nHost: {HOST}:{P}\r\nConnection: close\r\n\r\n".encode())
        status, hs, body, _ = read_http_response(s, 2.0)
        s.close()
        ok = status in (400, 404, 405) and b"TOP SECRET" not in body
        results.append(check(ok, f"static traversal refused {path}", f"{status} {body[:40]!r}"))
    st, hs, b = req(P, "GET /static")
    results.append(check(st == 200 and b.startswith(b"<!doctype html>"), "static mount root serves index.html", f"{st}"))
    st, hs, b = req(P, "HEAD /static/data.txt")
    results.append(check(st == 200 and hget(hs, "content-length") == "18" and b == b"", "static HEAD keeps length and no body", f"{st}"))

    print("== Point 9: static file timestamps ==")
    print("  static headers sample:", {k: hget(hs, k) for k in ["content-type", "etag"]})
    srv2.stop()

    print("\nSUMMARY:", sum(1 for r in results if r), "/", len(results), "checks passed")
    if not all(results):
        sys.exit(1)


if __name__ == "__main__":
    main()
