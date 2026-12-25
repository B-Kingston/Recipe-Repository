#!/usr/bin/env python3
"""C SQLite full check of a database copy (used by sqlite.check_database)."""
import sys

try:
    import sqlite3
except Exception as e:  # pragma: no cover - image without the sqlite3 module
    print(f"c_sqlite: Python sqlite3 module missing: {e}", file=sys.stderr)
    sys.exit(2)


def cells(row):
    return "|".join("" if v is None else str(v) for v in row)



REQUIRED_TABLES = (
    "users",
    "recipes",
    "recipe_blocks",
    "recipe_versions",
    "recipe_notes",
    "recipe_chat_messages",
    "sync_counter",
    "sync_docs",
    "sync_deletions",
    "sync_changes",
)


def schema_problems(con):
    problems = []
    try:
        names = {r[0] for r in con.execute(
            "SELECT name FROM sqlite_schema WHERE type='table' AND name NOT LIKE 'sqlite_%'"
        ).fetchall()}
    except sqlite3.Error as e:
        return [f"schema unreadable: {e}"]
    missing = [t for t in REQUIRED_TABLES if t not in names]
    if len(missing) == len(REQUIRED_TABLES):
        return ["fresh install before setup: database has no app tables, migration rows or accounts yet"]
    if missing:
        problems.append("missing app tables: " + ", ".join(missing))
    if "_sqlx_migrations" in names:
        try:
            rows = con.execute("SELECT count(*) FROM _sqlx_migrations").fetchone()[0]
            if int(rows) == 0:
                problems.append("database has no migration rows")
        except sqlite3.Error as e:
            problems.append(f"migration rows unreadable: {e}")
    if "users" in names:
        try:
            users = con.execute("SELECT count(*) FROM users").fetchone()[0]
            if int(users) == 0:
                problems.append("fresh install before setup: database has no accounts yet")
        except sqlite3.Error as e:
            problems.append(f"users unreadable: {e}")
    return problems


def main():
    args = sys.argv[1:]
    integrity_only = False
    if len(args) == 2 and args[0] == "--integrity":
        integrity_only = True
        args = args[1:]
    if len(args) != 1:
        print("usage: check-db.py [--integrity] PATH", file=sys.stderr)
        return 2
    path = args[0]
    problems = []
    try:
        con = sqlite3.connect(path)
    except sqlite3.Error as e:
        print(f"c_sqlite: open failed: {e}")
        return 1
    try:
        for name, stmt in (
            ("integrity_check", "PRAGMA integrity_check"),
            ("quick_check", "PRAGMA quick_check"),
        ):
            try:
                rows = con.execute(stmt).fetchall()
            except sqlite3.Error as e:
                problems.append(f"c_sqlite: {name}: {e}")
                continue
            values = [cells(r) for r in rows]
            if values != ["ok"]:
                for value in values:
                    problems.append(f"c_sqlite: {name}: {value}")
        if not integrity_only:
            try:
                rows = con.execute("PRAGMA foreign_key_check").fetchall()
            except sqlite3.Error as e:
                problems.append(f"c_sqlite: foreign_key_check: {e}")
            else:
                for row in rows:
                    problems.append(f"c_sqlite: foreign_key_check: {cells(row)}")
            for problem in schema_problems(con):
                problems.append(f"c_sqlite: {problem}")
    finally:
        con.close()
    if problems:
        print("\n".join(problems))
        return 1
    print("ok")
    return 0


if __name__ == "__main__":
    sys.exit(main())
