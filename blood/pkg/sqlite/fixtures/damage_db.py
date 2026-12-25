#!/usr/bin/env python3
"""Build a small damaged SQLite database for check_database tests.

Usage: damage_db.py OUT kind   (kind: free_dup | free_count)
"""
import os
import sqlite3
import struct
import sys


def main():
    if len(sys.argv) != 3:
        return 2
    out, kind = sys.argv[1], sys.argv[2]
    if os.path.exists(out):
        os.unlink(out)
    con = sqlite3.connect(out)
    con.execute("PRAGMA journal_mode=DELETE")
    con.execute("CREATE TABLE t(id INTEGER PRIMARY KEY, body BLOB NOT NULL)")
    con.executemany("INSERT INTO t(body) VALUES(?)", [(b"x" * 1200,) for _ in range(300)])
    con.commit()
    con.execute("DELETE FROM t WHERE id > 20")
    if kind == "walk":
        con.execute("CREATE TABLE _sqlx_migrations(version INTEGER PRIMARY KEY, description TEXT, success INTEGER, checksum BLOB, execution_time INTEGER)")
        con.execute("INSERT INTO _sqlx_migrations(version) VALUES (100)")
    con.commit()
    ps = con.execute("PRAGMA page_size").fetchone()[0]
    fl = con.execute("PRAGMA freelist_count").fetchone()[0]
    root = con.execute("SELECT rootpage FROM sqlite_schema WHERE name='t'").fetchone()[0]
    con.close()
    with open(out, "r+b") as f:
        if kind == "walk":
            for off in range(4096, 4496, 17):
                f.seek(off)
                b = f.read(1)
                f.seek(off)
                f.write(bytes([b[0] ^ 0x5A]))
        else:
            f.seek(32)
            trunk = struct.unpack(">I", f.read(4))[0]
            if kind == "free_count":
                f.seek(36)
                f.write(struct.pack(">I", fl + 3))
            elif kind == "free_dup":
                if trunk == 0:
                    raise SystemExit("no freelist trunk")
                leaf_offset = (trunk - 1) * ps + 8
                f.seek(leaf_offset)
                f.write(struct.pack(">I", root))
            else:
                raise SystemExit(f"unknown kind {kind}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
