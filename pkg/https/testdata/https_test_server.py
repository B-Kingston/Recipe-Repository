#!/usr/bin/env python3
"""Loopback-only HTTP/TLS server for pkg/https live tests. Prints no secrets; uses test certs."""
import json
import os
import signal
import socket
import ssl
import struct
import socketserver
import sys
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

BASE = os.path.dirname(os.path.abspath(__file__))
PLAIN_PORT = 0
GOOD_PORT = 0


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    server_version = "BloodS3Test/1.0"
    sys_version = ""

    def log_message(self, fmt, *args):
        return

    def _read_body(self):
        raw = self.headers.get("Content-Length")
        if raw is None:
            return b""
        try:
            n = int(raw)
        except ValueError:
            return b""
        if n <= 0:
            return b""
        return self.rfile.read(n)

    def _reply(self, status, body=b"", headers=(), content_type="text/plain"):
        self.send_response(status)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(body)))
        for k, v in headers:
            self.send_header(k, v)
        self.end_headers()
        if self.command != "HEAD" and body:
            self.wfile.write(body)
            self.wfile.flush()

    def _redirect(self, location, status=302):
        self._reply(status, b"", [("Location", location)])

    def _handle(self):
        path = self.path.split("?", 1)[0]
        body = self._read_body()
        if path == "/ok":
            self._reply(200, b"ok", [("X-Test", "one"), ("X-Multi", "a"), ("X-Multi", "b")])
            return
        if path == "/echo":
            seen = self.headers.get("X-Custom", "")
            payload = (self.command + "|" + seen + "|").encode("ascii", "replace") + body
            self._reply(200, payload, [("X-Echo-Method", self.command)])
            return
        if path == "/head":
            self._reply(200, b"hello", [("X-Head", "yes")])
            return
        if path == "/redir1":
            self._redirect("/redir2", 302)
            return
        if path == "/redir2":
            self._redirect("/ok", 302)
            return
        if path == "/loop":
            self._redirect("/loop", 302)
            return
        if path == "/redirect-http":
            self._redirect("http://127.0.0.1:%d/ok" % PLAIN_PORT, 302)
            return
        if path == "/redirect-private":
            self._redirect("https://private.test:%d/ok" % GOOD_PORT, 302)
            return
        if path == "/redirect-file":
            self._redirect("file:///etc/passwd", 302)
            return
        if path == "/redirect-relative":
            self._redirect("/ok", 302)
            return
        if path == "/close-after":
            self.send_response(200)
            self.send_header("Content-Length", "2")
            self.end_headers()
            self.wfile.write(b"hi")
            self.wfile.flush()
            time.sleep(0.15)
            self.close_connection = True
            return
        if path == "/slow-redir":
            time.sleep(0.3)
            self._redirect("/slow-redir", 302)
            return
        if path == "/redirect-space":
            self._redirect("/url/a b", 302)
            return
        if path == "/redirect-utf":
            self.send_response(302)
            self.send_header("Content-Length", "0")
            self._headers_buffer.append(b"Location: /url/\xc3\xa9\r\n")
            self.end_headers()
            return
        if path == "/redirect-quote":
            self._redirect("/url/x\"y", 302)
            return
        if path == "/redirect-pipe":
            self._redirect("/url/x|y", 302)
            return
        if path.startswith("/url/"):
            payload = self.path.encode("utf-8", "replace")
            self._reply(200, payload)
            return
        if path == "/hop-slow-start":
            time.sleep(0.1)
            self._redirect("/hop-slow-final", 302)
            return
        if path == "/hop-slow-final":
            time.sleep(0.45)
            self._reply(200, b"done")
            return
        if path == "/paced-body":
            self.send_response(200)
            self.send_header("Content-Type", "text/plain")
            self.send_header("Content-Length", "6")
            self.end_headers()
            self.wfile.flush()
            for piece in (b"ab", b"cd", b"ef"):
                time.sleep(0.15)
                try:
                    self.wfile.write(piece)
                    self.wfile.flush()
                except (BrokenPipeError, ConnectionResetError, OSError):
                    return
            return
        if path == "/slow-headers":
            time.sleep(2.5)
            self._reply(200, b"late")
            return
        if path == "/slow-body":
            self.send_response(200)
            self.send_header("Content-Type", "text/plain")
            self.send_header("Content-Length", "4")
            self.end_headers()
            self.wfile.flush()
            try:
                open("/tmp/blood-s3-slow-%d.ready" % os.getpid(), "w").close()
            except OSError:
                pass
            time.sleep(2.5)
            try:
                self.wfile.write(b"slow")
                self.wfile.flush()
            except (BrokenPipeError, ConnectionResetError, OSError):
                pass
            return
        if path == "/huge":
            total = 32 * 1024 * 1024
            self.send_response(200)
            self.send_header("Content-Type", "application/octet-stream")
            self.send_header("Content-Length", str(total))
            self.end_headers()
            chunk = b"x" * 65536
            sent = 0
            try:
                while sent < total:
                    n = min(len(chunk), total - sent)
                    self.wfile.write(chunk[:n])
                    self.wfile.flush()
                    sent += n
            except (BrokenPipeError, ConnectionResetError, OSError):
                pass
            return
        if path == "/huge-stream":
            self.send_response(200)
            self.send_header("Content-Type", "application/octet-stream")
            self.send_header("Transfer-Encoding", "chunked")
            self.end_headers()
            chunk = b"x" * 16384
            try:
                for _ in range(2048):
                    self.wfile.write(("%x\r\n" % len(chunk)).encode("ascii") + chunk + b"\r\n")
                    self.wfile.flush()
                    time.sleep(0.002)
                self.wfile.write(b"0\r\n\r\n")
                self.wfile.flush()
            except (BrokenPipeError, ConnectionResetError, OSError):
                pass
            return
        if path == "/reset":
            self.wfile.write(b"HTTP/1.1 200 OK\r\nContent-Length: 100\r\n\r\nabc")
            self.wfile.flush()
            try:
                self.connection.setsockopt(
                    socket.SOL_SOCKET, socket.SO_LINGER, struct.pack("ii", 1, 0)
                )
                self.connection.close()
            except OSError:
                pass
            self.close_connection = True
            return
        if path == "/silent":
            time.sleep(2.5)
            self.close_connection = True
            return
        self._reply(404, b"not found")

    do_GET = _handle
    do_HEAD = _handle
    do_POST = _handle
    do_PUT = _handle
    do_PATCH = _handle
    do_DELETE = _handle
    do_OPTIONS = _handle


class Server(ThreadingHTTPServer):
    daemon_threads = True
    allow_reuse_address = True


class TarpitHandler(socketserver.BaseRequestHandler):
    def handle(self):
        try:
            time.sleep(10)
        except Exception:
            pass


class TarpitServer(socketserver.ThreadingTCPServer):
    daemon_threads = True
    allow_reuse_address = True


def make_plain():
    srv = Server(("127.0.0.1", 0), Handler)
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    return srv


def make_tls(cert_name, key_name):
    srv = Server(("127.0.0.1", 0), Handler)
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    try:
        ctx.minimum_version = ssl.TLSVersion.TLSv1_3
        ctx.maximum_version = ssl.TLSVersion.TLSv1_3
    except Exception:
        pass
    ctx.load_cert_chain(os.path.join(BASE, cert_name), os.path.join(BASE, key_name))
    try:
        ctx.set_alpn_protocols(["http/1.1"])
    except Exception:
        pass
    srv.socket = ctx.wrap_socket(srv.socket, server_side=True, do_handshake_on_connect=False)
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    return srv


def main():
    global PLAIN_PORT, GOOD_PORT
    ready_path = sys.argv[1]
    plain = make_plain()
    PLAIN_PORT = plain.server_address[1]
    good = make_tls("server.pem", "server.key")
    GOOD_PORT = good.server_address[1]
    strict = make_tls("public.pem", "public.key")
    wrong = make_tls("wrong.pem", "wrong.key")
    expired = make_tls("expired.pem", "expired.key")
    untrusted = make_tls("untrusted.pem", "untrusted.key")
    tarpit = TarpitServer(("127.0.0.1", 0), TarpitHandler)
    threading.Thread(target=tarpit.serve_forever, daemon=True).start()
    info = {
        "pid": os.getpid(),
        "plain": PLAIN_PORT,
        "good": GOOD_PORT,
        "strict": strict.server_address[1],
        "wrong": wrong.server_address[1],
        "expired": expired.server_address[1],
        "untrusted": untrusted.server_address[1],
        "tarpit": tarpit.server_address[1],
    }
    tmp = ready_path + ".tmp"
    with open(tmp, "w", encoding="utf-8") as f:
        json.dump(info, f)
        f.flush()
        os.fsync(f.fileno())
    os.replace(tmp, ready_path)
    signal.signal(signal.SIGTERM, lambda *_: os._exit(0))
    while True:
        time.sleep(1)


if __name__ == "__main__":
    main()
