#!/usr/bin/env python3
"""Online C SQLite backups: keeping (space, soundness, rotation, lock) and judging (manifest warnings)."""
import fcntl
import hashlib
import json
import math
import os
import re
import shutil
import sqlite3
import sys
import time
import urllib.parse

PREFIX = "recipes-"
SUFFIX = ".sqlite"
MANIFEST_SUFFIX = ".json"
TEMP_PREFIX = ".tmp-"
LOCK_NAME = ".lock"
STATE_NAME = ".state"
DAILY_KEEP = 14
MONTHLY_KEEP = 12
MANIFEST_VERSION = 5
BACKUP_RE = re.compile(r"^recipes-(\d{12})\.sqlite$")
TYPE_ORDER = (
    "missing recipe ids",
    "missing version ids",
    "missing note ids",
    "missing chat ids",
    "missing account ids",
    "changed recipe hashes",
    "changed recipe photos",
    "changed recipe filing",
    "changed note hashes",
    "changed note photos",
    "changed version hashes",
    "changed chat hashes",
)


class BackupError(Exception):
    pass


def default_state():
    return {
        "status": "ok",
        "backup_at": "never",
        "pin": "",
        "warning": "",
        "findings": [],
        "note": "",
        "failed": "",
    }


def ro_uri(path):
    return "file:" + urllib.parse.quote(os.path.abspath(path), safe="/") + "?mode=ro"


def connect_ro(path, timeout=30.0):
    con = sqlite3.connect(ro_uri(path), uri=True, timeout=timeout)
    con.isolation_level = None
    return con


def table_names(con):
    try:
        return {r[0] for r in con.execute(
            "SELECT name FROM sqlite_schema WHERE type='table' AND name NOT LIKE 'sqlite_%'"
        ).fetchall()}
    except sqlite3.Error:
        return set()


def table_columns(con, table):
    try:
        return {r[1] for r in con.execute(f'PRAGMA table_info("{table}")').fetchall()}
    except sqlite3.Error:
        return set()


def normalize_findings(items):
    seen = set()
    out = []
    for item in items:
        if not isinstance(item, (list, tuple)) or len(item) != 3:
            continue
        t, k, i = str(item[0]), str(item[1]), str(item[2])
        key = (t, k, i)
        if key in seen:
            continue
        seen.add(key)
        out.append((t, k, i))
    def sort_key(x):
        try:
            rank = TYPE_ORDER.index(x[0])
        except ValueError:
            rank = len(TYPE_ORDER)
        return (rank, x[0], x[2], x[1])
    out.sort(key=sort_key)
    return out


def read_state(dir_path):
    path = os.path.join(dir_path, STATE_NAME)
    if not os.path.exists(path):
        return default_state(), "missing"
    try:
        with open(path, "rb") as f:
            raw = f.read()
        text = raw.decode("utf-8")
    except (OSError, UnicodeDecodeError):
        return default_state(), "damaged"
    values = {}
    for line in text.splitlines():
        if "=" in line:
            key, value = line.split("=", 1)
            values[key] = value
    if "status" not in values or "backup_at" not in values:
        return default_state(), "damaged"
    state = default_state()
    state["status"] = values.get("status", "ok")
    state["backup_at"] = values.get("backup_at", "never")
    state["pin"] = values.get("pin", "")
    state["warning"] = values.get("warning", "")
    state["failed"] = values.get("failed", "")
    state["note"] = values.get("note", "")
    if state["status"] not in ("ok", "warning", "failed"):
        return default_state(), "damaged"
    raw_findings = values.get("findings")
    if raw_findings:
        try:
            parsed = json.loads(raw_findings)
            if not isinstance(parsed, list):
                return default_state(), "damaged"
            state["findings"] = normalize_findings(parsed)
        except (ValueError, TypeError):
            return default_state(), "damaged"
    else:
        state["findings"] = []
    return state, None


def write_state(dir_path, state):
    if state["status"] == "failed" and not state.get("failed"):
        state["failed"] = "backup failed"
    path = os.path.join(dir_path, STATE_NAME)
    tmp = os.path.join(dir_path, f"{TEMP_PREFIX}state-{os.getpid()}-{time.time_ns()}")
    lines = []
    strings = ("status", "backup_at", "pin", "warning", "note", "failed")
    for key in strings:
        value = str(state.get(key, "")).replace("\n", " ").replace("\r", " ")
        lines.append(f"{key}={value}\n")
    fs = [list(x) for x in normalize_findings(state.get("findings", []))]
    lines.append("findings=" + json.dumps(fs, separators=(",", ":")) + "\n")
    fd = os.open(tmp, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600)
    try:
        os.write(fd, "".join(lines).encode("utf-8"))
        os.fsync(fd)
    finally:
        os.close(fd)
    os.chmod(tmp, 0o600)
    os.replace(tmp, path)
    os.chmod(path, 0o600)


def format_findings(findings):
    groups = {}
    for t, _k, i in normalize_findings(findings):
        groups.setdefault(t, []).append(i)
    pieces = []
    for label in TYPE_ORDER:
        ids = groups.pop(label, [])
        if ids:
            pieces.append(f"{label}={len(ids)} [{','.join(ids)}]")
    for label in sorted(groups):
        ids = groups[label]
        pieces.append(f"{label}={len(ids)} [{','.join(ids)}]")
    return "; ".join(pieces)


def format_warning(note, findings):
    parts = []
    if findings:
        parts.append("unexplained loss or change: " + format_findings(findings))
    if note:
        parts.append(note)
    if not parts:
        return ""
    return ". ".join(parts) + ". Run kindle-recipes --backup-accept to accept this as right now."


def read_manifest(path):
    try:
        with open(path, "r", encoding="utf-8") as f:
            data = json.load(f)
        return data if isinstance(data, dict) else None
    except (OSError, ValueError, UnicodeDecodeError):
        return None


def write_manifest(path, data):
    tmp = path + f".tmp-{os.getpid()}-{time.time_ns()}"
    blob = json.dumps(data, separators=(",", ":"), sort_keys=True).encode("utf-8")
    fd = os.open(tmp, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600)
    try:
        os.write(fd, blob)
        os.fsync(fd)
    finally:
        os.close(fd)
    os.chmod(tmp, 0o600)
    os.replace(tmp, path)
    os.chmod(path, 0o600)


def backup_files(dir_path):
    try:
        names = os.listdir(dir_path)
    except OSError:
        return []
    out = []
    for name in names:
        m = BACKUP_RE.match(name)
        if not m:
            continue
        path = os.path.join(dir_path, name)
        try:
            st = os.stat(path)
        except OSError:
            continue
        if not os.path.isfile(path):
            continue
        mpath = path[:-len(SUFFIX)] + MANIFEST_SUFFIX
        manifest = read_manifest(mpath)
        at = None
        pinned = False
        settled = False
        if manifest is not None:
            if isinstance(manifest.get("at"), (int, float)):
                at = float(manifest["at"])
            pinned = bool(manifest.get("pinned"))
            settled = bool(manifest.get("settled"))
        if at is None:
            at = st.st_mtime
        out.append({
            "counter": int(m.group(1)),
            "name": name,
            "path": path,
            "mtime": st.st_mtime,
            "at": at,
            "manifest_path": mpath,
            "manifest": manifest,
            "pinned": pinned,
            "settled": settled,
        })
    out.sort(key=lambda x: x["counter"])
    return out


def cleanup_temps(dir_path):
    try:
        names = os.listdir(dir_path)
    except OSError:
        return
    for name in names:
        if name.startswith(TEMP_PREFIX):
            try:
                os.unlink(os.path.join(dir_path, name))
            except OSError:
                pass


def acquire_lock(dir_path, wait_seconds):
    path = os.path.join(dir_path, LOCK_NAME)
    try:
        fd = os.open(path, os.O_CREAT | os.O_RDWR, 0o600)
    except OSError as e:
        raise BackupError(f"cannot create lock file: {e}")
    deadline = time.monotonic() + max(0.0, wait_seconds)
    while True:
        try:
            fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
            return fd
        except BlockingIOError:
            if time.monotonic() >= deadline:
                os.close(fd)
                raise BackupError("backup folder is locked by another backup or server")
            time.sleep(0.05)
        except OSError as e:
            os.close(fd)
            raise BackupError(f"cannot lock backup folder: {e}")


def release_lock(fd):
    try:
        fcntl.flock(fd, fcntl.LOCK_UN)
    finally:
        os.close(fd)


def _feed(h, *parts):
    for p in parts:
        if p is None:
            h.update(b"N")
        elif isinstance(p, bytes):
            h.update(b"B" + str(len(p)).encode() + b":" + p)
        elif isinstance(p, bool):
            h.update(b"O" + (b"1" if p else b"0"))
        else:
            b = str(p).encode("utf-8")
            h.update(b"T" + str(len(b)).encode() + b":" + b)


def hash_parts(*parts):
    h = hashlib.sha256()
    _feed(h, *parts)
    return h.hexdigest()


def safe_rows(con, sql):
    try:
        return con.execute(sql).fetchall()
    except sqlite3.Error:
        return []


def manifest_data(con):
    """Describe the database's content. Missing/older tables or columns never refuse a sound backup."""
    names = table_names(con)
    data = {
        "v": MANIFEST_VERSION,
        "recipes": {},
        "versions": [],
        "version_hashes": {},
        "notes": [],
        "note_bodies": {},
        "note_photos": {},
        "note_updated_at": {},
        "chats": [],
        "chat_hashes": {},
        "accounts": [],
        "deletions": {},
        "changes": {},
    }
    if "recipes" in names:
        cols = table_columns(con, "recipes")
        if "id" in cols:
            def rc(name, default):
                return name if name in cols else default
            blocks_by_recipe = {}
            if "recipe_blocks" in names:
                for row in safe_rows(
                    con,
                    "SELECT id, recipe_id, section, position, text, quantity, unit, optional "
                    "FROM recipe_blocks ORDER BY recipe_id, section, position, id",
                ):
                    blocks_by_recipe.setdefault(row[1], []).append(row)
            steps_by_block = {}
            if "recipe_step_ingredients" in names:
                for row in safe_rows(
                    con,
                    "SELECT step_id, position, text FROM recipe_step_ingredients "
                    "ORDER BY step_id, position, text",
                ):
                    steps_by_block.setdefault(row[0], []).append(row)
            sources_by_recipe = {}
            if "recipe_sources" in names:
                for row in safe_rows(
                    con,
                    "SELECT recipe_id, title, url FROM recipe_sources "
                    "ORDER BY recipe_id, position, title, url",
                ):
                    sources_by_recipe.setdefault(row[0], []).append(row)
            q = (
                "SELECT id," + rc("title", "''") + ", " + rc("description", "''") + ", "
                + rc("updated_at", "''") + ", " + rc("thumbnail_jpeg", "NULL") + ", "
                + rc("servings", "NULL") + ", " + rc("serving_choices_json", "''") + ", "
                + rc("prep_minutes", "NULL") + ", " + rc("cook_minutes", "NULL") + ", "
                + rc("plate_name", "''") + ", " + rc("folder", "''") + ", "
                + rc("cuisine", "''") + " FROM recipes ORDER BY id"
            )
            for (rid, title, description, updated_at, photo, servings, serving_choices,
                 prep, cook, plate_name, folder, cuisine) in safe_rows(con, q):
                blocks = blocks_by_recipe.get(rid, [])
                steps = []
                for b in blocks:
                    steps.extend(steps_by_block.get(b[0], []))
                sources = sources_by_recipe.get(rid, [])
                text_hash = hash_parts(title, description, plate_name)
                meta_hash = hash_parts(servings, prep, cook)
                blocks_hash = hash_parts(blocks)
                steps_hash = hash_parts(steps)
                sources_hash = hash_parts(sources)
                body_hash = hash_parts(blocks_hash, steps_hash, sources_hash)
                filing_hash = hash_parts(folder, cuisine)
                photo_hash = hash_parts(photo)
                full_hash = hash_parts(text_hash, meta_hash, body_hash, filing_hash, photo_hash)
                data["recipes"][rid] = {
                    "updated_at": str(updated_at),
                    "hash": full_hash,
                    "text_hash": text_hash,
                    "meta_hash": meta_hash,
                    "blocks_hash": blocks_hash,
                    "steps_hash": steps_hash,
                    "sources_hash": sources_hash,
                    "body_hash": body_hash,
                    "filing_hash": filing_hash,
                    "photo_hash": photo_hash,
                }
    if "recipe_notes" in names:
        cols = table_columns(con, "recipe_notes")
        if "id" in cols:
            def nc(name, default):
                return name if name in cols else default
            q = (
                "SELECT id," + nc("body", "''") + ", " + nc("photo_jpeg", "NULL") + ", "
                + nc("updated_at", "''") + " FROM recipe_notes ORDER BY id"
            )
            for nid, body, photo, updated_at in safe_rows(con, q):
                data["notes"].append(str(nid))
                data["note_bodies"][str(nid)] = hash_parts(body)
                data["note_photos"][str(nid)] = hash_parts(photo)
                data["note_updated_at"][str(nid)] = str(updated_at)
    if "recipe_versions" in names:
        cols = table_columns(con, "recipe_versions")
        if "id" in cols:
            def vc(name, default):
                return name if name in cols else default
            q = (
                "SELECT id," + vc("snapshot", "''") + ", " + vc("label", "''") + ", "
                + vc("version", "0") + " FROM recipe_versions ORDER BY id"
            )
            for vid, snapshot, label, version in safe_rows(con, q):
                data["versions"].append(str(vid))
                data["version_hashes"][str(vid)] = hash_parts(snapshot, label, version)
    if "recipe_chat_messages" in names:
        cols = table_columns(con, "recipe_chat_messages")
        if "id" in cols:
            cexpr = "content" if "content" in cols else "''"
            for cid, content in safe_rows(con, f"SELECT id,{cexpr} FROM recipe_chat_messages ORDER BY id"):
                data["chats"].append(str(cid))
                data["chat_hashes"][str(cid)] = hash_parts(content)
    if "users" in names:
        data["accounts"] = sorted(str(r[0]) for r in safe_rows(con, "SELECT id FROM users"))
    if "sync_deletions" in names:
        for kind, ident, count in safe_rows(
            con, "SELECT kind, id, count(*) FROM sync_deletions GROUP BY kind, id"
        ):
            data["deletions"].setdefault(str(kind), {})[str(ident)] = int(count)
    if "sync_changes" in names:
        for kind, ident, count in safe_rows(
            con, "SELECT kind, id, count(*) FROM sync_changes GROUP BY kind, id"
        ):
            data["changes"].setdefault(str(kind), {})[str(ident)] = int(count)
    return data


def ledger_delta(prev, cur, section, kind, ident):
    prev_map = prev.get(section, {}) if isinstance(prev.get(section), dict) else {}
    cur_map = cur.get(section, {}) if isinstance(cur.get(section), dict) else {}
    try:
        p = int(prev_map.get(kind, {}).get(ident, 0))
    except Exception:
        p = 0
    try:
        q = int(cur_map.get(kind, {}).get(ident, 0))
    except Exception:
        q = 0
    return q > p


def compare_manifests(prev, cur):
    """Return all unexplained findings between two v4 manifests as (type, kind, id)."""
    if not isinstance(prev, dict) or not isinstance(cur, dict):
        return []
    findings = []
    missing_specs = [
        ("recipes", "recipe", "missing recipe ids", True),
        ("versions", "version", "missing version ids", False),
        ("notes", "note", "missing note ids", False),
        ("chats", "chat", "missing chat ids", False),
        ("accounts", "account", "missing account ids", False),
    ]
    for field, kind, label, is_map in missing_specs:
        if is_map:
            prev_ids = set(prev.get(field, {}).keys()) if isinstance(prev.get(field), dict) else set()
            cur_ids = set(cur.get(field, {}).keys()) if isinstance(cur.get(field), dict) else set()
        else:
            prev_ids = set(prev.get(field, [])) if isinstance(prev.get(field), list) else set()
            cur_ids = set(cur.get(field, [])) if isinstance(cur.get(field), list) else set()
        for ident in sorted(prev_ids - cur_ids):
            if not ledger_delta(prev, cur, "deletions", kind, ident):
                findings.append((label, kind, ident))
    prev_recipes = prev.get("recipes", {}) if isinstance(prev.get("recipes"), dict) else {}
    cur_recipes = cur.get("recipes", {}) if isinstance(cur.get("recipes"), dict) else {}
    for rid in sorted(set(prev_recipes) & set(cur_recipes)):
        a = prev_recipes.get(rid, {})
        b = cur_recipes.get(rid, {})
        if not isinstance(a, dict) or not isinstance(b, dict):
            continue
        if a.get("hash") == b.get("hash"):
            continue
        if a.get("updated_at") != b.get("updated_at"):
            continue
        nonstep_changed = any(a.get(k) != b.get(k) for k in ("text_hash", "meta_hash", "blocks_hash", "sources_hash"))
        if nonstep_changed:
            findings.append(("changed recipe hashes", "recipe", rid))
        if a.get("steps_hash") != b.get("steps_hash"):
            if not ledger_delta(prev, cur, "changes", "step_ingredients", rid):
                findings.append(("changed recipe hashes", "recipe", rid))
        if a.get("filing_hash") != b.get("filing_hash"):
            if not ledger_delta(prev, cur, "changes", "recipe_filing", rid):
                findings.append(("changed recipe filing", "recipe", rid))
        if a.get("photo_hash") != b.get("photo_hash"):
            if not ledger_delta(prev, cur, "changes", "recipe_photo", rid):
                findings.append(("changed recipe photos", "recipe", rid))
    prev_notes = set(prev.get("notes", [])) if isinstance(prev.get("notes"), list) else set()
    cur_notes = set(cur.get("notes", [])) if isinstance(cur.get("notes"), list) else set()
    for nid in sorted(prev_notes & cur_notes):
        if prev.get("note_updated_at", {}).get(nid) != cur.get("note_updated_at", {}).get(nid):
            continue
        if prev.get("note_bodies", {}).get(nid) != cur.get("note_bodies", {}).get(nid):
            findings.append(("changed note hashes", "note", nid))
        if prev.get("note_photos", {}).get(nid) != cur.get("note_photos", {}).get(nid):
            if not ledger_delta(prev, cur, "changes", "note_photo", nid):
                findings.append(("changed note photos", "note", nid))
    prev_versions = prev.get("version_hashes", {}) if isinstance(prev.get("version_hashes"), dict) else {}
    cur_versions = cur.get("version_hashes", {}) if isinstance(cur.get("version_hashes"), dict) else {}
    for vid in sorted(set(prev_versions) & set(cur_versions)):
        if prev_versions.get(vid) != cur_versions.get(vid):
            if not ledger_delta(prev, cur, "changes", "version_text", vid):
                findings.append(("changed version hashes", "version", vid))
    prev_chats = prev.get("chat_hashes", {}) if isinstance(prev.get("chat_hashes"), dict) else {}
    cur_chats = cur.get("chat_hashes", {}) if isinstance(cur.get("chat_hashes"), dict) else {}
    for cid in sorted(set(prev_chats) & set(cur_chats)):
        if prev_chats.get(cid) != cur_chats.get(cid):
            if not ledger_delta(prev, cur, "changes", "chat_text", cid):
                findings.append(("changed chat hashes", "chat", cid))
    return normalize_findings(findings)


def next_counter(backups):
    return backups[-1]["counter"] + 1 if backups else 1


def backup_name(counter):
    return f"{PREFIX}{counter:012d}{SUFFIX}"


def manifest_name(counter):
    return f"{PREFIX}{counter:012d}{MANIFEST_SUFFIX}"


def mode_pending(path, versions_text):
    expected = [int(x) for x in versions_text.split(",") if x]
    if not os.path.exists(path):
        print("no")
        return 0
    try:
        con = connect_ro(path)
    except sqlite3.Error as e:
        print(f"pending check failed: {e}", file=sys.stderr)
        return 1
    try:
        try:
            names = {r[0] for r in con.execute(
                "SELECT name FROM sqlite_schema WHERE type='table' AND name NOT LIKE 'sqlite_%'"
            ).fetchall()}
        except sqlite3.Error as e:
            print(f"pending check failed: {e}", file=sys.stderr)
            return 1
        if not names - {"_sqlx_migrations"}:
            print("no")
            return 0
        try:
            have = {int(r[0]) for r in con.execute("SELECT version FROM _sqlx_migrations")}
        except sqlite3.Error:
            print("yes")
            return 0
        print("yes" if any(v not in have for v in expected) else "no")
        return 0
    finally:
        con.close()


def seconds_until_due(newest, seconds, now):
    at = newest["at"]
    if at > now + 1.0:
        return 0.0
    age = now - at
    if age >= seconds:
        return 0.0
    return seconds - age


def mode_due(dir_path, seconds_text):
    seconds = float(seconds_text)
    backups = backup_files(dir_path)
    if not backups:
        print("yes")
        return 0
    print("yes" if seconds_until_due(backups[-1], seconds, time.time()) <= 0.0 else "no")
    return 0


def mode_delay(dir_path, seconds_text):
    seconds = float(seconds_text)
    backups = backup_files(dir_path)
    if not backups:
        print("0")
        return 0
    remaining = seconds_until_due(backups[-1], seconds, time.time())
    print(str(int(math.ceil(max(0.0, remaining)))))
    return 0


def mode_newest(dir_path):
    backups = backup_files(dir_path)
    print(str(backups[-1]["counter"] if backups else 0))
    return 0


def soundness_problem(path):
    try:
        con = connect_ro(path)
        try:
            rows = con.execute("PRAGMA integrity_check").fetchall()
            values = ["|".join("" if v is None else str(v) for v in row) for row in rows]
            if values != ["ok"]:
                return "integrity_check: " + ("; ".join(values[:3]) if values else "no result")
            return ""
        finally:
            con.close()
    except sqlite3.Error as e:
        return str(e)


def foreign_key_orphans(path):
    try:
        con = connect_ro(path)
        try:
            rows = con.execute("PRAGMA foreign_key_check").fetchall()
        finally:
            con.close()
    except sqlite3.Error:
        return {}
    counts = {}
    for row in rows:
        table = str(row[0]) if row else "?"
        counts[table] = counts.get(table, 0) + 1
    return counts


def remove_sidecars(path):
    for side in ("-wal", "-shm", "-journal"):
        try:
            if os.path.exists(path + side):
                os.unlink(path + side)
        except OSError:
            pass


def mark_pinned(entry, pinned):
    m = entry.get("manifest")
    if not isinstance(m, dict):
        return
    m["pinned"] = pinned
    try:
        write_manifest(entry["manifest_path"], m)
    except OSError:
        pass


def valid_manifest(m):
    return isinstance(m, dict) and m.get("v") == MANIFEST_VERSION and isinstance(m.get("recipes"), dict)


def compared_with(entry):
    """The counter this backup has been compared with, or None while that judgement is owed."""
    m = entry.get("manifest")
    if not isinstance(m, dict):
        return None
    value = m.get("compared_with")
    if isinstance(value, int) and not isinstance(value, bool) and value >= 0:
        return value
    return None


def rebuild_manifest(entry):
    old = entry.get("manifest") if isinstance(entry.get("manifest"), dict) else None
    at = old.get("at") if old and isinstance(old.get("at"), (int, float)) else entry["mtime"]
    pinned = bool(old.get("pinned")) if old else False
    settled = bool(old.get("settled")) if old else False
    compared = compared_with(entry)
    try:
        con = connect_ro(entry["path"])
        try:
            data = manifest_data(con)
        finally:
            con.close()
    except sqlite3.Error:
        return False
    data["v"] = MANIFEST_VERSION
    data["counter"] = entry["counter"]
    data["at"] = float(at)
    data["pinned"] = pinned
    data["settled"] = settled
    if compared is not None:
        data["compared_with"] = compared
    data["rebuilt"] = True
    try:
        write_manifest(entry["manifest_path"], data)
    except OSError:
        pass
    entry["manifest"] = data
    entry["at"] = float(at)
    entry["pinned"] = pinned
    entry["settled"] = settled
    return True


def prepare_manifests(backups):
    changed = False
    for b in backups:
        if not valid_manifest(b.get("manifest")):
            if rebuild_manifest(b):
                changed = True
    return changed


def rebuild_state_from_manifests(backups):
    findings = []
    pin = ""
    for i in range(1, len(backups)):
        prev = backups[i - 1].get("manifest")
        cur = backups[i].get("manifest")
        if not valid_manifest(prev) or not valid_manifest(cur):
            continue
        if bool(prev.get("settled")) and bool(cur.get("settled")):
            continue
        found = compare_manifests(prev, cur)
        if found:
            findings = normalize_findings(findings + found)
            if not pin:
                pin = backups[i - 1]["name"]
    return findings, pin


def load_start_state(dir_path, backups):
    state, state_problem = read_state(dir_path)
    rebuilt = False
    if state_problem and backups:
        findings, pin = rebuild_state_from_manifests(backups)
        state = default_state()
        state["findings"] = findings
        state["pin"] = pin if pin else backups[0]["name"]
        state["note"] = "backup state was unavailable; rebuilt from backup manifests"
        state["status"] = "warning"
        newest_at = backups[-1].get("manifest", {}).get("at") if isinstance(backups[-1].get("manifest"), dict) else backups[-1]["at"]
        state["backup_at"] = time.strftime("%Y-%m-%d", time.gmtime(float(newest_at)))
        state["warning"] = format_warning(state["note"], findings)
        rebuilt = True
    elif state_problem:
        state = default_state()
    else:
        state["findings"] = normalize_findings(state.get("findings", []))
        if state["findings"] and not state.get("warning"):
            state["warning"] = format_warning(state.get("note", ""), state["findings"])
    return state, rebuilt


def one_pin(dir_path, state, backups):
    pinned_names = [b["name"] for b in backups if b.get("pinned")]
    chosen = state.get("pin", "")
    names = [b["name"] for b in backups]
    if chosen not in names:
        chosen = pinned_names[0] if pinned_names else ""
    elif pinned_names and chosen not in pinned_names:
        chosen = pinned_names[0]
    for b in backups:
        want = b["name"] == chosen
        if bool(b.get("pinned")) != want:
            mark_pinned(b, want)
            if isinstance(b.get("manifest"), dict):
                b["manifest"]["pinned"] = want
            b["pinned"] = want
    state["pin"] = chosen


def keep(items, pinned=None):
    """Pure choice: return the counters of files to keep from (counter, date) entries.

    Items may also carry a third pinned flag when present. Keeps the newest 3 by counter,
    the newest file of each of the 14 most recent distinct UTC dates (ordered by counters),
    the first file of each of the 12 most recent distinct months, and one pinned file.
    """
    parsed = []
    pins = []
    for item in items:
        counter = item[0]
        value = item[1]
        parsed.append((counter, value))
        if len(item) >= 3 and bool(item[2]):
            pins.append(counter)
    if pinned is not None:
        if isinstance(pinned, (list, tuple, set)):
            pins.extend(pinned)
        else:
            pins.append(pinned)
    counters = {c for c, _ in parsed}
    def date_of(value):
        if isinstance(value, str):
            text = value.strip()
            if len(text) >= 10 and text[4] == '-' and text[7] == '-':
                return text[:10]
            try:
                value = float(text)
            except ValueError:
                return text
        if isinstance(value, (int, float)):
            return time.strftime("%Y-%m-%d", time.gmtime(float(value)))
        try:
            return value.strftime("%Y-%m-%d")
        except Exception:
            return str(value)[:10]
    dated = sorted(((c, date_of(v)) for c, v in parsed), key=lambda pair: pair[0])
    kept = set(c for c, _ in dated[-3:])
    # 14 most recent distinct dates in counter order; newest counter of each date.
    date_newest = {}
    date_order = []
    for c, d in reversed(dated):
        if d not in date_newest:
            date_newest[d] = c
            date_order.append(d)
            if len(date_order) >= 14:
                break
    for d in date_order:
        kept.add(date_newest[d])
    # 12 most recent distinct months in counter order; first (oldest) file of each month.
    month_first = {}
    for c, d in dated:
        m = d[:7]
        if m not in month_first:
            month_first[m] = c
    month_order = []
    seen_months = set()
    for c, d in reversed(dated):
        m = d[:7]
        if m not in seen_months:
            seen_months.add(m)
            month_order.append(m)
            if len(month_order) >= 12:
                break
    for m in month_order:
        kept.add(month_first[m])
    for pc in pins:
        if pc in counters:
            kept.add(pc)
            break
    return kept


def reconcile_comparisons(dir_path, state, backups):
    """Perform every owed backup comparison in counter order and record it.

    A backup owes a comparison until its manifest records `compared_with`.  The
    warning and pin are made durable before that record is written, so a crash at
    any point repeats the comparison instead of losing its verdict.
    """
    if not backups:
        return False
    prepare_manifests(backups)
    ordered = sorted(backups, key=lambda b: b["counter"])
    for b in ordered:
        if not valid_manifest(b.get("manifest")):
            raise BackupError(f"backup counter {b['counter']} has no readable manifest to compare")
    found_any = False
    names = {b["name"] for b in ordered}
    for i, cur in enumerate(ordered):
        if compared_with(cur) is not None:
            continue
        prev = ordered[i - 1] if i > 0 else None
        prev_counter = prev["counter"] if prev is not None else 0
        if prev is not None and not valid_manifest(prev.get("manifest")):
            raise BackupError(f"backup counter {prev['counter']} has no readable manifest to compare")
        findings = []
        if prev is not None:
            pm = prev.get("manifest") or {}
            cm = cur.get("manifest") or {}
            if not (bool(pm.get("settled")) and bool(cm.get("settled"))):
                findings = compare_manifests(pm, cm)
        if findings:
            found_any = True
            existing = normalize_findings(state.get("findings", []))
            merged = normalize_findings(existing + findings)
            state["findings"] = merged
            if state.get("pin", "") not in names:
                state["pin"] = ""
            if not state.get("pin") and prev is not None:
                state["pin"] = prev["name"]
            pin_name = state.get("pin", "")
            if pin_name:
                for b in ordered:
                    if b["name"] == pin_name and not b.get("pinned"):
                        mark_pinned(b, True)
                        if isinstance(b.get("manifest"), dict):
                            b["manifest"]["pinned"] = True
                        b["pinned"] = True
            state["status"] = "warning"
            warning = format_warning(state.get("note", ""), merged)
            if not warning:
                warning = format_warning("backup has unresolved findings", merged)
            state["warning"] = warning
            write_state(dir_path, state)
            sync_dir(dir_path)
        cm = cur.get("manifest")
        if not isinstance(cm, dict):
            raise BackupError(f"backup counter {cur['counter']} has no readable manifest to compare")
        cm["compared_with"] = prev_counter
        try:
            write_manifest(cur["manifest_path"], cm)
        except OSError as e:
            cm.pop("compared_with", None)
            raise BackupError(f"cannot record comparison for counter {cur['counter']}: {e}")
        cur["compared_with"] = prev_counter
        cur["manifest"] = cm
        sync_dir(dir_path)
    return found_any


def rotate(dir_path, state):
    backups = backup_files(dir_path)
    if not backups:
        return
    one_pin(dir_path, state, backups)
    reconcile_comparisons(dir_path, state, backups)
    backups = backup_files(dir_path)
    owed = [b for b in backups if compared_with(b) is None]
    if owed:
        raise BackupError("backup rotation refused: comparison still owed for counter " + str(owed[0]["counter"]))
    one_pin(dir_path, state, backups)
    backups = backup_files(dir_path)
    pinned_name = state.get("pin", "")
    pinned_counter = None
    pinned_entries = [b for b in backups if b["name"] == pinned_name]
    if pinned_entries:
        pinned_counter = pinned_entries[0]["counter"]
    else:
        marked = [b for b in backups if b.get("pinned")]
        if marked:
            pinned_counter = marked[0]["counter"]
    items = []
    for b in backups:
        date = time.strftime("%Y-%m-%d", time.gmtime(b["at"]))
        items.append((b["counter"], date))
    kept = keep(items, pinned=pinned_counter)
    for b in backups:
        if b["counter"] in kept:
            continue
        try:
            os.unlink(b["path"])
        except OSError:
            pass
        try:
            os.unlink(b["manifest_path"])
        except OSError:
            pass

def parse_stamp(value):
    text = str(value).strip()
    if not text:
        return None
    try:
        from datetime import datetime, timezone
        dt = datetime.fromisoformat(text.replace("Z", "+00:00"))
        if dt.tzinfo is None:
            dt = dt.replace(tzinfo=timezone.utc)
        return dt.timestamp()
    except Exception:
        try:
            return time.mktime(time.strptime(text[:19], "%Y-%m-%dT%H:%M:%S"))
        except Exception:
            return None


def manifest_entity_ids(m, field):
    if field == "recipes":
        return set(m.get("recipes", {}).keys()) if isinstance(m.get("recipes"), dict) else set()
    return set(m.get(field, [])) if isinstance(m.get(field), list) else set()


def needed_ledger_keys(backups):
    needed = set()
    ordered = sorted(backups, key=lambda b: (b["at"], b["counter"]))
    for i in range(1, len(ordered)):
        prev = ordered[i - 1].get("manifest")
        cur = ordered[i].get("manifest")
        if not valid_manifest(prev) or not valid_manifest(cur):
            continue
        for kind, field in (("recipe", "recipes"), ("version", "versions"), ("note", "notes"),
                            ("chat", "chats"), ("account", "accounts")):
            for ident in manifest_entity_ids(prev, field) - manifest_entity_ids(cur, field):
                needed.add((kind, ident))
        prev_rec = prev.get("recipes", {}) if isinstance(prev.get("recipes"), dict) else {}
        cur_rec = cur.get("recipes", {}) if isinstance(cur.get("recipes"), dict) else {}
        for rid in set(prev_rec) & set(cur_rec):
            a, b = prev_rec.get(rid, {}), cur_rec.get(rid, {})
            if not isinstance(a, dict) or not isinstance(b, dict):
                continue
            for kind, key in (("recipe_photo", "photo_hash"),
                              ("recipe_filing", "filing_hash"),
                              ("step_ingredients", "steps_hash")):
                if a.get(key) != b.get(key):
                    needed.add((kind, rid))
        prev_np = prev.get("note_photos", {}) if isinstance(prev.get("note_photos"), dict) else {}
        cur_np = cur.get("note_photos", {}) if isinstance(cur.get("note_photos"), dict) else {}
        for nid in set(prev_np) & set(cur_np):
            if prev_np.get(nid) != cur_np.get(nid):
                needed.add(("note_photo", nid))
        prev_v = prev.get("version_hashes", {}) if isinstance(prev.get("version_hashes"), dict) else {}
        cur_v = cur.get("version_hashes", {}) if isinstance(cur.get("version_hashes"), dict) else {}
        for vid in set(prev_v) & set(cur_v):
            if prev_v.get(vid) != cur_v.get(vid):
                needed.add(("version_text", vid))
        prev_c = prev.get("chat_hashes", {}) if isinstance(prev.get("chat_hashes"), dict) else {}
        cur_c = cur.get("chat_hashes", {}) if isinstance(cur.get("chat_hashes"), dict) else {}
        for cid in set(prev_c) & set(cur_c):
            if prev_c.get(cid) != cur_c.get(cid):
                needed.add(("chat_text", cid))
    return needed


def adjust_manifest_counts(m, removed):
    if not isinstance(m, dict):
        return False
    changed = False
    for section, kind, ident, count in removed:
        table = m.get(section)
        if not isinstance(table, dict):
            continue
        bucket = table.get(kind)
        if not isinstance(bucket, dict) or ident not in bucket:
            continue
        have = int(bucket.get(ident, 0) or 0)
        left = max(0, have - count)
        if left == 0:
            bucket.pop(ident, None)
            if not bucket:
                table.pop(kind, None)
        else:
            bucket[ident] = left
        changed = True
    return changed


def prune_ledgers(src_path, dir_path):
    """Delete ledger rows older than 400 days that no kept manifest needs; adjust kept manifests."""
    now = time.time()
    cutoff = now - 400.0 * 86400.0
    backups = backup_files(dir_path)
    needed = needed_ledger_keys(backups)
    manifests = []
    for b in backups:
        m = b.get("manifest")
        if valid_manifest(m):
            manifests.append((b, m))
    try:
        con = sqlite3.connect(src_path, timeout=30.0)
        con.execute("PRAGMA busy_timeout=30000")
    except sqlite3.Error:
        return
    try:
        tables = table_names(con)
        removed = []
        try:
            con.execute("BEGIN IMMEDIATE")
            for table, stamp_col, section in (("sync_deletions", "deleted_at", "deletions"),
                                              ("sync_changes", "changed_at", "changes")):
                if table not in tables:
                    continue
                rows = con.execute(f"SELECT rowid, kind, id, {stamp_col} FROM {table}").fetchall()
                for rowid, kind, ident, stamp in rows:
                    ts = parse_stamp(stamp)
                    if ts is None or ts >= cutoff:
                        continue
                    kind_s, ident_s = str(kind), str(ident)
                    if (kind_s, ident_s) in needed:
                        continue
                    con.execute(f"DELETE FROM {table} WHERE rowid=?", (rowid,))
                    removed.append((section, kind_s, ident_s))
            con.commit()
        except sqlite3.Error:
            try:
                con.rollback()
            except sqlite3.Error:
                pass
            return
    finally:
        con.close()
    if not removed:
        return
    agg = {}
    for section, kind, ident in removed:
        key = (section, kind, ident)
        agg[key] = agg.get(key, 0) + 1
    changes = [(k[0], k[1], k[2], v) for k, v in agg.items()]
    for b, m in manifests:
        if adjust_manifest_counts(m, changes):
            try:
                write_manifest(b["manifest_path"], m)
            except OSError:
                pass

def sync_file(path):
    fd = os.open(path, os.O_RDONLY)
    try:
        os.fsync(fd)
    finally:
        os.close(fd)


def sync_dir(path):
    fd = os.open(path, os.O_RDONLY)
    try:
        os.fsync(fd)
    finally:
        os.close(fd)


def mode_backup(src_path, dir_path, if_older, wait_seconds):
    state = default_state()
    lock_fd = None
    tmp_path = None
    rebuilt_warning = False
    orphan_warning = ""
    try:
        try:
            os.makedirs(dir_path, mode=0o700, exist_ok=True)
        except OSError as e:
            raise BackupError(f"cannot create backup directory: {e}")
        lock_fd = acquire_lock(dir_path, wait_seconds)
        cleanup_temps(dir_path)
        backups = backup_files(dir_path)
        prepare_manifests(backups)
        state, rebuilt_warning = load_start_state(dir_path, backups)
        one_pin(dir_path, state, backups)
        if rebuilt_warning:
            write_state(dir_path, state)
            sync_dir(dir_path)
        reconcile_comparisons(dir_path, state, backups)
        if if_older is not None and backups:
            if time.time() - backups[-1]["at"] < if_older:
                print("skip")
                if state.get("status") == "warning" and state.get("warning"):
                    print("warning: " + state["warning"], file=sys.stderr)
                return 0
        try:
            db_size = os.path.getsize(src_path)
            wal_path = src_path + "-wal"
            if os.path.exists(wal_path):
                db_size += os.path.getsize(wal_path)
        except OSError as e:
            raise BackupError(f"cannot stat database: {e}")
        try:
            free = shutil.disk_usage(dir_path).free
        except OSError as e:
            raise BackupError(f"cannot read free space: {e}")
        if free < 3 * db_size:
            raise BackupError(f"free space {free} is below 3x database size {db_size}")
        counter = next_counter(backups)
        previous = backups[-1] if backups else None
        prev_manifest = previous["manifest"] if previous is not None and valid_manifest(previous.get("manifest")) else None
        tmp_path = os.path.join(dir_path, f"{TEMP_PREFIX}{counter}-{os.getpid()}-{time.time_ns()}{SUFFIX}")
        fd = os.open(tmp_path, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600)
        os.close(fd)
        src = connect_ro(src_path)
        try:
            src.execute("BEGIN")
            dst = sqlite3.connect(tmp_path)
            try:
                src.backup(dst, pages=-1)
                dst.commit()
                try:
                    dst.execute("PRAGMA journal_mode=DELETE").fetchall()
                except sqlite3.Error:
                    pass
            finally:
                dst.close()
            src.execute("ROLLBACK")
        finally:
            try:
                src.execute("ROLLBACK")
            except sqlite3.Error:
                pass
            src.close()
        remove_sidecars(tmp_path)
        problem = soundness_problem(tmp_path)
        if problem:
            raise BackupError("backup is not sound: " + problem)
        orphans = foreign_key_orphans(tmp_path)
        if orphans:
            orphan_warning = "existing foreign key orphans (not blocking): " + ", ".join(
                f"{table}={orphans[table]}" for table in sorted(orphans)
            )
        try:
            mcon = connect_ro(tmp_path)
            try:
                manifest_cur = manifest_data(mcon)
            finally:
                mcon.close()
        except sqlite3.Error:
            manifest_cur = manifest_data_empty()
        at = time.time()
        manifest_cur["v"] = MANIFEST_VERSION
        manifest_cur["counter"] = counter
        manifest_cur["at"] = at
        manifest_cur["pinned"] = False
        manifest_cur["settled"] = False
        final_name = backup_name(counter)
        final_path = os.path.join(dir_path, final_name)
        os.replace(tmp_path, final_path)
        tmp_path = None
        os.chmod(final_path, 0o600)
        sync_file(final_path)
        write_manifest(os.path.join(dir_path, manifest_name(counter)), manifest_cur)
        sync_dir(dir_path)
        state["backup_at"] = time.strftime("%Y-%m-%d", time.gmtime(at))
        state["failed"] = ""
        backups = backup_files(dir_path)
        reconcile_comparisons(dir_path, state, backups)
        if state.get("findings") or state.get("note") or state.get("pin"):
            state["status"] = "warning"
            if not state.get("warning"):
                state["warning"] = format_warning(state.get("note", ""), state.get("findings", []))
            if not state.get("warning"):
                state["warning"] = format_warning("backup has unresolved findings", state.get("findings", []))
        else:
            state["findings"] = []
            state["status"] = "ok"
            state["warning"] = ""
        write_state(dir_path, state)
        sync_dir(dir_path)
        rotate(dir_path, state)
        if not os.path.exists(final_path):
            raise BackupError("new backup is missing after rotation")
        prune_ledgers(src_path, dir_path)
        if not os.path.exists(final_path):
            raise BackupError("new backup is missing after rotation")
        print(f"ok recipes={len(manifest_cur['recipes'])} users={len(manifest_cur['accounts'])} backup_at={state['backup_at']}")
        if state.get("status") == "warning" and state.get("warning"):
            print("warning: " + state["warning"], file=sys.stderr)
        if orphan_warning:
            print("warning: " + orphan_warning, file=sys.stderr)
        return 0
    except (BackupError, sqlite3.Error, OSError, ValueError) as e:
        if lock_fd is not None:
            try:
                state["status"] = "failed"
                state["failed"] = str(e)
                write_state(dir_path, state)
            except OSError:
                pass
        print(f"backup failed: {e}", file=sys.stderr)
        return 1
    finally:
        if tmp_path is not None:
            try:
                if os.path.exists(tmp_path):
                    os.unlink(tmp_path)
            except OSError:
                pass
            remove_sidecars(tmp_path)
        if lock_fd is not None:
            release_lock(lock_fd)


def manifest_data_empty():
    return {
        "v": MANIFEST_VERSION,
        "recipes": {},
        "versions": [],
        "version_hashes": {},
        "notes": [],
        "note_bodies": {},
        "note_photos": {},
        "note_updated_at": {},
        "chats": [],
        "chat_hashes": {},
        "accounts": [],
        "deletions": {},
        "changes": {},
    }


def mode_reconcile(dir_path, wait_seconds):
    state = default_state()
    lock_fd = None
    try:
        if not os.path.isdir(dir_path):
            print("ok")
            return 0
        lock_fd = acquire_lock(dir_path, wait_seconds)
        cleanup_temps(dir_path)
        backups = backup_files(dir_path)
        if not backups:
            print("ok")
            return 0
        prepare_manifests(backups)
        state, rebuilt_warning = load_start_state(dir_path, backups)
        one_pin(dir_path, state, backups)
        if rebuilt_warning:
            write_state(dir_path, state)
            sync_dir(dir_path)
        reconcile_comparisons(dir_path, state, backups)
        one_pin(dir_path, state, backup_files(dir_path))
        if state.get("status") == "warning" and state.get("warning"):
            print("warning: " + state["warning"], file=sys.stderr)
        print("ok")
        return 0
    except (BackupError, sqlite3.Error, OSError, ValueError) as e:
        if lock_fd is not None:
            try:
                state["status"] = "failed"
                state["failed"] = str(e)
                write_state(dir_path, state)
            except OSError:
                pass
        print(f"reconcile failed: {e}", file=sys.stderr)
        return 1
    finally:
        if lock_fd is not None:
            release_lock(lock_fd)


def mode_accept(dir_path, wait_seconds):
    try:
        os.makedirs(dir_path, mode=0o700, exist_ok=True)
        lock_fd = acquire_lock(dir_path, wait_seconds)
    except (BackupError, OSError) as e:
        print(f"backup accept failed: {e}", file=sys.stderr)
        return 1
    try:
        state, problem = read_state(dir_path)
        backups = backup_files(dir_path)
        prepare_manifests(backups)
        reconcile_comparisons(dir_path, state, backups)
        backups = backup_files(dir_path)
        for b in backups:
            m = b.get("manifest")
            if isinstance(m, dict):
                m["pinned"] = False
                m["settled"] = True
                try:
                    write_manifest(b["manifest_path"], m)
                except OSError:
                    pass
            b["pinned"] = False
            b["settled"] = True
        if backups and (problem or state.get("backup_at", "never") == "never"):
            newest_at = backups[-1]["at"]
            state["backup_at"] = time.strftime("%Y-%m-%d", time.gmtime(float(newest_at)))
        state["status"] = "ok"
        state["pin"] = ""
        state["warning"] = ""
        state["findings"] = []
        state["note"] = ""
        state["failed"] = ""
        write_state(dir_path, state)
        print("backup accepted")
        return 0
    except Exception as e:
        print(f"backup accept failed: {e}", file=sys.stderr)
        return 1
    finally:
        release_lock(lock_fd)


def main():
    args = sys.argv[1:]
    if len(args) == 3 and args[0] == "pending":
        return mode_pending(args[1], args[2])
    if len(args) == 3 and args[0] == "due":
        return mode_due(args[1], args[2])
    if len(args) == 3 and args[0] == "delay":
        return mode_delay(args[1], args[2])
    if len(args) == 2 and args[0] == "newest":
        return mode_newest(args[1])
    if len(args) >= 2 and args[0] == "reconcile":
        wait = 60.0 if "--wait" in args else 0.0
        if "--wait" in args:
            i = args.index("--wait")
            if i + 1 < len(args):
                try:
                    wait = float(args[i + 1])
                except ValueError:
                    pass
        return mode_reconcile(args[1], wait)
    if len(args) >= 2 and args[0] == "accept":
        wait = 60.0 if "--wait" in args else 0.0
        if "--wait" in args:
            i = args.index("--wait")
            if i + 1 < len(args):
                try:
                    wait = float(args[i + 1])
                except ValueError:
                    pass
        return mode_accept(args[1], wait)
    if len(args) >= 3 and args[0] == "backup":
        wait = 0.0
        older = None
        rest = args[1:]
        i = 0
        positional = []
        while i < len(rest):
            if rest[i] == "--wait" and i + 1 < len(rest):
                try:
                    wait = float(rest[i + 1])
                except ValueError:
                    wait = 0.0
                i += 2
            elif rest[i] == "--if-older" and i + 1 < len(rest):
                try:
                    older = float(rest[i + 1])
                except ValueError:
                    older = 0.0
                i += 2
            else:
                positional.append(rest[i]); i += 1
        if len(positional) == 2:
            return mode_backup(positional[0], positional[1], older, wait)
    print("usage: backup-db.py pending SRC VERSIONS | due DIR SECONDS | delay DIR SECONDS | newest DIR | reconcile DIR [--wait S] | accept DIR [--wait S] | backup SRC DIR [--wait S] [--if-older S]", file=sys.stderr)
    return 2


if __name__ == "__main__":
    sys.exit(main())
