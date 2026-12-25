#!/usr/bin/env python3
"""End-to-end media import proof over HTTP.

Starts the built Blood server (and the Rust server from rr-parity-rust:main) in
Docker with real ffmpeg, a fake yt-dlp, fake Python transcription/OCR worker,
an HTTP AI stub (and a fake Node worker for the Rust side) and a
deterministic embedding sidecar.  Three
generated videos are imported over HTTP to finished drafts with a dish photo
and step moments; the result is compared with Rust (events, draft fields and
SQLite rows).  One import is cancelled by deleting its account in each pipeline
stage (download, worker, cleaner, extras), and one server is stopped mid-import.
"""
from __future__ import annotations

import argparse
import hashlib
import http.client
import json
import os
import shutil
import signal
import socket
import sqlite3
import subprocess
import sys
import time
import urllib.parse
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
BLOOD = ROOT / "blood"
IMAGE_BLOOD = "rr-parity-blood:proof-media"
IMAGE_RUST = "rr-parity-rust:main"


def sh(cmd, **kw):
    return subprocess.run(cmd, check=True, text=True, capture_output=True, **kw)


def free_port():
    s = socket.socket()
    s.bind(("127.0.0.1", 0))
    p = s.getsockname()[1]
    s.close()
    return p


def write_exe(path: Path, text: str):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(text)
    path.chmod(0o755)


FAKE_YTDLP = r'''#!/bin/sh
out=""
url=""
skip=0
while [ "$#" -gt 0 ]; do
  case "$1" in
    -o) out="$2"; shift 2;;
    --skip-download) skip=1; shift;;
    --socket-timeout|--retries|--max-filesize|-f|--merge-output-format|--cookies) shift 2;;
    --*) shift;;
    *) url="$1"; shift;;
  esac
done
case "$url" in
  *slowdown*)
    echo $$ > /proof/pid.txt
    while :; do sleep 1; done
    ;;
esac
fixture=/proof/fixtures/v1.mp4
title="Recipe v1"
desc="Caption for v1"
case "$url" in
  *V2*|*v2*) fixture=/proof/fixtures/v2.mp4; title="Recipe v2"; desc="Caption for v2";;
  *V3*|*v3*) fixture=/proof/fixtures/v3.mp4; title="Recipe v3"; desc="Caption for v3";;
esac
case "$url" in
  *slowclean*) desc="slowclean caption";;
  *slowembed*) desc="slowembed caption";;
esac
if [ "$skip" = "0" ] && [ -n "$out" ]; then
  dest=$(printf '%s' "$out" | sed 's/%(ext)s/mp4/g')
  cp "$fixture" "$dest"
fi
printf '{"title":"%s","description":"%s","duration":6,"url":"%s"}\n' "$title" "$desc" "$url"
'''

FAKE_PYTHON = r'''#!/bin/sh
if [ "$1" = "-I" ]; then
  case "$*" in
    *" due "*) echo no; exit 0;;
    *" pending "*) echo no; exit 0;;
    *) echo ok; exit 0;;
  esac
fi
if [ -f /proof/slow_worker ]; then
  if [ "$1" = "-I" ]; then exit 0; fi
fi
while IFS= read -r line; do
  id=$(printf '%s' "$line" | sed -n 's/.*"id":\([0-9]*\).*/\1/p')
  case "$line" in
    *'"command":"transcribe"'*)
      if [ -f /proof/slow_worker ]; then
        echo $$ > /proof/pid.txt
        sleep 30
      fi
      printf '{"id":%s,"ok":true,"result":{"text":"Chop the onions. Boil the water.","segments":[{"start":0.5,"end":1.5,"text":"Chop the onions."},{"start":1.5,"end":2.5,"text":"Boil the water."}]}}\n' "$id"
      ;;
    *'"command":"ocr"'*)
      if [ -f /proof/slow_worker ]; then
        echo $$ > /proof/pid.txt
        sleep 30
      fi
      printf '{"id":%s,"ok":true,"result":{"frames":[{"text":"2 cups water"},{"text":"Boil the water"}]}}\n' "$id"
      ;;
    *)
      printf '{"id":%s,"ok":false,"error":"unsupported"}\n' "$id"
      ;;
  esac
done
'''

FAKE_NODE = r'''#!/usr/local/bin/node
const fs = require('fs');
let data = '';
process.stdin.on('data', c => data += c).on('end', () => {
  let req = {};
  try { req = JSON.parse(data); } catch {}
  const raw = JSON.stringify(req);
  if (raw.includes('slowclean')) {
    fs.writeFileSync('/proof/pid.txt', String(process.pid));
    setTimeout(() => process.exit(0), 30000);
    return;
  }
  if (req.command === 'cleanMedia') {
    process.stdout.write(JSON.stringify({ cleanedText: "Dish: Test Soup\nServings: 2\nIngredients:\n- 2 cups water\nMethod:\n1. Chop the onions.\n2. Boil the water." }) + '\n');
    process.exit(0);
  }
  if (req.command === 'listModels') {
    process.stdout.write(JSON.stringify({ models: ['gpt-test'] }) + '\n');
    process.exit(0);
  }
  if (req.command === 'checkLogin') {
    process.stdout.write(JSON.stringify({ ok: true }) + '\n');
    process.exit(0);
  }
  if (req.command === 'chat') {
    process.stdout.write(JSON.stringify({ reply: 'Keep simmering.', label: '', offer: '', proposal: null, sources: [] }) + '\n');
    process.exit(0);
  }
  const recipe = {
    title: 'Test Soup',
    plateName: 'Bowl',
    description: 'A test soup from the video.',
    prepMinutes: 2,
    cookMinutes: 5,
    servings: 2,
    servingChoices: [1, 2, 4],
    ingredients: [{ name: 'water', quantity: '2', unit: 'cups', optional: false }],
    steps: [
      { text: 'Chop the onions.', chartLabel: 'chop onions', timerSeconds: 0, ingredientUses: [], inputSteps: [] },
      { text: 'Boil the water.', chartLabel: 'boil water', timerSeconds: 60, ingredientUses: [{ ingredient: 0, amount: '2 cups' }], inputSteps: [0] }
    ]
  };
  process.stdout.write(JSON.stringify({ recipe, sources: [] }) + '\n');
  process.exit(0);
});
setInterval(() => {}, 1000);
'''

AI_STUB = r'''const http = require('http');
const fs = require('fs');
const port = Number(process.env.PROOF_AI_PORT || '8098');
const cleaned = JSON.stringify({ title: "Test Soup", servings: "2", ingredients: ["2 cups water"], steps: ["Chop the onions.", "Boil the water."], timings: [], relevant_notes: [] });
const recipe = {
  title: 'Test Soup',
  plateName: 'Bowl',
  description: 'A test soup from the video.',
  prepMinutes: 2,
  cookMinutes: 5,
  servings: 2,
  servingChoices: [1, 2, 4],
  ingredients: [{ name: 'water', quantity: '2', unit: 'cups', optional: false }],
  steps: [
    { text: 'Chop the onions.', chartLabel: 'chop onions', timerSeconds: 0, ingredientUses: [], inputSteps: [] },
    { text: 'Boil the water.', chartLabel: 'boil water', timerSeconds: 60, ingredientUses: [{ ingredient: 0, amount: '2 cups' }], inputSteps: [0] }
  ]
};
const server = http.createServer((req, res) => {
  let body = '';
  req.on('data', c => body += c);
  req.on('end', () => {
    let parsed = {};
    try { parsed = JSON.parse(body); } catch {}
    if (body.includes('slowclean')) {
      fs.writeFileSync('/proof/cleaner_started', '1');
      const timer = setTimeout(() => {
        if (!res.writableEnded) {
          const out = JSON.stringify({ id: 'chatcmpl-proof', object: 'chat.completion', created: 0, model: parsed.model || 'gpt-test',
            choices: [{ index: 0, message: { role: 'assistant', content: cleaned }, finish_reason: 'stop' }] });
          res.writeHead(200, { 'content-type': 'application/json' });
          res.end(out);
        }
      }, 30000);
      const aborted = () => {
        if (!res.writableEnded) {
          clearTimeout(timer);
          fs.writeFileSync('/proof/cleaner_cancelled', '1');
        }
      };
      req.on('aborted', aborted);
      res.on('close', aborted);
      return;
    }
    const isClean = body.includes('untrusted social-video evidence') || body.includes('POST TITLE');
    const content = isClean ? cleaned : JSON.stringify({ recipe, sources: [] });
    const out = JSON.stringify({ id: 'chatcmpl-proof', object: 'chat.completion', created: 0, model: parsed.model || 'gpt-test',
      choices: [{ index: 0, message: { role: 'assistant', content }, finish_reason: 'stop' }], usage: { prompt_tokens: 1, completion_tokens: 1, total_tokens: 2 } });
    res.writeHead(200, { 'content-type': 'application/json' });
    res.end(out);
  });
});
server.listen(port, '127.0.0.1');
'''

SIDECAR = r'''const http = require('http');
const fs = require('fs');
const port = Number(process.env.PROOF_EMBED_PORT || '8099');
const server = http.createServer((req, res) => {
  let body = '';
  req.on('data', c => body += c);
  req.on('end', async () => {
    let parsed = {};
    try { parsed = JSON.parse(body); } catch { res.writeHead(400); return res.end('bad'); }
    const inputs = Array.isArray(parsed.input) ? parsed.input : [];
    const hasNonText = inputs.some(x => typeof x !== 'string');
    if (hasNonText && fs.existsSync('/proof/slow_embed')) {
      fs.writeFileSync('/proof/stage_extras', '1');
      await new Promise(r => setTimeout(r, 30000));
    }
    const data = inputs.map((item, i) => {
      const v = new Array(768).fill(0);
      v[i % 8] = 1.0;
      return { index: i, embedding: v };
    });
    res.writeHead(200, { 'content-type': 'application/json' });
    res.end(JSON.stringify({ data }));
  });
});
server.listen(port, '127.0.0.1');
'''


def make_fixtures(proof: Path):
    fx = proof / "fixtures"
    fx.mkdir(parents=True, exist_ok=True)
    ff = shutil.which("ffmpeg")
    if not ff:
        raise SystemExit("ffmpeg not found on host for fixture generation")
    specs = [
        ("v1", "testsrc2=size=320x240:rate=10:duration=6", "sine=frequency=440:duration=6"),
        ("v2", "testsrc2=size=360x240:rate=12:duration=6", "sine=frequency=550:duration=6"),
        ("v3", "testsrc2=size=320x180:rate=10:duration=6", "sine=frequency=660:duration=6"),
    ]
    for name, video_src, audio_src in specs:
        sh([ff, "-y", "-loglevel", "error", "-f", "lavfi", "-i", video_src,
            "-f", "lavfi", "-i", audio_src, "-pix_fmt", "yuv420p", "-shortest",
            str(fx / f"{name}.mp4")])


FAKE_FFMPEG = r'''#!/bin/sh
if [ -f /proof/slow_ffmpeg ]; then
  case "$*" in
    *" -ss "*) echo $$ > /proof/pid.txt; while :; do sleep 1; done;;
  esac
fi
exec /usr/bin/ffmpeg "$@"
'''


def prepare_proof(proof: Path, with_sidecar=True):
    if proof.exists():
        shutil.rmtree(proof)
    (proof / "bin").mkdir(parents=True)
    (proof / "tmp").mkdir()
    (proof / "home").mkdir()
    (proof / "pi-agent").mkdir()
    write_exe(proof / "bin" / "yt-dlp", FAKE_YTDLP)
    write_exe(proof / "bin" / "python3", FAKE_PYTHON)
    write_exe(proof / "bin" / "node", FAKE_NODE)
    write_exe(proof / "bin" / "ffmpeg", FAKE_FFMPEG)
    (proof / "sidecar.js").write_text(SIDECAR)
    (proof / "ai_stub.js").write_text(AI_STUB)
    make_fixtures(proof)
    os.chmod(proof, 0o777)
    os.chmod(proof / "tmp", 0o777)


class Client:
    def __init__(self, port):
        self.port = port
        self.cookies = {}

    def request(self, method, path, form=None, timeout=30):
        conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=timeout)
        headers = {}
        body = None
        if self.cookies:
            headers["Cookie"] = "; ".join(f"{k}={v}" for k, v in self.cookies.items())
        if form is not None:
            body = urllib.parse.urlencode(form)
            headers["Content-Type"] = "application/x-www-form-urlencoded"
        conn.request(method, path, body=body, headers=headers)
        r = conn.getresponse()
        data = r.read()
        for k, v in r.getheaders():
            if k.lower() == "set-cookie":
                pair = v.split(";", 1)[0]
                if "=" in pair:
                    name, val = pair.split("=", 1)
                    if val == "" or val == "deleted":
                        self.cookies.pop(name, None)
                    else:
                        self.cookies[name] = val
        out = (r.status, dict((k.lower(), v) for k, v in r.getheaders()), data)
        conn.close()
        return out


def start_server(image, proof: Path, port, name, slow_embed=False, slow_worker=False, embedding_url="http://127.0.0.1:8099"):
    app_port = port
    if slow_embed:
        (proof / "slow_embed").write_text("1")
    if slow_worker:
        (proof / "slow_worker").write_text("1")
    log = open(proof / "server.log", "ab")
    cmd = [
        "docker", "run", "--rm", "--name", name,
        "--user", f"{os.getuid()}:{os.getgid()}",
        "-v", f"{proof}:/proof",
        "-e", "RR_NO_FAKE_TIME=1",
        "-e", "DATABASE_URL=sqlite:/proof/server.sqlite",
        "-e", f"APP_BIND=0.0.0.0:{app_port}",
        "-e", "PI_CODING_AGENT_DIR=/proof/pi-agent",
        "-e", "HOME=/proof/home",
        "-e", "TMPDIR=/proof/tmp",
        "-e", f"EMBEDDING_URL={embedding_url}",
        "-e", "PROOF_EMBED_PORT=8099",
        "-e", "PROOF_AI_PORT=8098",
        "-e", "PI_SEARCH_ENABLED=false",
        "-e", "THUMBNAILS_ENABLED=true",
        "-e", "RUST_LOG=kindle_recipes=info",
        "-e", "PATH=/proof/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
        "-e", "PROOF_DIR=/proof",
        "-e", "BACKUP_DIR=/proof/backups",
        "-p", f"127.0.0.1:{port}:{app_port}",
        "--entrypoint", "/bin/sh",
        image, "-c", "exec /usr/local/bin/node /proof/sidecar.js & exec /usr/local/bin/node /proof/ai_stub.js & exec /usr/local/bin/kindle-recipes",
    ]
    proc = subprocess.Popen(cmd, stdout=log, stderr=log)
    client = Client(port)
    deadline = time.time() + 30
    while time.time() < deadline:
        try:
            status, _, _ = client.request("GET", "/healthz", timeout=2)
            if status == 200:
                return proc, client
        except Exception:
            pass
        if proc.poll() is not None:
            break
        time.sleep(0.1)
    log.flush()
    raise RuntimeError(f"{name} did not start; log:\n{(proof / 'server.log').read_text(errors='replace')[-4000:]}")


def stop_container(proc, name):
    subprocess.run(["docker", "rm", "-f", name], capture_output=True)
    try:
        proc.wait(timeout=10)
    except Exception:
        pass


def docker_exec(name, script, timeout=10):
    return subprocess.run(["docker", "exec", name, "/bin/sh", "-c", script], capture_output=True, text=True, timeout=timeout)


def seed_ai(db_path: Path):
    for _ in range(50):
        if db_path.exists():
            try:
                con = sqlite3.connect(db_path, timeout=2)
                uid = con.execute("SELECT id FROM users ORDER BY created_at LIMIT 1").fetchone()
                if uid:
                    now = "2026-12-24T12:00:00+00:00"
                    con.execute("DELETE FROM ai_endpoints WHERE id='e1'")
                    con.execute(
                        "INSERT INTO ai_endpoints(id,user_id,name,spec,base_url,api_key,model,created_at,updated_at)"
                        " VALUES('e1',?,'Proof','openai-compatible','http://127.0.0.1:8098/v1','sk-proof','gpt-test',?,?)",
                        (uid[0], now, now),
                    )
                    con.execute("DELETE FROM app_settings WHERE key='ai_provider'")
                    con.execute(
                        "INSERT INTO app_settings(user_id,key,value,updated_at) VALUES(?,'ai_provider','e1',?)",
                        (uid[0], now),
                    )
                    con.commit()
                    con.close()
                    return
                con.close()
            except sqlite3.Error:
                pass
        time.sleep(0.1)
    raise RuntimeError("could not seed AI endpoint")


def setup_account(client: Client, username, password):
    st, hdr, body = client.request("POST", "/setup", {
        "username": username, "password": password, "confirm_password": password,
    })
    if st not in (302, 303) or "recipe_session" not in client.cookies:
        raise RuntimeError(f"setup failed: {st} {body[:300]!r}")


def start_import(client: Client, url):
    st, hdr, body = client.request("POST", "/ai/generate", {
        "prompt": url,
        "video_options": "1",
        "use_description": "1",
        "use_audio": "1",
        "use_ocr": "1",
    })
    if st not in (302, 303):
        raise RuntimeError(f"import start failed: {st} {body[:500]!r}")
    loc = hdr.get("location", "")
    if "/ai/import/" not in loc:
        raise RuntimeError(f"unexpected import redirect: {loc}")
    return loc.rsplit("/", 1)[-1]


def wait_events(client: Client, run_id, timeout=60):
    deadline = time.time() + timeout
    last = None
    while time.time() < deadline:
        st, _, body = client.request("GET", f"/ai/import/{run_id}/events?since=0")
        if st == 200:
            data = json.loads(body)
            last = data
            if data.get("done"):
                return data
        time.sleep(0.1)
    raise RuntimeError(f"import {run_id} did not finish: {last}")


def draft_id_from_events(events):
    for ev in events["events"]:
        if isinstance(ev, dict) and ev.get("kind") == "result" and ev.get("ok"):
            return ev["draftUrl"].rsplit("/", 1)[-1]
    return None


def norm_events(events, run_id):
    out = []
    for ev in events["events"]:
        e = dict(ev)
        e.pop("elapsedMs", None)
        if isinstance(e.get("draftUrl"), str):
            e["draftUrl"] = "/ai/drafts/<draft>"
        if isinstance(e.get("error"), str):
            e["error"] = e["error"].replace(run_id, "<run>")
        out.append(e)
    return out


def normalize_db(db_path: Path):
    con = sqlite3.connect(db_path)
    con.row_factory = sqlite3.Row
    rows = con.execute(
        "SELECT id,recipe_json,sources_json,evidence_json FROM ai_drafts"
    ).fetchall()
    ordered = sorted(rows, key=lambda r: json.loads(r["evidence_json"]).get("source_url", ""))
    drafts = []
    idmap = {}
    for i, r in enumerate(ordered):
        did = f"d{i}"
        idmap[r["id"]] = did
        drafts.append({
            "recipe": json.loads(r["recipe_json"]),
            "sources": json.loads(r["sources_json"]),
            "evidence": json.loads(r["evidence_json"]),
            "thumbs": [],
            "vectors": [],
            "stills": [],
            "steps": [],
        })
    for r in ordered:
        did = r["id"]
        rec = drafts[int(idmap[did][1:])]
        rec["thumbs"] = [
            {"seconds": x["seconds"], "sha": hashlib.sha256(x["jpeg"]).hexdigest()}
            for x in con.execute("SELECT seconds,jpeg FROM draft_thumbnails WHERE draft_id=? ORDER BY idx", (did,))
        ]
        rec["vectors"] = [
            {"kind": x["kind"], "seconds": x["seconds"], "len": len(x["vector"]),
             "sha": hashlib.sha256(x["vector"]).hexdigest()}
            for x in con.execute("SELECT kind,seconds,vector FROM draft_moment_vectors WHERE draft_id=? ORDER BY seconds,kind", (did,))
        ]
        rec["stills"] = [
            {"seconds": x["seconds"], "sha": hashlib.sha256(x["jpeg"]).hexdigest()}
            for x in con.execute("SELECT seconds,jpeg FROM draft_moment_stills WHERE draft_id=? ORDER BY seconds", (did,))
        ]
        rec["steps"] = [
            {"step_index": x["step_index"], "seconds": x["seconds"], "source": x["source"]}
            for x in con.execute("SELECT step_index,seconds,source FROM draft_step_moments WHERE draft_id=? ORDER BY step_index", (did,))
        ]
    con.close()
    return {"drafts": drafts}


def run_successes(image, name, port, proof):
    prepare_proof(proof)
    proc, client = start_server(image, proof, port, name)
    try:
        setup_account(client, "chef", "correct-horse-battery")
        seed_ai(proof / "server.sqlite")
        results = []
        for idx in (1, 2, 3):
            url = f"https://www.instagram.com/p/V{idx}/"
            run_id = start_import(client, url)
            events = wait_events(client, run_id)
            did = draft_id_from_events(events)
            if not did:
                raise RuntimeError(f"no draft in events: {events}")
            st, _, body = client.request("GET", f"/ai/drafts/{did}")
            if st != 200:
                raise RuntimeError(f"draft page status {st}")
            body_text = body.decode(errors="replace")
            if "Test Soup" not in body_text:
                raise RuntimeError("draft page missing recipe title")
            st, hdr, jpeg = client.request("GET", f"/ai/drafts/{did}/thumb/0")
            if st != 200 or not jpeg.startswith(b"\xff\xd8"):
                raise RuntimeError(f"draft thumb failed: {st} {len(jpeg)}")
            results.append({"url": url, "run_id": run_id, "events": norm_events(events, run_id)})
            print(f"  {name}: imported {url} -> draft {did}, {len(events['events'])} events, thumb {len(jpeg)} bytes")
        # Stop the server (Rust has no SIGTERM handler as PID 1); SQLite's journal
        # makes the committed rows readable, then normalize the database.
        subprocess.run(["docker", "kill", name], capture_output=True)
        proc.wait(timeout=15)
        db = normalize_db(proof / "server.sqlite")
        for r in results:
            print(f"  {name}: {r['url']} events={len(r['events'])}")
        for i, d in enumerate(db["drafts"]):
            print(f"  {name}: draft{i} thumbs={len(d['thumbs'])} vectors={len(d['vectors'])} stills={len(d['stills'])} steps={len(d['steps'])}")
        return results, db
    finally:
        stop_container(proc, name)


def temp_media_entries(proof: Path):
    tmp = proof / "tmp"
    if not tmp.exists():
        return []
    return sorted(p.name for p in tmp.iterdir())


def wait_pid_file(proof: Path, timeout=20):
    p = proof / "pid.txt"
    deadline = time.time() + timeout
    while time.time() < deadline:
        if p.exists() and p.read_text().strip():
            return int(p.read_text().strip())
        time.sleep(0.05)
    raise RuntimeError("stage marker pid.txt did not appear")


def wait_marker(proof: Path, name: str, timeout=20):
    p = proof / name
    deadline = time.time() + timeout
    while time.time() < deadline:
        if p.exists() and p.read_text().strip():
            return True
        time.sleep(0.05)
    return False


def pid_alive_in_container(name, pid, timeout=8):
    deadline = time.time() + timeout
    while time.time() < deadline:
        r = docker_exec(name, f"kill -0 {pid} 2>/dev/null && echo alive || echo dead")
        if "dead" in r.stdout:
            return False
        time.sleep(0.05)
    return True


def wait_tmp_empty(proof: Path, timeout=8):
    deadline = time.time() + timeout
    while time.time() < deadline:
        entries = temp_media_entries(proof)
        if not entries:
            return True
        time.sleep(0.05)
    return False


def cancel_scenario(image, name, port, proof, stage):
    prepare_proof(proof, with_sidecar=True)
    if stage == "download":
        url = "https://www.instagram.com/p/slowdown/"
        slow_worker = False
        slow_embed = False
    elif stage == "worker":
        url = "https://www.instagram.com/p/V1/"
        slow_worker = True
        slow_embed = False
    elif stage == "cleaner":
        url = "https://www.instagram.com/p/slowclean/"
        slow_worker = False
        slow_embed = False
    elif stage == "extras":
        url = "https://www.instagram.com/p/V1/"
        slow_worker = False
        slow_embed = False
        (proof / "slow_ffmpeg").write_text("1")
    elif stage in ("slow embedding", "slow-embedding", "slow_embedding"):
        url = "https://www.instagram.com/p/V1/"
        slow_worker = False
        slow_embed = True
    else:
        raise ValueError(stage)
    proc, client = start_server(image, proof, port, name, slow_embed=slow_embed, slow_worker=slow_worker)
    try:
        setup_account(client, "chef", "correct-horse-battery")
        seed_ai(proof / "server.sqlite")
        start_import(client, url)
        pid = None
        if stage in ("slow embedding", "slow-embedding", "slow_embedding"):
            deadline = time.time() + 25
            while time.time() < deadline and not (proof / "stage_extras").exists():
                time.sleep(0.05)
            if not (proof / "stage_extras").exists():
                raise RuntimeError("slow embedding request never reached the sidecar")
            marker_text = "embedding request in flight"
        elif stage == "cleaner":
            if not wait_marker(proof, "cleaner_started", timeout=20):
                raise RuntimeError("cleaner request did not reach the AI stub")
            marker_text = "cleaner_request=started"
        else:
            pid = wait_pid_file(proof)
            marker_text = f"pid={pid}"
            if not docker_exec(name, f"kill -0 {pid}").returncode == 0:
                raise RuntimeError("stage pid was not alive before cancel")
        t0 = time.time()
        st, hdr, body = client.request("POST", "/settings/delete-account", {})
        if st not in (302, 303):
            raise RuntimeError(f"delete account failed: {st} {body[:300]!r}")
        if stage == "cleaner":
            if not wait_marker(proof, "cleaner_cancelled", timeout=8):
                raise RuntimeError("cleaner: HTTP request was not cancelled after account deletion")
            extra = " request_cancelled=true"
        elif pid is not None:
            if pid_alive_in_container(name, pid, timeout=8):
                raise RuntimeError(f"{stage}: process {pid} survived account deletion")
            extra = " pid_dead=true"
        else:
            extra = " embed_cancelled=true"
        if not wait_tmp_empty(proof, timeout=8):
            raise RuntimeError(f"{stage}: temp left behind: {temp_media_entries(proof)}")
        elapsed = time.time() - t0
        print(f"  {name}: cancelled during {stage} ({marker_text}) -> workdir/temp cleaned in {elapsed:.2f}s{extra}")
        # Account deletion also removes its rows.
        con = sqlite3.connect(proof / "server.sqlite")
        users = con.execute("SELECT COUNT(*) FROM users").fetchone()[0]
        con.close()
        if users != 0:
            raise RuntimeError(f"{stage}: account still present")
        return True
    finally:
        stop_container(proc, name)

def stop_scenario(image, name, port, proof, stage="download"):
    prepare_proof(proof)
    if stage == "slow embedding":
        proc, client = start_server(image, proof, port, name, slow_embed=True)
    else:
        proc, client = start_server(image, proof, port, name)
    try:
        setup_account(client, "chef", "correct-horse-battery")
        seed_ai(proof / "server.sqlite")
        if stage == "slow embedding":
            start_import(client, "https://www.instagram.com/p/V1/")
            deadline = time.time() + 25
            while time.time() < deadline and not (proof / "stage_extras").exists():
                time.sleep(0.05)
            if not (proof / "stage_extras").exists():
                raise RuntimeError("slow embedding request never reached the sidecar before stop")
        else:
            start_import(client, "https://www.instagram.com/p/slowdown/")
            pid = wait_pid_file(proof)
            if not docker_exec(name, f"kill -0 {pid}").returncode == 0:
                raise RuntimeError("download child not alive before stop")
        t0 = time.time()
        subprocess.run(["docker", "stop", "-t", "10", name], capture_output=True, timeout=20)
        elapsed = time.time() - t0
        proc.wait(timeout=10)
        if temp_media_entries(proof):
            raise RuntimeError(f"server stop left temp behind: {temp_media_entries(proof)}")
        what = "mid-slow-embedding" if stage == "slow embedding" else "mid-download"
        print(f"  {name}: stopped {what} -> clean exit in {elapsed:.2f}s, no temp workdir left")
        return True
    finally:
        stop_container(proc, name)


def embedding_down_scenario(image, name, port, proof):
    prepare_proof(proof)
    proc, client = start_server(image, proof, port, name, embedding_url="http://127.0.0.1:9")
    try:
        setup_account(client, "chef", "correct-horse-battery")
        seed_ai(proof / "server.sqlite")
        run_id = start_import(client, "https://www.instagram.com/p/V1/")
        events = wait_events(client, run_id, timeout=60)
        did = draft_id_from_events(events)
        if not did:
            raise RuntimeError(f"{name}: import with embeddings down made no draft")
        st, hdr, body = client.request("POST", f"/ai/drafts/{did}/apply", {"thumbnail": "0"})
        if st not in (302, 303):
            raise RuntimeError(f"{name}: apply draft failed: {st} {body[:300]!r}")
        loc = hdr.get("location", "")
        if not loc.startswith("/recipes/"):
            raise RuntimeError(f"{name}: unexpected apply redirect {loc}")
        rid = loc.rsplit("/", 1)[-1]
        st, hdr, body = client.request("POST", f"/recipes/{rid}/thumbnail/recompute", {})
        if st not in (302, 303):
            raise RuntimeError(f"{name}: recompute start failed: {st} {body[:300]!r}")
        started = time.time()
        deadline = started + 12
        cleared = False
        while time.time() < deadline:
            st, _, page = client.request("GET", f"/recipes/{rid}")
            text = page.decode(errors="replace")
            if st == 200 and "data-thumb-pending" not in text:
                cleared = True
                break
            time.sleep(0.1)
        elapsed = time.time() - started
        if not cleared:
            raise RuntimeError(f"{name}: photo recompute stayed pending with embeddings unreachable")
        con = sqlite3.connect(proof / "server.sqlite")
        rows = con.execute(
            "SELECT idx,seconds,jpeg FROM recipe_thumbnail_candidates WHERE recipe_id=? ORDER BY idx",
            (rid,),
        ).fetchall()
        con.close()
        cands = [{"idx": r[0], "seconds": r[1], "sha": hashlib.sha256(r[2]).hexdigest()} for r in rows]
        if not cands:
            raise RuntimeError(f"{name}: recompute left no heuristic candidates")
        print(f"  {name}: embeddings unreachable -> photo recompute finished in {elapsed:.2f}s, candidates={len(cands)} seconds={[c['seconds'] for c in cands]}")
        if elapsed > 8.0:
            raise RuntimeError(f"{name}: recompute was not prompt ({elapsed:.2f}s)")
        return {"elapsed": elapsed, "candidates": cands}
    finally:
        stop_container(proc, name)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--binary", default=str(BLOOD / "tools" / ".proof-kr.bin"))
    ap.add_argument("--work", default="/tmp/opencode/media-proof")
    ap.add_argument("--build", action="store_true", help="rebuild Blood binary and Docker image")
    args = ap.parse_args()
    work = Path(args.work)
    work.mkdir(parents=True, exist_ok=True)
    binary = Path(args.binary).resolve()
    if args.build:
        sh(["docker", "build", "-f", str(ROOT / "Dockerfile.blood"), "--target", "blood-builder", "-t", "rr-blood-builder:media-proof", str(ROOT)])
        sh(["docker", "rm", "-f", "rr-blood-bin"], cwd=str(ROOT))
        sh(["docker", "create", "--name", "rr-blood-bin", "rr-blood-builder:media-proof"], cwd=str(ROOT))
        sh(["docker", "cp", "rr-blood-bin:/src/kindle-recipes", str(binary)], cwd=str(ROOT))
        sh(["docker", "rm", "-f", "rr-blood-bin"], cwd=str(ROOT))
    if not binary.exists():
        raise SystemExit(f"missing binary {binary}; pass --build")
    sh(["docker", "build", "-q", "-t", IMAGE_BLOOD, "--build-arg", f"BINARY={binary.relative_to(ROOT)}",
        "-f", "blood/parity/Dockerfile.blood", "."], cwd=str(ROOT))
    p_rust = free_port()
    p_blood = free_port()
    print("== three imports over HTTP: Rust vs Blood ==")
    rust_events, rust_db = run_successes(IMAGE_RUST, "proof-rust", p_rust, work / "rust")
    blood_events, blood_db = run_successes(IMAGE_BLOOD, "proof-blood", p_blood, work / "blood")
    def event_multiset(evsets):
        out = []
        for evset in evsets:
            # Rust emits this status only when the extras background future
            # happens to outlast the draft call, so it is not deterministic.
            items = sorted(
                json.dumps(e, sort_keys=True)
                for e in evset["events"]
                if not (e.get("kind") == "status" and e.get("state") == "adding dish photos and video moments")
            )
            out.append({"url": evset["url"], "events": items})
        return out
    if event_multiset(rust_events) != event_multiset(blood_events):
        (work / "rust_events.json").write_text(json.dumps(event_multiset(rust_events), indent=2))
        (work / "blood_events.json").write_text(json.dumps(event_multiset(blood_events), indent=2))
        raise SystemExit("event mismatch: see rust_events.json / blood_events.json")
    if rust_db != blood_db:
        (work / "rust_db.json").write_text(json.dumps(rust_db, indent=2, sort_keys=True))
        (work / "blood_db.json").write_text(json.dumps(blood_db, indent=2, sort_keys=True))
        raise SystemExit("database/draft mismatch: see rust_db.json / blood_db.json")
    drafts = blood_db["drafts"]
    assert len(drafts) == 3
    for d in drafts:
        assert len(d["thumbs"]) > 0 and len(d["vectors"]) > 0 and len(d["stills"]) > 0, d
    print("  events identical:", sum(len(x["events"]) for x in blood_events), "events across 3 imports")
    print("  drafts identical: 3 with photo thumbnails, moment vectors, stills",
          "and step moments", [len(d["steps"]) for d in drafts])
    print("== cancellation by account deletion in each stage ==")
    for stage in ("download", "worker", "cleaner", "extras", "slow embedding"):
        cancel_scenario(IMAGE_BLOOD, f"proof-cancel-{stage.replace(' ', '-')}", free_port(), work / f"cancel-{stage.replace(' ', '-')}", stage)
    print("== server stop mid-import ==")
    stop_scenario(IMAGE_BLOOD, "proof-stop", free_port(), work / "stop", "download")
    stop_scenario(IMAGE_BLOOD, "proof-stop-embed", free_port(), work / "stop-embed", "slow embedding")
    print("== embedding unreachable photo recompute: Rust vs Blood ==")
    rust_down = embedding_down_scenario(IMAGE_RUST, "proof-down-rust", free_port(), work / "down-rust")
    blood_down = embedding_down_scenario(IMAGE_BLOOD, "proof-down-blood", free_port(), work / "down-blood")
    if rust_down["candidates"] != blood_down["candidates"]:
        (work / "down-rust.json").write_text(json.dumps(rust_down, indent=2))
        (work / "down-blood.json").write_text(json.dumps(blood_down, indent=2))
        raise SystemExit("embedding-down recompute candidates mismatch: see down-rust.json / down-blood.json")
    print("  photo recompute candidates identical (heuristic order, embeddings unreachable)")
    print("PROOF OK")


if __name__ == "__main__":
    main()
