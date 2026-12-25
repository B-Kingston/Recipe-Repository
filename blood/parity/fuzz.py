#!/usr/bin/env python3
import os, sys, json, random, sqlite3, subprocess, time, urllib.parse, re
import requests

REPO_ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
ROOT = os.environ.get("RR_FUZZ_DIR", os.path.join(REPO_ROOT, "blood", "parity", "results", "fuzz"))
os.makedirs(ROOT, exist_ok=True)
PORT = {"a": int(os.environ.get("RR_FUZZ_PORT_A", "4311")), "b": int(os.environ.get("RR_FUZZ_PORT_B", "4312"))}
IMG = {"a": os.environ.get("RR_PARITY_RUST", "rr-parity-rust"), "b": os.environ.get("RR_PARITY_BLOOD", "rr-parity-blood")}
_run = str(os.getpid())
CONTAINER = {"a": f"rr-parity-fuzz-{_run}-a", "b": f"rr-parity-fuzz-{_run}-b"}
DATA = {"a": f"{ROOT}/data-a-{_run}", "b": f"{ROOT}/data-b-{_run}"}
DB = {s: f"{DATA[s]}/recipes.sqlite3" for s in "ab"}

ALICE_ID = "85ff2ac7-4029-4d82-95c1-2545dda6e8f7"
BOB_ID = "263ac9f5-9cdd-4add-acae-60db11d37488"
CAROL_ID = "fe81e531-4671-4d85-9a2d-c1cd78c03516"
ALICE_EP = "9ca75526-11e0-4705-90a7-4284815c08e0"
def fmtv(v):
    t = repr(v)
    return t if len(t) < 100 else t[:97] + "..."

USERS = {
    "alice": (ALICE_ID, "alice-pass-1234"),
    "bob": (BOB_ID, "bob-pass-1234"),
    "carol": (CAROL_ID, "carol-pass-1234"),
}

def start_side(side):
    subprocess.run(["docker", "rm", "-f", CONTAINER[side]], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    import shutil
    shutil.rmtree(DATA[side], ignore_errors=True)
    os.makedirs(DATA[side], exist_ok=True)
    subprocess.run(["cp", os.path.join(REPO_ROOT, "blood", "parity", "fixtures", "seed.sqlite3"), DB[side]], check=True)
    subprocess.run(["chmod", "-R", "a+rwX", DATA[side]], check=True)
    args = ["docker", "run", "-d", "--rm", "--log-driver", "none", "--name", CONTAINER[side], "--user", "1000:1000",
            "-p", f"{PORT[side]}:3000", "-v", f"{DATA[side]}:/data",
            "-e", "DATABASE_URL=sqlite:/data/recipes.sqlite3", "-e", "APP_BIND=0.0.0.0:3000",
            "-e", "LD_PRELOAD=/usr/lib/x86_64-linux-gnu/faketime/libfaketime.so.1",
            "-e", "FAKETIME=2026-12-24 12:00:00", "-e", "FAKETIME_DONT_FAKE_MONOTONIC=1", "-e", "TZ=UTC",
            "-e", "RESEND_API_KEY=", "-e", "CLOUD_SYNC_URL=", IMG[side]]
    subprocess.run(args, check=True, stdout=subprocess.DEVNULL)
    for _ in range(100):
        try:
            r = requests.get(f"http://127.0.0.1:{PORT[side]}/healthz", timeout=0.3)
            if r.status_code == 200: return
        except Exception: pass
        time.sleep(0.1)
    raise RuntimeError("server did not start: " + side)

def stop_side(side):
    subprocess.run(["docker", "stop", "-t", "1", CONTAINER[side]], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)

def reset():
    for s in "ab": stop_side(s)
    for s in "ab": start_side(s)

def login_all():
    sess = {s: {} for s in "ab"}
    for s in "ab":
        for name, (_, password) in USERS.items():
            ss = requests.Session()
            r = ss.post(f"http://127.0.0.1:{PORT[s]}/login",
                        data={"username": name, "password": password, "next": "/"}, allow_redirects=False, timeout=5)
            if r.status_code != 303:
                raise RuntimeError(f"login failed {s} {name}: {r.status_code}")
            sess[s][name] = ss
        sess[s]["guest"] = requests.Session()
    return sess

def read_db(side):
    con = sqlite3.connect(f"file:{DB[side]}?mode=ro", uri=True, timeout=5)
    con.execute("PRAGMA busy_timeout=3000")
    tables = [r[0] for r in con.execute("select name from sqlite_master where type='table' and name not like 'sqlite_%' order by name")]
    raw = {}
    for t in tables:
        cols = [r[1] for r in con.execute(f"pragma table_info({t})")]
        rows = [list(r) for r in con.execute(f"select * from {t}")]
        raw[t] = (cols, rows)
    con.close()
    # endpoint id normalization
    ep_cols, ep_rows = raw.get("ai_endpoints", ([], []))
    id_map = {}
    norm_eps = []
    for i, row in enumerate(ep_rows):
        d = dict(zip(ep_cols, row))
        newid = f"<ep{i+1}>"
        id_map[d["id"]] = newid
        d2 = dict(d); d2["id"] = newid
        norm_eps.append(d2)
    out = {}
    for t, (cols, rows) in raw.items():
        if t in ("sessions", "_sqlx_migrations"):
            continue
        if t == "ai_endpoints":
            out[t] = sorted([tuple((k, json.dumps(v)) for k, v in sorted(d.items())) for d in norm_eps])
            continue
        if t == "group_invites":
            nr = []
            for row in rows:
                d = dict(zip(cols, row))
                d.pop("id", None); d.pop("token_hash", None)
                nr.append(tuple((k, json.dumps(v)) for k, v in sorted(d.items())))
            out[t] = sorted(nr)
            continue
        if t == "group_invite_sends":
            # id random? user_id + sent_at
            nr = []
            for row in rows:
                d = dict(zip(cols, row)); d.pop("id", None)
                nr.append(tuple((k, json.dumps(v)) for k, v in sorted(d.items())))
            out[t] = sorted(nr)
            continue
        if t == "app_settings":
            nr = []
            for row in rows:
                d = dict(zip(cols, row))
                if d.get("key") in ("ai_provider", "media_cleaner_provider") and d.get("value") in id_map:
                    d["value"] = id_map[d["value"]]
                nr.append(tuple((k, json.dumps(v)) for k, v in sorted(d.items())))
            out[t] = sorted(nr)
            continue
        out[t] = sorted([tuple(zip(cols, r)) for r in rows], key=lambda x: json.dumps(x, default=str))
    # endpoint ids by user for substitution
    eps_by_user = {}
    for ident, d in zip([dict(zip(ep_cols, r)).get("id") for r in ep_rows], norm_eps):
        eps_by_user.setdefault(d["user_id"], []).append((ident, d["id"]))
    return json.dumps(out, sort_keys=True, default=lambda o: o.hex() if isinstance(o, (bytes, bytearray)) else str(o)), eps_by_user

def diff_db(da, db):
    if da == db:
        return None
    ja = json.loads(da); jb = json.loads(db)
    lines = []
    for t in sorted(set(ja) | set(jb)):
        if ja.get(t) != jb.get(t):
            la = [json.dumps(x, default=str) for x in ja.get(t, [])]
            lb = [json.dumps(x, default=str) for x in jb.get(t, [])]
            sa, sb = set(la), set(lb)
            onlya = [x for x in la if x not in sb][:4]
            onlyb = [x for x in lb if x not in sa][:4]
            lines.append(f"table {t} differs (#A={len(la)} #B={len(lb)}); only A={onlya}; only B={onlyb}")
    return "\n".join(lines)

def set_cookies_of(r):
    out = []
    for v in r.raw.headers.getlist("Set-Cookie") if hasattr(r.raw.headers, "getlist") else []:
        out.append(v)
    if not out:
        for k, v in r.raw.headers.items():
            if k.lower() == "set-cookie": out.append(v)
    return out

def flash_from(r):
    vals = []
    h = r.raw.headers
    scs = h.getlist("Set-Cookie") if hasattr(h, "getlist") else []
    if not scs:
        v = h.get("Set-Cookie")
        if v: scs = [v]
    for sc in scs:
        if sc.startswith("recipe_flash="):
            vals.append(sc.split(";")[0])
    return vals

def flash_cookies(r):
    # requests CaseInsensitiveDict collapses; use raw headers getlist if available
    return flash_from(r)

def request_compare(sess, actor, method, path, fields, headers, raw_body, sub_expected=False, html_expected=False):
    results = {}
    bodies = {}
    for s in "ab":
        cl = sess[s][actor]
        h = dict(headers)
        body = None
        if raw_body is not None:
            body = raw_body
        elif fields is not None:
            pairs = []
            for k, vs in fields:
                if isinstance(vs, list):
                    for v in vs: pairs.append((k, v))
                else: pairs.append((k, vs))
            body = urllib.parse.urlencode(pairs).encode()
            h.setdefault("Content-Type", "application/x-www-form-urlencoded")
        try:
            r = cl.request(method, f"http://127.0.0.1:{PORT[s]}{path}", data=body, headers=h, allow_redirects=False, timeout=10)
        except Exception as e:
            results[s] = ("EXC", str(e))
            continue
        results[s] = r
        bodies[s] = r.content
    # status/header/body compare
    diffs = []
    a, b = results["a"], results["b"]
    if isinstance(a, tuple) or isinstance(b, tuple):
        if a != b:
            return [f"exception mismatch: A={a if isinstance(a, tuple) else a.status_code} B={b if isinstance(b, tuple) else b.status_code}"], results
    if a.status_code != b.status_code:
        diffs.append(f"status A={a.status_code} B={b.status_code}")
    la = a.headers.get("location"); lb = b.headers.get("location")
    if la != lb: diffs.append(f"location A={la!r} B={lb!r}")
    fa = flash_from(a); fb = flash_from(b)
    if fa != fb: diffs.append(f"flash A={fa} B={fb}")
    # compare other headers except content-length/date for html expected
    def headers_norm(r):
        out = []
        for k, v in r.raw.headers.items():
            lk = k.lower()
            if lk in ("content-length", "date", "connection", "transfer-encoding"): continue
            if lk == "set-cookie":
                if v.startswith("recipe_session="): continue
            out.append((lk, v))
        return sorted(out)
    if not html_expected and not sub_expected:
        ha, hb = headers_norm(a), headers_norm(b)
        if ha != hb: diffs.append(f"headers differ A={ha} B={hb}")
    if not html_expected and not sub_expected:
        if bodies.get("a") != bodies.get("b"):
            # compare clipped text
            da = bodies["a"].decode("utf-8", "replace"); dbv = bodies["b"].decode("utf-8", "replace")
            i = 0
            while i < min(len(da), len(dbv)) and da[i] == dbv[i]: i += 1
            diffs.append(f"body differs at {i}: A={da[max(0,i-60):i+120]!r} B={dbv[max(0,i-60):i+120]!r}")
    elif html_expected or sub_expected:
        # content-type sanity
        if a.headers.get("content-type") != b.headers.get("content-type"):
            diffs.append(f"content-type A={a.headers.get('content-type')} B={b.headers.get('content-type')}")
    return diffs, results

def encode_fields(pairs):
    return urllib.parse.urlencode(pairs)

def main():
    N = int(sys.argv[1]) if len(sys.argv) > 1 else 3000
    SEED = int(sys.argv[2]) if len(sys.argv) > 2 else 20261224
    rng = random.Random(SEED)
    log = open(f"{ROOT}/fuzz-log.txt", "w")
    anomalies = open(f"{ROOT}/fuzz-anomalies.txt", "w")
    sub_notes = open(f"{ROOT}/fuzz-subscription.txt", "w")

    def out(f, s):
        f.write(s + "\n"); f.flush()

    preset_keys = ["openai","anthropic","google","mistral","deepseek","openrouter","groq","together","fireworks","cerebras","xai","custom-openai","custom-anthropic"]
    urls = [
        "http://127.0.0.1:1/v1", "http://localhost:1/v1", "http://[::1]:1/v1", "http://127.0.0.1:1",
        "http://user@127.0.0.1:1/v1", "http://user:pass@127.0.0.1:1/v1",
        "http://127.0.0.1:1/v1/", "http://127.0.0.1:1/v1///", "http://127.0.0.1:1/v1/../a",
        "http://127.0.0.1:1/v1?x=1#f", "http://127.0.0.1:1/a%20b?q=^", "http://127.0.0.1:1/?^",
        "ftp://example.com/v1", "file:///etc/passwd", "javascript:alert(1)", "//example.com/v1",
        "http://", "https://", "http:///v1", "http://?", "http://#", "http://exa mple.com/v1",
        " https://127.0.0.1:1/v1 ", "\thttp://127.0.0.1:1/v1\n", "HTTP://127.0.0.1:1/v1",
        "http://example.com%2f@evil.com/v1", "http://example.com\\@evil.com/v1", "http://[::1]:99999/v1",
        "http://127.0.0.1:65536/v1", "http://127.0.0.1:0/v1", "http://127.0.0.1:abc/v1",
        "", "   ", "http://127.0.0.1", "http://127.0.0.1/", "http://localhost",
    ]
    keys = ["", "sk-key-1234", "x"*4095, "x"*4096, "x"*4097, "key with space", "a\nb", "a\rb", "a\tb",
            "sk-ünicode-1234", "sk-\u0001ctl-1234", "sk-<script>alert(1)</script>", "sk-with\"quote'",
            "  sk-trimmed-1234  ", "x"*70000]
    models = ["", "llama3.3", "model-x", "a b", "m"*300, "m"*5000, "ümlaut", "<script>"]
    providers_weird = ["", "missing", "pi", "claude", "openai", "openrouter", "custom-openai", "custom-anthropic",
                       "x"*300, "ünicode", "openai\x00", "bob-ep", ALICE_EP, "..", "/etc/passwd"]
    search_providers = ["brave","exa","tavily","perplexity","google","", "missing", "ünicode", "x"*300]
    search_keys = ["", "brave-key-1234", "key with space", "k", "x"*4095, "x"*4096, "x"*4097, "a\nb", "ünicode", "  pad  ", "x"*70000]
    efforts = ["", "low", "medium", "high", "xhigh", "max", "bogus", "ünicode", "x"*300]
    systems = ["metric","imperial","source","", "bogus", "metric ", "METRIC", "ünicode"]
    engines = ["embeddings","bm25","shared","", "bogus", "ünicode", "x"*300]

    # route table: (method, path, fields-builder)
    def with_id(ids):
        return ids[rng.randrange(len(ids))]

    def build(actor, idx, side_eps=None):
        # returns method,path,pairs,headers,raw_body,flags(sub, html)
        kind = rng.random()
        if kind < 0.06:
            method = "GET"
            path = rng.choice(["/settings", "/onboarding", "/onboarding/api-key", "/settings/display",
                               "/settings/models"])
            if path == "/settings/models" and rng.random() > 0.05:
                path = rng.choice(["/settings", "/onboarding", "/onboarding/api-key", "/settings/display"])
            if path == "/settings/models":
                prov = rng.choice([ALICE_EP, "@own", "@other", "missing", "", "x"*200, "ünicode"])
                path += "?provider=" + urllib.parse.quote(prov, safe="@")
            sub = False
            html = path in ("/settings", "/onboarding", "/onboarding/api-key")
            return method, path, None, {}, None, sub, html
        method = "POST"
        route = rng.choices(
            ["/settings","/settings/media-cleaner","/settings/step-moments","/settings/measurements",
             "/settings/recipe-chat","/settings/web-search","/settings/web-search/delete","/settings/search-engine",
             "/settings/endpoints","/settings/endpoints/{id}/delete","/settings/endpoints/{id}/check",
             "/onboarding/endpoint","/onboarding/skip","/onboarding/complete","/settings/onboarding/restart",
             "/settings/display"],
            weights=[18,6,5,5,5,7,3,5,15,5,0.3,15,3,3,4,6])[0]
        pairs = []
        headers = {}
        if rng.random() < 0.35:
            headers["HX-Request"] = "true"
        if rng.random() < 0.08:
            headers["Origin"] = "http://evil.example"
            headers["Sec-Fetch-Site"] = "cross-site"
        if route == "/settings":
            prov = rng.choice(providers_weird + ["@alice", "@own", "@own", "@own"])
            pairs.append(("provider", prov))
            if prov in ("pi", "claude"):
                pairs.append(("reasoning_effort", "bogus"))
            elif rng.random() < 0.8: pairs.append(("reasoning_effort", rng.choice(efforts)))
            if rng.random() < 0.4: pairs.append(("endpoint_model", rng.choice(models)))
            if rng.random() < 0.4: pairs.append(("endpoint_model_for", rng.choice([prov, "other", "", "x"*100])))
            if rng.random() < 0.02:
                pairs = [("provider", "missing"), ("provider", "missing")]
        elif route == "/settings/media-cleaner":
            prov = rng.choice([p for p in providers_weird if p not in ("pi","claude")] + ["@alice", "@own", ""])
            pairs.append(("provider", prov))
            pairs.append(("model", rng.choice(models)))
        elif route in ("/settings/step-moments", "/settings/recipe-chat"):
            r = rng.random()
            if r < 0.45: pairs.append(("enabled", "on"))
            elif r < 0.7: pairs.append(("enabled", "off"))
            elif r < 0.8: pairs.append(("enabled", ""))
            elif r < 0.9: pairs.append(("other", "dup-safe"))
            elif r < 0.95: pairs.append(("other", "x"))
            else: pairs.append(("enabled", "x"*5000))
        elif route == "/settings/measurements":
            sysv = rng.choice(systems)
            if rng.random() < 0.05: pairs.append(("system", ["bogus", "bogus2"]))
            elif rng.random() < 0.08: pairs.append(("system", "x"*5000))
            else: pairs.append(("system", sysv))
        elif route == "/settings/web-search":
            pairs.append(("provider", rng.choice(search_providers)))
            if rng.random() < 0.9: pairs.append(("api_key", rng.choice(search_keys)))
        elif route == "/settings/web-search/delete":
            if rng.random() < 0.3: pairs.append(("x", "y"))
        elif route == "/settings/search-engine":
            eng = rng.choice(engines)
            if rng.random() < 0.05: pairs.append(("engine", ["bogus", "bogus2"]))
            else: pairs.append(("engine", eng))
        elif route in ("/settings/endpoints", "/onboarding/endpoint"):
            prov = rng.choice(preset_keys + ["", "missing", "pi", "claude", "x"*300, "ünicode"])
            pairs.append(("provider", prov))
            if rng.random() < 0.8: pairs.append(("base_url", rng.choice(urls)))
            if rng.random() < 0.85: pairs.append(("api_key", rng.choice(keys)))
            if rng.random() < 0.5: pairs.append(("model", rng.choice(models)))
            if route == "/onboarding/endpoint":
                # force invalid-provider custom server sometimes to stay on page
                if rng.random() < 0.3:
                    pairs.append(("provider", "custom-openai"))
        elif route in ("/settings/endpoints/{id}/delete", "/settings/endpoints/{id}/check"):
            idkind = rng.choice(["own","alice","fixture_foreign","missing","empty","weird"])
            if idkind == "own": idv = "@own"
            elif idkind == "alice": idv = "@alice"
            elif idkind == "fixture_foreign": idv = ALICE_EP
            elif idkind == "missing": idv = "missing-id"
            elif idkind == "empty": idv = ""
            else: idv = rng.choice(["../"+ALICE_EP, ALICE_EP+"%00", "x"*400, "ünicode", "' OR 1=1 --"])
            route = route.replace("{id}", urllib.parse.quote(idv, safe="@"))
        elif route in ("/onboarding/skip", "/onboarding/complete", "/settings/onboarding/restart"):
            if rng.random() < 0.3: pairs.append(("x","y"))
        elif route == "/settings/display":
            mode = rng.choice(["auto","eink","colour","bogus","", "auto ","ünicode"])
            if rng.random() < 0.05: pairs.append(("mode", ["bogus", "bogus2"]))
            else: pairs.append(("mode", mode))
        # occasional hostile raw content-type/body
        raw_body = None
        if rng.random() < 0.02:
            headers["Content-Type"] = rng.choice(["application/json","text/plain","multipart/form-data","application/x-www-form-urlencoded; charset=utf-8"])
            raw_body = b"provider=a&provider=b&enabled=on"
            pairs = None
        if rng.random() < 0.005:
            pairs = [("provider", "a" * 66000)]
            raw_body = None
        sub = False
        if route in ("/settings", "/settings/media-cleaner"):
            hit = [v for k, v in (pairs or []) if k == "provider" and isinstance(v, str) and v in ("pi","claude")]
            if hit: sub = True
        if route == "/settings/models" and sub: pass
        html = route == "/onboarding/endpoint"
        # subscription models GET marked in caller
        return method, route, pairs, headers, raw_body, sub, html

    total = 0
    diffs_count = 0
    sub_count = 0
    expected_html_diffs = 0
    resets = 0
    accepted_f6 = 0
    anomalies_summary = []
    for name in ("fuzz-log.txt", "fuzz-anomalies.txt", "fuzz-subscription.txt", "fuzz-duplicates.txt"):
        open(f"{ROOT}/{name}", "w").close()
    # do batches of 120 requests with fresh fixture
    batch_size = 500
    while total < N:
        reset(); resets += 1
        sess = login_all()
        _, eps = read_db("a")
        _, epsb = read_db("b")
        snap = {"a": read_db("a")[0], "b": read_db("b")[0]}
        n = min(batch_size, N - total)
        for j in range(n):
            idx = total + j
            actor = rng.choices(["guest","alice","bob","carol"], weights=[15,35,35,15])[0]
            method, path, pairs, headers, raw_body, sub, html = build(actor, idx)
            # resolve @own/@alice and ids; path already encodes; handle query models and route ids separately
            def resolve_for(side, actor):
                # get current endpoint ids dedup from db
                con = sqlite3.connect(f"file:{DB[side]}?mode=ro", uri=True, timeout=5)
                con.execute("PRAGMA busy_timeout=3000")
                ep_rows = con.execute("select id,user_id,spec,base_url from ai_endpoints order by rowid").fetchall()
                con.close()
                probing = ("/check" in path) or ("/settings/models" in path)
                def safe(r):
                    if not probing: return True
                    if r[0] == ALICE_EP: return True
                    if r[3] == "": return True
                    return r[3].startswith(("http://127.0.0.1", "http://localhost", "http://[::1]", "https://127.0.0.1"))
                ep_rows = [r for r in ep_rows if safe(r)]
                own = [r[0] for r in ep_rows if r[1] == USERS.get(actor, ("",))[0]]
                alice = [r[0] for r in ep_rows if r[1] == ALICE_ID]
                latest = lambda xs: xs[-1] if xs else ""
                def rep(v):
                    if not isinstance(v, str): return v
                    return (v.replace("@own", latest(own))
                             .replace("@alice", latest(alice))
                             .replace("@other", (latest([r[0] for r in ep_rows if r[1] != USERS.get(actor, ("",))[0]]) or "missing")))
                p2 = path
                if "%40" in p2 or "@" in p2:
                    # path may contain quoted @own etc
                    p2 = p2.replace("%40own", latest(own)).replace("@own", latest(own))
                    p2 = p2.replace("%40alice", latest(alice)).replace("@alice", latest(alice))
                pairs2 = [(k, [rep(x) for x in v] if isinstance(v, list) else rep(v)) for k, v in pairs] if pairs is not None else None
                return p2, pairs2
            pa, fa = resolve_for("a", actor)
            pb, fb = resolve_for("b", actor)
            def f6_path(pth):
                m = re.match(r'^/settings/endpoints/(.*)/(?:delete|check)$', pth)
                if not m:
                    return False
                rid = urllib.parse.unquote(m.group(1))
                return rid == "" or "/" in rid
            empty_id_path = f6_path(pa) or f6_path(pb)
            # For side-specific paths / resolution, send separately and compare
            results = {}
            bodies = {}
            for s, pth, fl in (("a", pa, fa), ("b", pb, fb)):
                cl = sess[s][actor]
                hh = dict(headers)
                body = None
                if raw_body is not None:
                    body = raw_body
                elif fl is not None:
                    pairs2 = []
                    for k, vs in fl:
                        if isinstance(vs, list):
                            for v in vs: pairs2.append((k, v))
                        else: pairs2.append((k, vs))
                    body = urllib.parse.urlencode(pairs2).encode()
                    hh.setdefault("Content-Type", "application/x-www-form-urlencoded")
                try:
                    r = cl.request(method, f"http://127.0.0.1:{PORT[s]}{pth}", data=body, headers=hh, allow_redirects=False, timeout=10)
                    results[s] = r; bodies[s] = r.content
                except Exception as e:
                    results[s] = ("EXC", str(e))
            sub_req = sub or ("/settings/models" in path and any(x in path for x in ("provider=pi","provider=claude")))
            dif = []
            a, b = results["a"], results["b"]
            if isinstance(a, tuple) or isinstance(b, tuple):
                if a != b: dif.append(f"exception A={a} B={b}")
            else:
                if a.status_code != b.status_code: dif.append(f"status A={a.status_code} B={b.status_code}")
                la, lb = a.headers.get("location"), b.headers.get("location")
                if la != lb: dif.append(f"location A={la!r} B={lb!r}")
                if path.startswith("/settings/endpoints/") and "/delete" in path or "/check" in path:
                    pass
                fa_, fb_ = flash_from(a), flash_from(b)
                if fa_ != fb_: dif.append(f"flash A={fa_} B={fb_}")
                def sc_list(r):
                    h = r.raw.headers
                    if hasattr(h, "getlist"):
                        return h.getlist("Set-Cookie") or []
                    v = h.get("Set-Cookie")
                    return [v] if v else []
                def hn(r):
                    o=[]
                    h=r.raw.headers
                    keys = set(k.lower() for k in h.keys())
                    for lk in keys:
                        if lk in ("content-length","date","connection","transfer-encoding"): continue
                        if lk=="set-cookie":
                            for v in sc_list(r):
                                if v.startswith("recipe_session="): continue
                                o.append(("set-cookie", v))
                            continue
                        for v in (h.getlist(lk) if hasattr(h,"getlist") else [h.get(lk)]):
                            o.append((lk, v))
                    return sorted(o)
                if not sub_req:
                    if hn(a) != hn(b): dif.append(f"headers A={hn(a)} B={hn(b)}")
                if not html and not sub_req:
                    if bodies.get("a") != bodies.get("b"):
                        da = bodies["a"].decode("utf-8","replace"); dbv = bodies["b"].decode("utf-8","replace")
                        i=0
                        while i < min(len(da),len(dbv)) and da[i]==dbv[i]: i+=1
                        dif.append(f"body at {i}: A={da[max(0,i-80):i+160]!r} B={dbv[max(0,i-80):i+180]!r}")
                elif html or sub_req:
                    # ensure no 5xx mismatch; compare content type
                    if a.headers.get("content-type") != b.headers.get("content-type"):
                        dif.append(f"ctype A={a.headers.get('content-type')} B={b.headers.get('content-type')}")
            # read DB both
            try:
                sa, _ = read_db("a"); sb, _ = read_db("b")
            except Exception as e:
                sa = sb = f"ERR {e}"
            dbd = diff_db(sa, sb)
            if dbd:
                dif.append("DB " + dbd.replace("\n", " | ")[:2000])
            need_reset = False
            dup_known = (not isinstance(a, tuple) and a.status_code == 422 and b"Failed to deserialize form body: duplicate field" in bodies.get("a", b""))
            if dif:
                diffs_count += 1
                if empty_id_path:
                    kind = "F6"
                else:
                    kind = "DUP" if dup_known else ("SUB" if sub_req else ("HTML" if html else "REAL"))
                has_db = any(d.startswith("DB ") for d in dif)
                if kind == "SUB" and has_db:
                    need_reset = True
                if kind == "REAL" and has_db and not empty_id_path:
                    need_reset = True
                if kind == "HTML" and has_db:
                    need_reset = True
                if kind in ("DUP", "F6"):
                    if kind == "DUP":
                        out(open(f"{ROOT}/fuzz-duplicates.txt","a"), f"[{idx}] {actor} {method} {fmtv(path)} form={fmtv(fl)}: " + fmtv(dif[:3]))
                    else:
                        accepted_f6 += 1
                        # Rust's matched route sets a flash cookie where Blood's empty
                        # 404 does not; drop it so later responses compare the same jar.
                        sess["a"][actor].cookies.pop("recipe_flash", None)
                        sess["b"][actor].cookies.pop("recipe_flash", None)
                elif kind == "DUP":
                    pass
                elif kind == "SUB":
                    sub_count += 1
                    out(sub_notes, f"[{idx}] {actor} {method} {fmtv(path)} form={fmtv(fl)} flags={sub_req},{html}\n  " + fmtv(dif[:8]))
                elif kind == "HTML":
                    expected_html_diffs += 1
                    # Only record if status or DB differs (headers ignored by design)
                    if any(d.startswith(("status","location","flash","DB","headers","ctype","exception")) for d in dif):
                        out(anomalies, f"[{idx}] {actor} {method} {fmtv(path)} form={fmtv(fl)} HTML-STATUS/DB-DIFF: " + fmtv(dif[:8]))
                        anomalies_summary.append((idx, path, dif))
                else:
                    out(anomalies, f"[{idx}] {actor} {method} {fmtv(path)} form={fmtv(fl)}\n  " + fmtv(dif[:8]))
                    anomalies_summary.append((idx, path, dif))
            total += 1
            if need_reset:
                resets += 1
                reset(); sess = login_all()
            if total % 200 == 0:
                print(f"{total}/{N} requests, anomalies={len(anomalies_summary)} sub={sub_count} html_status_diffs={expected_html_diffs} resets={resets}", flush=True)
        print(f"batch done total={total} anomalies={len(anomalies_summary)}", flush=True)
    out(log, f"TOTAL={total} anomalies={len(anomalies_summary)} accepted_f6={accepted_f6} sub={sub_count} html={expected_html_diffs} resets={resets}")
    print(open(f"{ROOT}/fuzz-log.txt").read())
    for s in "ab": stop_side(s)

if __name__ == "__main__":
    main()
