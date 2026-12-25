#!/usr/bin/env python3
"""Fingerprint a Recipe Repository database: counts and keyed hashes, no content.

  fingerprint.py take DATABASE OUT.json --key KEYFILE
  fingerprint.py summary FP.json
  fingerprint.py compare BEFORE.json AFTER.json

DATABASE is opened read-only and must be a standalone file (a snapshot), not
the file of a running app. Every column of every table is hashed, also of
tables this script has never heard of, so a new table cannot be forgotten.
Hashes are keyed (HMAC style) with KEYFILE, which is created on first use: two
fingerprints compare only with the same key, and a short value cannot be
guessed from its hash without it.

compare names differences by table, row id and column. Exit 0: nothing but
expected changes. Exit 1: a difference. Exit 2: could not compare.
"""
import argparse
import datetime
import hashlib
import json
import os
import sqlite3
import sys

FORMAT = 1
# Row ids that are themselves derived from a secret are hashed too.
SECRET_IDS = {"sessions", "email_tokens", "sync_pair_codes"}
# Rows of these tables end by themselves; a row may vanish once it expired.
EXPIRING = {"ai_drafts", "sessions", "email_tokens", "group_invites", "sync_pair_codes"}
DRAFT_CHILDREN = {"draft_thumbnails", "draft_moment_stills", "draft_moment_vectors",
                  "draft_step_moments"}
# Nothing in these may ever disappear unnoticed; the value is the ledger kind.
LEDGER = {"recipes": "recipe", "recipe_versions": "version", "recipe_notes": "note",
          "recipe_chat_messages": "chat", "users": "account"}


class Bad(Exception):
    pass


def load_key(path):
    try:
        fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
    except FileExistsError:
        pass
    else:
        with os.fdopen(fd, "wb") as f:
            f.write(os.urandom(32))
    with open(path, "rb") as f:
        key = f.read()
    if len(key) != 32:
        raise Bad(f"key file {path} is damaged")
    return key


def digest(key, value):
    """The type is part of the hash: 1, 1.0, '1' and x'31' all differ."""
    if value is None:
        return None
    kind = type(value).__name__.encode()
    raw = value if isinstance(value, bytes) else str(value).encode("utf-8", "surrogateescape")
    return hashlib.blake2b(kind + b"\0" + raw, key=key, digest_size=16).hexdigest()


def quoted(name):
    return '"' + name.replace('"', '""') + '"'


def take(path, key):
    if not os.path.isfile(path) or os.path.getsize(path) == 0:
        raise Bad("database missing or empty")
    if os.path.exists(path + "-wal") and os.path.getsize(path + "-wal"):
        raise Bad("database has a write-ahead log; take a snapshot first")
    uri = "file:" + path.replace("%", "%25").replace("?", "%3f").replace("#", "%23")
    db = sqlite3.connect(uri + "?mode=ro&immutable=1", uri=True)
    # Text that is not UTF-8 must be compared, not crash the check.
    db.text_factory = lambda raw: raw.decode("utf-8", "surrogateescape")
    try:
        integrity = [r[0] for r in db.execute("PRAGMA integrity_check")]
        if integrity != ["ok"]:
            raise Bad(f"integrity_check failed with {len(integrity)} finding(s)")
        orphans = {}
        for row in db.execute("PRAGMA foreign_key_check"):
            orphans[row[0]] = orphans.get(row[0], 0) + 1
        names = [r[0] for r in db.execute(
            "SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' ORDER BY 1")]
        for need in ("users", "recipes", "recipe_blocks", "recipe_versions"):
            if need not in names:
                raise Bad(f"not a recipe database: no table {need}")
        schema = {f"{t}:{n}": digest(key, s) for t, n, s in db.execute(
            "SELECT type,name,sql FROM sqlite_master WHERE name NOT LIKE 'sqlite_%'")}
        owner_of = dict(db.execute("SELECT id,user_id FROM recipes"))
        recipe_of_step = dict(db.execute("SELECT id,recipe_id FROM recipe_blocks"))
        tables = {name: take_table(db, key, name, owner_of, recipe_of_step) for name in names}
        accounts = [r[0] for r in db.execute("SELECT id FROM users")]
    except sqlite3.Error as e:
        raise Bad(f"database unreadable: {type(e).__name__}") from None
    finally:
        db.close()
    return {"format": FORMAT, "key_id": hashlib.sha256(b"id" + key).hexdigest()[:16],
            "taken_at": now(), "accounts": accounts, "orphans": orphans,
            "schema": schema, "tables": tables}


def take_table(db, key, name, owner_of, recipe_of_step):
    info = db.execute(f"PRAGMA table_info({quoted(name)})").fetchall()
    columns = [c[1] for c in info]
    pk = [c[1] for c in sorted((c for c in info if c[5]), key=lambda c: c[5])]
    rows = {}
    for values in db.execute(f"SELECT * FROM {quoted(name)}"):
        row = dict(zip(columns, values))
        cells = {c: digest(key, v) for c, v in row.items()}
        recipe = row["id"] if name == "recipes" else row.get("recipe_id")
        if recipe is None and "step_id" in row:
            recipe = recipe_of_step.get(row["step_id"])
        if pk:
            ident = "/".join(str(row[c]) for c in pk)
            if name in SECRET_IDS:
                ident = "h:" + digest(key, ident)[:16]
        else:
            # No key of its own: identical rows are counted, not merged.
            base = (recipe or row.get("draft_id") or "") + "#" + digest(
                key, json.dumps([cells[c] for c in columns]))[:16]
            n = 0
            while f"{base}.{n}" in rows:
                n += 1
            ident = f"{base}.{n}"
        entry = {"cols": cells}
        account = row.get("user_id") or owner_of.get(recipe)
        if name == "users":
            account = row["id"]
        if account:
            entry["account"] = account
        if recipe:
            entry["recipe"] = recipe
        if name in EXPIRING and row.get("expires_at"):
            entry["expires"] = str(row["expires_at"])
        if name in DRAFT_CHILDREN:
            entry["draft"] = row.get("draft_id")
        if name == "recipe_chat_messages" and row.get("status") == "pending":
            entry["pending"] = True
        if name == "sync_deletions":
            entry["deleted"] = [row["kind"], row["id"]]
        if name in ("sync_counter", "sync_docs"):
            entry["seq"] = row["seq"]
        rows[ident] = entry
    return {"columns": columns, "rows": rows}


def now():
    return datetime.datetime.now(datetime.timezone.utc).isoformat(timespec="seconds")


def expired(stamp, at):
    try:
        when = datetime.datetime.fromisoformat(stamp.replace("Z", "+00:00"))
        if when.tzinfo is None:
            when = when.replace(tzinfo=datetime.timezone.utc)
        return when <= datetime.datetime.fromisoformat(at)
    except ValueError:
        return False


def compare(before, after, new_migrations=()):
    """[(allowed, table, id, column, what)]. Only rules listed here allow a change."""
    if before["format"] != FORMAT or after["format"] != FORMAT:
        raise Bad("fingerprint of another version")
    if before["key_id"] != after["key_id"]:
        raise Bad("fingerprints were made with different keys")
    out = []

    def add(allowed, table, ident="-", column="-", what=""):
        out.append((bool(allowed), table, ident, column, what))

    at = after["taken_at"]
    for name, old in before["tables"].items():
        new = after["tables"].get(name)
        if new is None:
            add(False, name, what="table missing")
            continue
        for column in old["columns"]:
            if column not in new["columns"]:
                add(False, name, column=column, what="column missing")
        for column in new["columns"]:
            if column not in old["columns"]:
                add(True, name, column=column, what="column added")
        for ident, row in old["rows"].items():
            other = new["rows"].get(ident)
            if other is None:
                add(may_vanish(name, row, before, at), name, ident, what="row missing")
                continue
            for column, value in row["cols"].items():
                if column in other["cols"] and other["cols"][column] != value:
                    add(may_change(name, column, row, other), name, ident, column, "changed")
        for ident in new["rows"]:
            if ident not in old["rows"]:
                add(name == "_sqlx_migrations" and ident in new_migrations,
                    name, ident, what="row added")
    for name, new in after["tables"].items():
        if name not in before["tables"]:
            add(not new["rows"], name, what=f"table added with {len(new['rows'])} row(s)")
    for table, n in after["orphans"].items():
        if n > before["orphans"].get(table, 0):
            add(False, table, what="new foreign key orphans")
    def migrations(fp):
        return set(fp["tables"].get("_sqlx_migrations", {"rows": {}})["rows"])

    migrated = bool((migrations(after) - migrations(before)) & set(new_migrations))
    for item, sql in before["schema"].items():
        if item.startswith("table:"):
            continue
        if item not in after["schema"]:
            add(migrated, item, what="schema object missing")
        elif after["schema"][item] != sql:
            add(migrated, item, what="schema object changed")
    return out


def may_vanish(table, row, before, at):
    if table in EXPIRING:
        return "expires" in row and expired(row["expires"], at)
    if table in DRAFT_CHILDREN:
        draft = before["tables"].get("ai_drafts", {"rows": {}})["rows"].get(row.get("draft"))
        return draft is not None and "expires" in draft and expired(draft["expires"], at)
    return False


def may_change(table, column, old, new):
    if table in ("sync_counter", "sync_docs") and column == "seq":
        return new["seq"] > old["seq"]
    # An answer still being written when the app stopped is marked failed at start.
    return (table == "recipe_chat_messages" and old.get("pending", False)
            and column in ("status", "content", "change_state"))


def losses(before, after):
    """Rows of the tables that matter most, gone without a deletion record."""
    recorded = {tuple(r["deleted"]) for r in
                after["tables"].get("sync_deletions", {"rows": {}})["rows"].values()}
    return [(table, ident) for table, kind in LEDGER.items()
            for ident in before["tables"].get(table, {"rows": {}})["rows"]
            if ident not in after["tables"].get(table, {"rows": {}})["rows"]
            and (kind, ident) not in recorded]


def summary(fp):
    lines = [f"{len(fp['accounts'])} accounts, {len(fp['tables'])} tables"]
    for i, account in enumerate(fp["accounts"]):
        counts = {name: sum(r.get("account") == account for r in t["rows"].values())
                  for name, t in fp["tables"].items()}
        lines.append(f"account {i + 1} {account}: " + ", ".join(
            f"{k} {v}" for k, v in counts.items() if v))
    for recipe in fp["tables"]["recipes"]["rows"]:
        h, counts = hashlib.sha256(), {}
        for name, t in sorted(fp["tables"].items()):
            for ident, row in sorted(t["rows"].items()):
                if row.get("recipe") == recipe and not name.startswith("sync_"):
                    counts[name] = counts.get(name, 0) + 1
                    h.update(json.dumps([name, ident, sorted(row["cols"].items())]).encode())
        lines.append(f"  recipe {recipe} {h.hexdigest()[:16]}: " + ", ".join(
            f"{k.removeprefix('recipe_')} {v}" for k, v in counts.items() if k != "recipes"))
    return lines


def report(found, show_allowed=False):
    lines = [f"{'expected' if ok else 'DIFFERENT'}: {t} {i} {c} {w}"
             for ok, t, i, c, w in found if show_allowed or not ok]
    expected = sum(f[0] for f in found)
    return lines + [f"{len(found) - expected} difference(s), {expected} expected change(s)"]


def save(fp, path):
    fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
    with os.fdopen(fd, "w") as f:
        json.dump(fp, f)
        f.flush()
        os.fsync(f.fileno())


def main():
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = p.add_subparsers(dest="cmd", required=True)
    t = sub.add_parser("take")
    t.add_argument("database")
    t.add_argument("out")
    t.add_argument("--key", required=True)
    s = sub.add_parser("summary")
    s.add_argument("file")
    c = sub.add_parser("compare")
    c.add_argument("before")
    c.add_argument("after")
    c.add_argument("--migration", action="append", default=[], help="migration the change may add")
    c.add_argument("--all", action="store_true", help="also list expected changes")
    a = p.parse_args()
    try:
        if a.cmd == "take":
            fp = take(a.database, load_key(a.key))
            save(fp, a.out)
            print("\n".join(summary(fp)))
        elif a.cmd == "summary":
            with open(a.file) as f:
                print("\n".join(summary(json.load(f))))
        else:
            with open(a.before) as f, open(a.after) as g:
                found = compare(json.load(f), json.load(g), a.migration)
            print("\n".join(report(found, a.all)))
            return 0 if all(x[0] for x in found) else 1
    except (Bad, OSError, ValueError, KeyError) as e:
        print(f"fingerprint: {e}", file=sys.stderr)
        return 2
    return 0


if __name__ == "__main__":
    sys.exit(main())
