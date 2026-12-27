#!/usr/bin/env python3
"""Kill mode_backup after every step from placing a backup to rotation, then start again."""
import glob
import json
import os
import shutil
import sqlite3
import subprocess
import sys

ROOT, WORK = sys.argv[1], sys.argv[2]
SCRIPT = os.path.join(ROOT, "pi", "backup-db.py")
RUNNER = os.path.join(WORK, "crash_runner.py")

RUNNER_SOURCE = r'''
import importlib.util, json, os, sys
script, db, bdir = sys.argv[1:4]
crash_at = int(os.environ.get("CRASH_AT", "-1"))
log = os.environ.get("CRASH_LOG", "")
spec = importlib.util.spec_from_file_location("bak", script)
bak = importlib.util.module_from_spec(spec)
spec.loader.exec_module(bak)
st = {"armed": False, "n": 0, "labels": []}

def hit(label):
    if st["n"] == crash_at:
        os._exit(99)
    st["n"] += 1
    st["labels"].append(label)

def wrap(mod, name):
    orig = getattr(mod, name)
    def f(*a, **k):
        r = orig(*a, **k)
        if st["armed"]:
            hit(name + ":after")
        return r
    setattr(mod, name, f)

orig_replace = os.replace
def replace(src, dst, *a, **k):
    final = os.path.basename(str(dst)).startswith("recipes-") and str(dst).endswith(".sqlite")
    r = orig_replace(src, dst, *a, **k)
    if final and not st["armed"]:
        st["armed"] = True
        hit("place-final:after")
    elif st["armed"]:
        hit("os.replace:after")
    return r
os.replace = replace

for name in ["sync_file", "sync_dir", "write_manifest", "write_state", "mark_pinned",
             "one_pin", "reconcile_comparisons", "compare_manifests", "prepare_manifests",
             "keep"]:
    wrap(bak, name)

orig_unlink = os.unlink
def unlink(path, *a, **k):
    r = orig_unlink(path, *a, **k)
    if st["armed"]:
        hit("os.unlink:after")
    return r
os.unlink = unlink

orig_chmod = os.chmod
def chmod(path, *a, **k):
    r = orig_chmod(path, *a, **k)
    if st["armed"]:
        hit("os.chmod:after")
    return r
os.chmod = chmod

orig_rotate = bak.rotate
def rotate(*a, **k):
    r = orig_rotate(*a, **k)
    if st["armed"]:
        hit("rotate:after")
        st["armed"] = False
    return r
bak.rotate = rotate

rc = bak.mode_backup(db, bdir, None, 2)
st["armed"] = False
if log:
    with open(log, "w") as f:
        json.dump(st["labels"], f)
sys.exit(rc)
'''

SCHEMA = """
CREATE TABLE users(id TEXT PRIMARY KEY);
CREATE TABLE recipes(id TEXT PRIMARY KEY,user_id TEXT,title TEXT,description TEXT,updated_at TEXT);
INSERT INTO users VALUES('u');
INSERT INTO recipes VALUES('r1','u','GOOD','','t1');
INSERT INTO recipes VALUES('r2','u','TWO','','t1');
CREATE TABLE sync_deletions(kind TEXT NOT NULL,id TEXT NOT NULL,deleted_at TEXT NOT NULL);
CREATE TABLE sync_changes(kind TEXT NOT NULL,id TEXT NOT NULL,changed_at TEXT NOT NULL);
"""


def call(cmd, env=None):
    r = subprocess.run(cmd, capture_output=True, text=True, timeout=60, env=env)
    return r.returncode, r.stdout.strip(), r.stderr.strip()


def read_backup(bdir):
    state = {}
    path = os.path.join(bdir, ".state")
    if os.path.exists(path):
        for line in open(path, encoding="utf-8"):
            if "=" in line:
                k, v = line.rstrip("\n").split("=", 1)
                state[k] = v
    manifests = {}
    for p in glob.glob(os.path.join(bdir, "recipes-*.json")):
        try:
            manifests[os.path.basename(p)] = json.load(open(p, encoding="utf-8"))
        except ValueError:
            manifests[os.path.basename(p)] = {}
    return state, manifests


def make_template(kind):
    d = os.path.join(WORK, "template-" + kind)
    db = os.path.join(d, "db.sqlite")
    bdir = os.path.join(d, "bk")
    os.makedirs(d)
    con = sqlite3.connect(db)
    con.executescript(SCHEMA)
    con.commit()
    con.close()
    code, out, err = call(["python3", "-I", SCRIPT, "backup", db, bdir])
    assert code == 0 and out.startswith("ok") and "warning:" not in err, (code, out, err)
    con = sqlite3.connect(db)
    if kind == "loss":
        con.execute("DELETE FROM recipes WHERE id='r1'")
    else:
        con.execute("UPDATE recipes SET title='OK2', updated_at='t2' WHERE id='r1'")
    con.commit()
    con.close()
    return d


def clone(src, dst):
    shutil.copytree(src, dst)
    return os.path.join(dst, "db.sqlite"), os.path.join(dst, "bk")


def check_started(kind, db, bdir, mode):
    if mode == "reconcile":
        code, out, err = call(["python3", "-I", SCRIPT, "reconcile", bdir, "--wait", "5"])
    else:
        code, out, err = call(["python3", "-I", SCRIPT, "backup", db, bdir])
    state, manifests = read_backup(bdir)
    missing = [n for n, m in manifests.items() if not isinstance(m.get("compared_with"), int)]
    pinned = [n[:-5] + ".sqlite" for n, m in manifests.items() if m.get("pinned")]
    if kind == "loss":
        pin = "recipes-000000000001.sqlite"
        pin_json = "recipes-000000000001.json"
        good = os.path.join(bdir, pin)
        con = sqlite3.connect(good)
        title = con.execute("SELECT title FROM recipes WHERE id='r1'").fetchone()
        con.close()
        assert code == 0, (code, out, err)
        assert "warning:" in err and "missing recipe ids=1 [r1]" in err, (mode, out, err)
        assert state.get("status") == "warning" and state.get("pin") == pin, state
        assert len(pinned) == 1 and pinned[0] == pin, pinned
        assert manifests.get(pin_json, {}).get("pinned") is True, manifests.get(pin_json)
        assert os.path.exists(good) and title == ("GOOD",), (good, title)
        assert not missing, missing
    else:
        assert code == 0, (code, out, err)
        assert "warning:" not in (out + err), (mode, out, err)
        assert state.get("status") == "ok" and not state.get("pin"), state
        assert not pinned and not missing, (pinned, missing)


def main():
    open(RUNNER, "w", encoding="utf-8").write(RUNNER_SOURCE)
    for kind in ("loss", "clean"):
        tpl = make_template(kind)
        trace_dir = os.path.join(WORK, "trace-" + kind)
        tdb, tbdir = clone(tpl, trace_dir)
        log = os.path.join(WORK, "steps-" + kind + ".json")
        env = dict(os.environ, CRASH_AT="-1", CRASH_LOG=log)
        code, out, err = call(["python3", RUNNER, SCRIPT, tdb, tbdir], env=env)
        assert code == 0, (kind, code, out, err)
        labels = json.load(open(log, encoding="utf-8"))
        assert labels and labels[0] == "place-final:after", labels
        for step in range(len(labels)):
            crash_dir = os.path.join(WORK, "crash-%s-%d" % (kind, step))
            cdb, cbdir = clone(tpl, crash_dir)
            env = dict(os.environ, CRASH_AT=str(step))
            code, out, err = call(["python3", RUNNER, SCRIPT, cdb, cbdir], env=env)
            assert code == 99, (kind, step, labels[step], code, out, err)
            for mode in ("reconcile", "backup"):
                start_dir = os.path.join(WORK, "start-%s-%d-%s" % (kind, step, mode))
                sdb, sbdir = clone(crash_dir, start_dir)
                try:
                    check_started(kind, sdb, sbdir, mode)
                except AssertionError as e:
                    raise AssertionError((kind, step, labels[step], mode, e))
                shutil.rmtree(start_dir)
            shutil.rmtree(crash_dir)
        shutil.rmtree(trace_dir)
    print("backup crash steps ok")


if __name__ == "__main__":
    main()
