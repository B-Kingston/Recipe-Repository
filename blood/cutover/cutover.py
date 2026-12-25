#!/usr/bin/env python3
"""Move the recipe app to another image without losing a recipe, or go back.

  cutover.py switch --step step1 --image IMAGE [--really]
  cutover.py back   --step step2 [--old-data] [--really]
  cutover.py recover            finish an interrupted switch: return to the old app
  cutover.py status

Without --really nothing is stopped or changed: the steps "check" and "trial"
run, the trial on a copy of the data. See README.md in this folder.

Exit codes: 0 done; 1 refused, the app was not touched; 2 failed and returned
to the old app and data; 3 failed and needs a person (it says what to do).
"""
import argparse
import ctypes
import datetime
import fcntl
import hashlib
import json
import os
import secrets
import shutil
import signal
import sqlite3
import subprocess
import sys
import time
import urllib.request

import fingerprint
import pages

HERE = os.path.dirname(os.path.abspath(__file__))
LIVE = "recipe-repository"
DB = "/data/recipes.sqlite3"
MIGRATIONS = ("100",)
USER = "10001"
GB = 1 << 30

# In the helper container: copy the database to stdout, its SHA-256 to stderr.
# /data is mounted read-only. A running app's file goes through SQLite's online
# backup; a stopped app's files are copied first, so a leftover WAL is applied
# to the copy and never to the original.
SNAPSHOT = r"""
import hashlib, os, shutil, sqlite3, sys
src = "/data/recipes.sqlite3"
if sys.argv[1] == "stopped":
    os.mkdir("/tmp/c")
    for end in ("", "-wal", "-journal"):
        if os.path.exists(src + end):
            shutil.copyfile(src + end, "/tmp/c/db" + end)
    con = sqlite3.connect("/tmp/c/db", timeout=30)
else:
    con = sqlite3.connect("file:" + src + "?mode=ro", uri=True, timeout=30)
con.execute("SELECT count(*) FROM recipes").fetchone()
out = sqlite3.connect("/tmp/out")
con.backup(out)
out.close()
if os.path.exists("/tmp/out-wal") and os.path.getsize("/tmp/out-wal"):
    sys.exit("snapshot has a WAL")
h = hashlib.sha256()
with open("/tmp/out", "rb") as f:
    while part := f.read(1 << 20):
        h.update(part)
        sys.stdout.buffer.write(part)
sys.stdout.buffer.flush()
print("sha256=" + h.hexdigest(), file=sys.stderr)
"""

# Store stdin as /data/NAME; the name appears only when the file is whole.
PUT = r"""
import hashlib, os, sys
name, want = sys.argv[1:]
tmp = "/data/" + name + ".part"
h = hashlib.sha256()
try:
    with open(tmp, "wb") as f:
        os.fchmod(f.fileno(), 0o600)
        while part := sys.stdin.buffer.read(1 << 20):
            h.update(part)
            f.write(part)
        f.flush()
        os.fsync(f.fileno())
    with open(tmp, "rb") as f:
        back = hashlib.sha256(f.read()).hexdigest()
    if h.hexdigest() != want or back != want:
        sys.exit("the stored copy differs from the original")
except BaseException:
    if os.path.exists(tmp):
        os.unlink(tmp)
    raise
os.rename(tmp, "/data/" + name)
fd = os.open("/data", os.O_RDONLY); os.fsync(fd)
"""

# Make /data/NAME the database. What was there is renamed, never deleted. The
# aside step comes first and moves the log files with their database, so no
# foreign WAL can ever be applied to the restored file.
INSTALL = r"""
import hashlib, os, shutil, sys
name, want, aside = sys.argv[1:]
db = "/data/recipes.sqlite3"
def sha(p):
    with open(p, "rb") as f:
        return hashlib.sha256(f.read()).hexdigest()
if sha("/data/" + name) != want:
    sys.exit("the kept copy in the volume is damaged")
for end in ("-wal", "-shm", "-journal", ""):
    if os.path.exists(db + end):
        os.rename(db + end, "/data/" + aside + end)
try:
    shutil.copyfile("/data/" + name, db + ".part")
    os.chmod(db + ".part", 0o600)
    fd = os.open(db + ".part", os.O_RDWR); os.fsync(fd); os.close(fd)
    if sha(db + ".part") != want:
        raise OSError("copy differs")
    os.rename(db + ".part", db)
except OSError as e:
    # Disk full: use the kept copy itself. Another one is outside the volume.
    if os.path.exists(db + ".part"):
        os.unlink(db + ".part")
    os.rename("/data/" + name, db)
    print("used the kept copy itself: " + type(e).__name__)
fd = os.open("/data", os.O_RDONLY); os.fsync(fd)
"""

SPACE = r"""
import os
s = os.statvfs("/data")
print(s.f_bavail * s.f_frsize, os.path.getsize("/data/recipes.sqlite3"))
"""


class Stop(Exception):
    """A step failed."""


def say(text):
    line = f"{datetime.datetime.now():%H:%M:%S} {text}"
    try:
        print(line, flush=True)
    except OSError:
        pass  # the terminal is gone; the work goes on


def run(args, data=None, timeout=120, check=True, out=None):
    try:
        # Its own session: Ctrl-C reaches this script only, not docker mid-step.
        r = subprocess.run(args, input=data, timeout=timeout, start_new_session=True,
                           stdin=subprocess.DEVNULL if data is None else None,
                           stdout=out or subprocess.PIPE, stderr=subprocess.PIPE)
    except subprocess.TimeoutExpired:
        raise Stop(f"timed out after {timeout} s: {' '.join(args[:4])}") from None
    if check and r.returncode:
        tail = r.stderr.decode(errors="replace").strip().splitlines()[-1:] or ["no message"]
        raise Stop(f"{' '.join(args[:3])} failed: {tail[0][:300]}")
    return r


def text(args, **kw):
    return run(args, **kw).stdout.decode().strip()


def sha_file(path):
    with open(path, "rb") as f:
        return hashlib.file_digest(f, "sha256").hexdigest()


class Cutover:
    def __init__(self, a):
        self.a = a
        self.project = a.project
        self.dir = os.path.abspath(os.path.expanduser(a.state_dir))
        os.makedirs(self.dir, mode=0o700, exist_ok=True)
        os.chmod(self.dir, 0o700)
        self.journal_path = f"{self.dir}/journal.json"
        self.journal = None
        self.closed = f"{self.project}-cutover-closed"
        self.trial = f"{self.project}-cutover-trial"

    # ---- small parts

    def compose(self, *args, **kw):
        files = [x for f in self.a.compose_file for x in ("-f", f)]
        return run(["docker", "compose", "-p", self.project, "--project-directory",
                    self.a.compose_dir, *files, *args], **kw)

    def hook(self, phase):
        if self.a.hook:
            subprocess.run([self.a.hook, phase, str(os.getpid())], start_new_session=True)

    def write_journal(self, **changes):
        self.journal = {**(self.journal or {}), **changes}
        tmp = self.journal_path + ".part"
        with open(tmp, "w") as f:
            json.dump(self.journal, f, indent=1)
            f.flush()
            os.fsync(f.fileno())
        os.rename(tmp, self.journal_path)

    def end_journal(self, result):
        self.write_journal(result=result, ended=fingerprint.now())
        os.rename(self.journal_path, f"{self.dir}/{self.journal['stamp']}-{self.journal['step']}.json")

    def helper(self, image, volume, code, *args, write=False, data=None, out=None):
        # No tmpfs on /data here: only the named volume, read-only unless storing.
        mount = f"{volume}:/data" + ("" if write else ":ro")
        return run(["docker", "run", "--rm", "-i", "--log-driver", "none", "--network", "none",
                    "--user", USER, "-v", mount, "--entrypoint", "python3", image,
                    "-I", "-c", code, *args], data=data if data is not None else b"", out=out)

    def snapshot(self, image, volume, state, path):
        part = path + ".part"
        try:
            with open(os.open(part, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600), "wb") as f:
                r = self.helper(image, volume, SNAPSHOT, state, out=f)
                f.flush()
                os.fsync(f.fileno())
            want = r.stderr.decode().strip().rpartition("sha256=")[2]
            if sha_file(part) != want:
                raise Stop("the snapshot arrived damaged")
            os.rename(part, path)
        except OSError as e:
            raise Stop(f"cannot store the snapshot: {e.strerror}") from None
        finally:
            if os.path.exists(part):
                os.unlink(part)
        return want

    def take(self, database):
        key = fingerprint.load_key(f"{self.dir}/fingerprint.key")
        fp = fingerprint.take(database, key)
        fingerprint.save(fp, database.removesuffix(".sqlite3") + ".fingerprint.json")
        return fp

    def put(self, image, volume, path, name, sha):
        with open(path, "rb") as f:
            self.helper(image, volume, PUT, name, sha, write=True, data=f.read())

    def same(self, before, after, what):
        found = fingerprint.compare(before, after, MIGRATIONS)
        for line in fingerprint.report(found)[-41:]:
            say(f"  {what}: {line}")
        if not all(f[0] for f in found):
            raise Stop(f"{what}: the data differs")

    def inspect(self, name):
        r = run(["docker", "inspect", name], check=False)
        return json.loads(r.stdout)[0] if r.returncode == 0 else None

    def service(self):
        ids = self.compose("ps", "-a", "-q", self.a.service).stdout.decode().split()
        if len(ids) != 1:
            raise Stop(f"expected one {self.a.service} container in {self.project}, found {len(ids)}")
        return self.inspect(ids[0])

    def remove(self, container):
        if self.inspect(container):
            run(["docker", "rm", "-f", container])

    def closed_start(self, name, image, volume, env):
        """The image on a volume, with no network: nobody can reach it or be reached by it."""
        self.remove(name)
        flags = [x for e in env for x in ("-e", e)]
        run(["docker", "run", "-d", "--name", name, "--network", "none", "--log-opt", "max-size=1m",
             "-v", f"{volume}:/data", *flags, image])
        end = time.monotonic() + self.a.health_timeout
        while True:
            state = self.inspect(name)["State"]
            if not state["Running"]:
                raise Stop(f"the new app ended with code {state['ExitCode']}: {self.last_log(name)}")
            r = run(["docker", "exec", name, "/usr/local/bin/kindle-recipes", "--healthcheck"],
                    check=False, timeout=20)
            if r.returncode == 0:
                return
            if time.monotonic() > end:
                raise Stop("the new app did not become healthy")
            time.sleep(0.2)

    def last_log(self, name):
        r = run(["docker", "logs", "--tail", "3", name], check=False)
        return " / ".join((r.stdout + r.stderr).decode(errors="replace").split("\n"))[:400]

    def closed_stop(self, name):
        run(["docker", "stop", "-t", str(self.a.stop_timeout), name])

    def url(self):
        if self.a.url:
            return self.a.url
        ports = self.service()["HostConfig"]["PortBindings"].get("3000/tcp") or []
        if not ports:
            raise Stop("the service publishes no port; give --url")
        return f"http://127.0.0.1:{ports[0]['HostPort']}/healthz"

    def wait_url(self, url):
        end = time.monotonic() + self.a.health_timeout
        while time.monotonic() < end:
            try:
                with urllib.request.urlopen(url, timeout=3) as r:
                    if r.status == 200 and r.read(10) == b"ok":
                        return
            except OSError:
                pass
            time.sleep(0.1)
        raise Stop(f"no healthy answer from {url} in {self.a.health_timeout} s")

    def up(self, image_id):
        """The service with exactly this image; other services are left alone."""
        run(["docker", "tag", image_id, self.image_name])
        self.compose("up", "-d", "--no-build", "--no-deps", "--pull", "never",
                     "--force-recreate", self.a.service, timeout=180)
        if self.service()["Image"] != image_id:
            raise Stop("compose started another image")

    # ---- the steps

    def check(self, image, step):
        say(f"check: project {self.project}, new image {image}")
        live = self.service()
        if not live["State"]["Running"]:
            raise Stop("the app is not running; start it first, so that there is something to compare")
        new = self.inspect_image(image)
        self.old_id, self.new_id = live["Image"], new["Id"]
        self.image_name = live["Config"]["Image"]
        if self.image_name.startswith("sha256:") or "@" in self.image_name:
            raise Stop("the service does not run from a named image")
        if self.old_id == self.new_id:
            raise Stop("the app already runs this image")
        mounts = [m for m in live["Mounts"] if m["Destination"] == "/data"]
        if len(mounts) != 1 or mounts[0]["Type"] != "volume":
            raise Stop("/data is not one named volume")
        self.volume = mounts[0]["Name"]
        users = text(["docker", "ps", "-q", "--no-trunc", "--filter", f"volume={self.volume}"]).split()
        if self.a.hook:  # a rehearsal keeps its small test volume mounted this way
            hold = text(["docker", "ps", "-q", "--no-trunc", "--filter", f"name=^{self.project}-hold$"])
            users = [u for u in users if u != hold]
        if users != [live["Id"]]:
            raise Stop("another container uses the data volume")
        base = set(self.inspect_image(self.old_id)["Config"]["Env"])
        self.env = [e for e in live["Config"]["Env"] if e not in base]
        full = dict(e.split("=", 1) for e in live["Config"]["Env"])
        if full.get("DATABASE_URL") != "sqlite:" + DB:
            raise Stop(f"DATABASE_URL is not sqlite:{DB}")
        say("  variables set by the project: " + ", ".join(sorted(e.split("=")[0] for e in self.env)))
        self.health_url = self.url()
        self.wait_url(self.health_url)
        space = self.helper(self.old_id, self.volume, SPACE)
        free, size = map(int, space.stdout.split())
        here = shutil.disk_usage(self.dir).free
        need = max(int(self.a.min_free_gb * GB), 10 * size)
        say(f"  database {size / 1e6:.1f} MB; free: volume {free / GB:.1f} GB, backups {here / GB:.1f} GB")
        if free < need or here < need:
            raise Stop(f"less than {need / GB:.1f} GB free")
        tag = self.tag(step)
        if self.inspect(tag) and self.inspect(tag)["Id"] != self.old_id:
            say(f"  note: {tag} now names an earlier image and will be moved")

    def inspect_image(self, image):
        r = run(["docker", "image", "inspect", image], check=False)
        if r.returncode:
            raise Stop(f"no such image: {image}")
        return json.loads(r.stdout)[0]

    def tag(self, step):
        return f"{self.image_name.rpartition(':')[0] or self.image_name}:cutover-old-{step}"

    def backup(self):
        path = f"{self.dir}/{self.stamp}-{self.a.step}-before.sqlite3"
        self.snapshot(self.old_id, self.volume, "live", path)
        fp = self.take(path)
        say(f"backup: {path}")
        for line in fingerprint.summary(fp):
            if line.startswith(("account", str(len(fp["accounts"])))):
                say("  " + line)
        if any(r.get("pending") for r in fp["tables"].get("recipe_chat_messages", {"rows": {}})["rows"].values()):
            raise Stop("a chat answer is being written; try again in a minute")
        return path, fp

    def try_out(self, path, data_fp):
        """Old and new image on copies, compared by data and by every page."""
        say("trial: the new image on a copy of the data")
        results = []
        copy = f"{self.dir}/trial.sqlite3"
        try:
            shutil.copyfile(path, copy)
            os.chmod(copy, 0o600)
            tokens = []
            db = sqlite3.connect(copy)
            now = datetime.datetime.now(datetime.timezone.utc)
            for account in data_fp["accounts"]:
                tokens.append(secrets.token_urlsafe(32))
                db.execute("INSERT INTO sessions(token_hash,user_id,created_at,expires_at) VALUES(?,?,?,?)",
                           (hashlib.sha256(tokens[-1].encode()).hexdigest(), account, now.isoformat(),
                            (now + datetime.timedelta(days=30)).isoformat()))
            db.commit()
            db.close()
            before, sha = self.take(copy), sha_file(copy)
            job = json.dumps({"tokens": tokens, "paths": pages.all_paths(copy)}).encode()
            with open(pages.__file__) as f:
                code = f.read()
            for label, image in (("old", self.old_id), ("new", self.new_id)):
                self.drop_trial()
                run(["docker", "volume", "create", self.trial])
                # Docker gives an empty volume the image's /data and its owner.
                self.put(image, self.trial, copy, "recipes.sqlite3", sha)
                self.closed_start(self.trial, image, self.trial, self.env)
                shot = f"{self.dir}/trial-after.sqlite3"
                self.snapshot(self.old_id, self.trial, "live", shot)
                self.same(before, self.take(shot), f"trial, {label} image")
                r = run(["docker", "exec", "-i", self.trial, "python3", "-I", "-c", code],
                        data=job, timeout=600)
                results.append(json.loads(r.stdout))
                self.closed_stop(self.trial)
                self.snapshot(self.old_id, self.trial, "stopped", shot)
                self.same(before, self.take(shot), f"trial, {label} image, pages read and stopped")
        finally:
            self.drop_trial()
            for name in ("trial.sqlite3", "trial-after.sqlite3", "trial.fingerprint.json",
                         "trial-after.fingerprint.json"):
                if os.path.exists(f"{self.dir}/{name}"):
                    os.unlink(f"{self.dir}/{name}")
        found = pages.compare(*results)
        if self.a.save_pages:
            with open(os.open(self.a.save_pages, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600), "w") as f:
                json.dump(results, f)
        good = sum(v[0] == 200 for v in results[1].values())
        say(f"  {len(results[1])} requests, {good} answered 200; {len(found)} pages differ from the old app")
        for serious, page, what in [f for f in found if f[0]][:20]:
            say(f"  DIFFERENT: {page}: {what}")
        if any(f[0] for f in found):
            if not self.a.accept_pages:
                raise Stop("trial: the new app answers differently (--accept-pages if that is understood)")
            say("  accepted by --accept-pages")

    def drop_trial(self):
        self.remove(self.trial)
        run(["docker", "volume", "rm", "-f", self.trial])

    def switch(self, install=None):
        """install: (path, fingerprint) of another database to put in place."""
        self.stamp = f"{datetime.datetime.now():%Y%m%d-%H%M%S}"
        step = self.a.step
        self.check(self.a.image, step)
        before, before_fp = self.backup()
        if install:
            before, before_fp = install
        if not self.a.skip_trial:
            self.try_out(before, before_fp)
        if not self.a.really:
            say("dry run: all checks passed, nothing was stopped or changed. Add --really to switch.")
            return 0
        kept = f"recipes.sqlite3.before-{step}-{self.stamp}"
        run(["docker", "tag", self.old_id, self.tag(step)])
        self.write_journal(step=step, stamp=self.stamp, project=self.project, old=self.old_id,
                           new=self.new_id, image_name=self.image_name, volume=self.volume,
                           url=self.health_url, kept=kept, phase="stopping", touched=False)
        try:
            self.hook("before-stop")
            say("stop: the app is offline from now")
            self.down = time.monotonic()
            self.compose("stop", "-t", str(self.a.stop_timeout), self.a.service)
            self.hook("stopped")
            final = f"{self.dir}/{self.stamp}-{step}-final.sqlite3"
            sha = self.snapshot(self.old_id, self.volume, "stopped", final)
            final_fp = self.take(final)
            self.write_journal(final=final, final_sha=sha, phase="saved")
            self.hook("saved")
            self.put(self.old_id, self.volume, final, kept, sha)
            self.hook("kept")
            expect = final_fp
            self.write_journal(phase="new app, closed doors", touched=True)
            if install:
                path, expect = install
                name = f"recipes.sqlite3.installed-{self.stamp}"
                self.put(self.old_id, self.volume, path, name, sha_file(path))
                self.helper(self.old_id, self.volume, INSTALL, name, sha_file(path),
                            f"recipes.sqlite3.newer-{self.stamp}", write=True)
            say("start: the new app, unreachable until its data is compared")
            self.closed_start(self.closed, self.new_id, self.volume, self.env)
            self.hook("closed")
            self.closed_stop(self.closed)
            self.hook("closed-stopped")
            after = f"{self.dir}/{self.stamp}-{step}-after.sqlite3"
            self.snapshot(self.old_id, self.volume, "stopped", after)
            self.same(expect, self.take(after), "after the switch")
            free, size = map(int, self.helper(self.old_id, self.volume, SPACE).stdout.split())
            if free < 2 * size:
                raise Stop("the volume is nearly full; the new app could not save anything")
            self.remove(self.closed)
            self.write_journal(phase="opening")
            self.hook("opening")
            self.up(self.new_id)
            self.hook("opened")
            self.wait_url(self.health_url)
            offline = time.monotonic() - self.down
            self.write_journal(phase="open")
            self.hook("healthy")
            open_db = f"{self.dir}/{self.stamp}-{step}-open.sqlite3"
            self.snapshot(self.old_id, self.volume, "live", open_db)
            open_fp = self.take(open_db)
            found = [f for f in fingerprint.compare(expect, open_fp, MIGRATIONS) if not f[0]]
            lost = fingerprint.losses(expect, open_fp)
            if lost:
                raise Stop("rows vanished after opening: " + ", ".join("/".join(x) for x in lost[:20]))
            for _, table, ident, column, what in found[:20]:
                say(f"  changed since opening (use or background work): {table} {ident} {column} {what}")
            self.discard(open_db)
        except BaseException as e:
            signals(signal.SIG_IGN)
            say(f"FAILED: {type(e).__name__}: {e}")
            return self.go_back()
        signals(signal.SIG_IGN)
        self.write_journal(offline_seconds=round(offline, 1))
        self.end_journal("switched")
        say(f"done: the new app runs; offline {offline:.1f} s")
        say(f"  old image: {self.tag(step)}; old database: {final} and /data/{kept}")
        return 0

    def go_back(self):
        """Old image, old data. Works from the journal alone, any number of times."""
        j = self.journal
        self.image_name, self.volume = j["image_name"], j["volume"]
        say("return: back to the old app and its data")
        try:
            self.remove(self.closed)
            self.compose("stop", "-t", str(self.a.stop_timeout), self.a.service)
            if j["touched"]:
                kept_good = self.helper(j["old"], self.volume, KEPT_PROBE, j["kept"],
                                        j["final_sha"]).stdout.strip() == b"good"
                outside_good = os.path.exists(j["final"]) and sha_file(j["final"]) == j["final_sha"]
                if not kept_good and not outside_good:
                    raise Stop("both copies of the old database are damaged; the database was left as it is")
                newest = f"{self.dir}/{j['stamp']}-{j['step']}-failed.sqlite3"
                try:
                    self.snapshot(j["old"], self.volume, "stopped", newest)
                    say(f"  the state being left is kept: {newest}")
                    if outside_good:
                        self.only_in_newer(j["final"], newest, "exist only in that copy")
                except (Stop, OSError, fingerprint.Bad) as e:
                    say(f"  the state being left cannot be copied ({e}); its files stay in the volume")
                aside = f"recipes.sqlite3.failed-{time.time_ns()}"
                if not kept_good:
                    say("  the kept copy in the volume is missing or damaged; using the outside backup")
                    self.put(j["old"], self.volume, j["final"], j["kept"], j["final_sha"])
                r = self.helper(j["old"], self.volume, INSTALL, j["kept"], j["final_sha"], aside, write=True)
                if r.stdout:
                    say("  " + r.stdout.decode().strip())
                check = f"{self.dir}/{j['stamp']}-returned.sqlite3"
                self.snapshot(j["old"], self.volume, "stopped", check)
                if not outside_good:
                    say("  the outside backup was damaged and is replaced from the volume's copy")
                    shutil.copyfile(check, j["final"])
                    self.write_journal(final_sha=sha_file(j["final"]))
                self.same(self.take(j["final"]), self.take(check), "restored data")
                self.discard(check)
                self.write_journal(touched=False, phase="returned the data")
            self.remove(self.closed)
            self.up(j["old"])
            self.wait_url(j["url"])
            if j.get("final"):
                check = f"{self.dir}/{j['stamp']}-returned.sqlite3"
                self.snapshot(j["old"], self.volume, "live", check)
                lost = fingerprint.losses(self.take(j["final"]), self.take(check))
                self.discard(check)
                if lost:
                    raise Stop(f"{len(lost)} rows are missing after the return")
        except BaseException as e:
            say(f"THE RETURN FAILED: {type(e).__name__}: {e}")
            say(f"  Fix the cause (disk? docker?) and run: {sys.argv[0]} recover (same options)")
            say(f"  Old image {j['old']}; old database {j.get('final', 'untouched in the volume')}")
            return 3
        if hasattr(self, "down"):
            say(f"  offline {time.monotonic() - self.down:.1f} s")
        self.end_journal("returned")
        say("returned: the old app runs with the old data; nothing was lost")
        return 2

    def back(self):
        name = self.service()["Config"]["Image"]
        self.a.image = f"{name.rpartition(':')[0] or name}:cutover-old-{self.a.step}"
        done = self.a.step
        install = None
        if self.a.old_data:
            records = sorted(f for f in os.listdir(self.dir) if f.endswith(f"-{done}.json"))
            good = [r for r in (json.load(open(f"{self.dir}/{f}")) for f in records)
                    if r.get("result") == "switched" and r["project"] == self.project and r["step"] == done]
            if not good:
                raise Stop(f"no finished {done} in {self.dir}")
            path = good[-1]["final"]
            if sha_file(path) != good[-1]["final_sha"]:
                raise Stop("the old database is damaged")
            install = (path, self.take(path))
            now = f"{self.dir}/now.sqlite3"
            live = self.service()
            volume = next(m["Name"] for m in live["Mounts"] if m["Destination"] == "/data")
            self.snapshot(live["Image"], volume, "live", now)
            say(f"back with OLD data: what was made since {done} will be missing in the app")
            self.only_in_newer(path, now, "will exist only in the kept newer database")
            self.discard(now)
        self.a.step = "back-" + done
        return self.switch(install)

    def only_in_newer(self, old, new, what):
        found = fingerprint.compare(self.take(old), self.take(new), MIGRATIONS)
        rows = sorted({(t, i) for ok, t, i, _, _ in found if not ok and t in fingerprint.LEDGER})
        say(f"  {len(rows)} new or changed recipes, versions, notes, chat messages or accounts {what}")
        for table, ident in rows:
            say(f"    {table} {ident}")

    def discard(self, database):
        for path in (database, database.removesuffix(".sqlite3") + ".fingerprint.json"):
            if os.path.exists(path):
                os.unlink(path)

    def recover(self):
        if not os.path.exists(self.journal_path):
            say("nothing to recover: no switch was interrupted")
            return 0
        with open(self.journal_path) as f:
            self.journal = json.load(f)
        if self.journal["project"] != self.project:
            raise Stop("the interrupted switch belongs to project " + self.journal["project"])
        say(f"an interrupted switch: {self.journal['step']}, phase {self.journal['phase']}")
        j = self.journal
        if j["phase"] in ("opening", "open"):
            # Its data was compared before the doors opened, and people may have
            # used it since: a running new app is kept, never rolled back here.
            try:
                if self.service()["Image"] == j["new"]:
                    self.wait_url(j["url"])
                    self.end_journal("switched")
                    say("the new app was already open and is healthy: the switch counts as done")
                    return 0
            except Stop as e:
                say(f"  the new app does not run: {e}")
        return self.go_back()

    def status(self):
        live = self.service()
        say(f"{live['Config']['Image']} {live['Image'][:19]} {live['State']['Status']}")
        say("interrupted switch: run recover" if os.path.exists(self.journal_path) else "no open switch")
        return 0


# Is the kept copy whole? (read-only)
KEPT_PROBE = r"""
import hashlib, os, sys
p = "/data/" + sys.argv[1]
print("good" if os.path.exists(p) and hashlib.sha256(open(p, "rb").read()).hexdigest() == sys.argv[2] else "bad")
"""


def signals(action):
    for s in (signal.SIGINT, signal.SIGTERM, signal.SIGHUP):
        signal.signal(s, action)


def interrupted(number, _frame):
    raise Stop(f"interrupted by {signal.Signals(number).name}")


def guarded(c, work):
    """Do the work in a child. If the child is killed outright, return from here."""
    # Docker commands of a killed child become children of this process, so that
    # the return can wait for them: a late one must not start the new app again.
    ctypes.CDLL(None).prctl(36, 1, 0, 0, 0)  # PR_SET_CHILD_SUBREAPER
    child = os.fork()
    if child == 0:
        os.setsid()
        signals(interrupted)
        code = 3
        try:
            code = attempt(work)
        finally:
            sys.stdout.flush()
            os._exit(code)
    signals(lambda n, _f: os.kill(child, n))
    _, status = os.waitpid(child, 0)
    signals(signal.SIG_IGN)
    if os.WIFEXITED(status):
        return os.WEXITSTATUS(status)
    say(f"the switch was killed by signal {os.WTERMSIG(status)}")
    end = time.monotonic() + 60
    while time.monotonic() < end:
        try:
            if os.waitpid(-1, os.WNOHANG)[0] == 0:
                time.sleep(0.1)
        except ChildProcessError:
            break
    if os.path.exists(c.journal_path):
        return attempt(c.recover)
    c.drop_trial()
    return 1


def attempt(work):
    try:
        return work()
    except (Stop, fingerprint.Bad, OSError, ValueError, sqlite3.Error) as e:
        say(f"refused: {e}")
        return 1


def main():
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("command", choices=("switch", "back", "recover", "status"))
    p.add_argument("--step", help="name of the switch: step1, step2")
    p.add_argument("--image", help="the new image")
    p.add_argument("--really", action="store_true", help="switch for real")
    p.add_argument("--accept-pages", action="store_true",
                   help="switch although the trial's pages differ; differing data always refuses")
    p.add_argument("--old-data", action="store_true",
                   help="back: also return to the database as it was before the step")
    p.add_argument("--project", default=LIVE)
    p.add_argument("--service", default="recipes")
    p.add_argument("--compose-dir", default=os.path.expanduser("~/Recipe-Repository"))
    p.add_argument("--compose-file", action="append", default=[])
    p.add_argument("--state-dir", default="~/recipe-backups/cutover")
    p.add_argument("--url", help="health address; default: the published port of this machine")
    p.add_argument("--health-timeout", type=int, default=120)
    p.add_argument("--stop-timeout", type=int, default=10)
    p.add_argument("--min-free-gb", type=float, default=2)
    p.add_argument("--save-pages", help=argparse.SUPPRESS)
    p.add_argument("--hook", help=argparse.SUPPRESS)  # rehearsals: run at every phase
    p.add_argument("--skip-trial", action="store_true", help=argparse.SUPPRESS)
    a = p.parse_args()
    if a.command in ("switch", "back") and not a.step:
        p.error("--step is needed")
    if a.command == "switch" and not a.image:
        p.error("--image is needed")
    if a.step and not a.step.replace("-", "").isalnum():
        p.error("--step: letters, digits and - only")
    if (a.hook or a.skip_trial) and a.project == LIVE:
        p.error("--hook and --skip-trial are for rehearsals")
    a.compose_file = a.compose_file or [f"{a.compose_dir}/compose.yaml"]
    c = Cutover(a)
    lock = open(f"{c.dir}/lock", "w")
    try:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
    except BlockingIOError:
        say("another cutover is running")
        return 1
    if a.command == "status":
        return attempt(c.status)
    if a.command == "recover":
        signals(signal.SIG_IGN)
        return attempt(c.recover)
    if os.path.exists(c.journal_path):
        say("an earlier switch was interrupted; run recover first")
        return 1
    return guarded(c, c.back if a.command == "back" else lambda: c.switch())


if __name__ == "__main__":
    sys.exit(main())
