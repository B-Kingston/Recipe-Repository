#!/usr/bin/env python3
"""Exercises the README restore recipe: restore an older snapshot, warn, then accept."""
import glob
import json
import os
import shutil
import sqlite3
import subprocess
import sys

ROOT, WORK = sys.argv[1], sys.argv[2]
SCRIPT = os.path.join(ROOT, "pi", "backup-db.py")
DB = os.path.join(WORK, "recipes.sqlite3")
BACKUPS = os.path.join(WORK, "backups")


def run(db, sql):
    con = sqlite3.connect(db)
    con.executescript(sql)
    con.commit()
    con.close()


def call(*args, offset=0):
    code = ("import runpy,sys,time; o=float(sys.argv.pop(1)); t=time.time;"
            "time.time=lambda:t()+o; sys.argv=sys.argv[1:];"
            "runpy.run_path(sys.argv[0], run_name='__main__')")
    r = subprocess.run(["python3", "-I", "-c", code, str(offset), SCRIPT, *args],
                       capture_output=True, text=True, timeout=120)
    return r.returncode, r.stdout.strip(), r.stderr.strip()


def migrate(path):
    con = sqlite3.connect(path)
    for f in sorted(glob.glob(os.path.join(ROOT, "migrations", "*.sql"))):
        con.executescript(open(f).read())
    con.commit()
    con.close()


def state():
    out = {}
    for line in open(os.path.join(BACKUPS, ".state"), encoding="utf-8"):
        if "=" in line:
            k, v = line.rstrip("\n").split("=", 1)
            out[k] = v
    return out


migrate(DB)
run(DB, """
INSERT INTO users(id,username,password_hash,created_at) VALUES('u1','u1','h','t');
INSERT INTO recipes(id,title,created_at,updated_at,user_id) VALUES('r1','one','t','t','u1');
INSERT INTO recipes(id,title,created_at,updated_at,user_id) VALUES('r2','two','t','t','u1');
""")
run(DB, "PRAGMA journal_mode=WAL")

# Backup 1: yesterday's snapshot we will later restore.
code, out, err = call("backup", DB, BACKUPS, offset=-86400)
assert code == 0 and "warning:" not in (out + err), (code, out, err)
snap1 = sorted(glob.glob(BACKUPS + "/recipes-*.sqlite"))[-1]

# Backup 2: newer cooking, so the stored manifest knows r3..r7.
run(DB, """
INSERT INTO recipes(id,title,created_at,updated_at,user_id) VALUES
 ('r3','three','t','t','u1'),('r4','four','t','t','u1'),('r5','five','t','t','u1'),
 ('r6','six','t','t','u1'),('r7','seven','t','t','u1');
""")
run(DB, "PRAGMA journal_mode=WAL")
code, out, err = call("backup", DB, BACKUPS)
assert code == 0 and "warning:" not in (out + err), (code, out, err)
snap2 = sorted(glob.glob(BACKUPS + "/recipes-*.sqlite"))[-1]

# README restore steps 3-4: stop, remove stale -wal/-shm, copy the old snapshot.
for suffix in ("-wal", "-shm"):
    try:
        os.unlink(DB + suffix)
    except OSError:
        pass
shutil.copyfile(snap1, DB)
os.chmod(DB, 0o600)
run(DB, "PRAGMA journal_mode=WAL")

# Step 6: --backup-now compares the restored state and warns; pre-restore backup is pinned.
code, out, err = call("backup", DB, BACKUPS)
assert code == 0 and "warning:" in err and "unexplained loss or change" in err, (code, out, err)
assert "--backup-accept" in err, err
st = state()
assert st.get("status") == "warning" and st.get("pin") == os.path.basename(snap2), st
manifest = json.load(open(snap2[:-len(".sqlite")] + ".json", encoding="utf-8"))
assert manifest.get("pinned") is True, manifest
# /healthz reads these two public fields from .state; no error text or paths.
assert st.get("backup_at") and len(st["backup_at"]) == 10, st

# Step 7: --backup-accept says this is right now; clears warning and pin.
code, out, err = call("accept", BACKUPS, "--wait", "60")
assert code == 0 and "backup accepted" in out, (code, out, err)
st = state()
assert st.get("status") == "ok" and st.get("pin", "") == "" and st.get("warning", "") == "", st
for path in glob.glob(BACKUPS + "/recipes-*.sqlite"):
    manifest = json.load(open(path[:-len(".sqlite")] + ".json", encoding="utf-8"))
    assert not manifest.get("pinned"), path

# Next backup compares against the restored state and stays quiet.
code, out, err = call("backup", DB, BACKUPS)
assert code == 0 and "warning:" not in (out + err), (code, out, err)
assert state().get("status") == "ok"
print("restore steps ok")
