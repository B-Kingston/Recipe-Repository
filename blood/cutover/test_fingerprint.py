"""python3 -B test_fingerprint.py : the comparison on a small made-up database."""
import os
import shutil
import sqlite3
import tempfile
import unittest

import fingerprint as f

SCHEMA = """
CREATE TABLE users(id TEXT PRIMARY KEY, username TEXT);
CREATE TABLE recipes(id TEXT PRIMARY KEY, user_id TEXT, title TEXT, thumbnail_jpeg BLOB);
CREATE TABLE recipe_blocks(id TEXT PRIMARY KEY, recipe_id TEXT, text TEXT);
CREATE TABLE recipe_versions(id TEXT PRIMARY KEY, recipe_id TEXT, snapshot TEXT);
CREATE TABLE recipe_chat_messages(id TEXT PRIMARY KEY, recipe_id TEXT, content TEXT, status TEXT);
CREATE TABLE sessions(token_hash TEXT PRIMARY KEY, user_id TEXT, expires_at TEXT);
CREATE TABLE sync_counter(id INTEGER PRIMARY KEY, seq INTEGER);
CREATE TABLE sync_deletions(kind TEXT, id TEXT, deleted_at TEXT);
CREATE TABLE _sqlx_migrations(version BIGINT PRIMARY KEY);
CREATE TABLE never_heard_of(v TEXT);
CREATE TRIGGER t AFTER DELETE ON recipes BEGIN SELECT 1; END;
INSERT INTO users VALUES('u','name');
INSERT INTO recipes VALUES('r','u','SECRET TITLE',x'01'),('q','u','',NULL);
INSERT INTO recipe_blocks VALUES('b','r','1');
INSERT INTO recipe_versions VALUES('v','r','{}');
INSERT INTO recipe_chat_messages VALUES('c','r','','pending'),('d','r','x','done');
INSERT INTO sessions VALUES('old','u','2020-01-01T00:00:00Z'),('new','u','2999-01-01T00:00:00Z');
INSERT INTO sync_counter VALUES(1,5);
INSERT INTO _sqlx_migrations VALUES(34);
INSERT INTO never_heard_of VALUES('a'),('a');
"""


class Compare(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.dir)
        self.key = f.load_key(self.dir + "/key")
        self.db = self.dir + "/a.db"
        con = sqlite3.connect(self.db)
        con.executescript(SCHEMA)
        con.close()
        self.before = f.take(self.db, self.key)

    def after(self, sql):
        path = self.dir + "/b.db"
        shutil.copyfile(self.db, path)
        con = sqlite3.connect(path)
        con.executescript(sql)
        con.close()
        return f.take(path, self.key)

    def found(self, sql):
        return [x[1:4] for x in f.compare(self.before, self.after(sql), ("100",)) if not x[0]]

    def test_changes_are_named_and_content_is_not(self):
        self.assertEqual(self.found(""), [])
        after = self.after("UPDATE recipes SET title='OTHER' WHERE id='r'")
        found = f.compare(self.before, after)
        self.assertEqual([x[1:4] for x in found], [("recipes", "r", "title")])
        text = str(self.before) + str(after) + "".join(f.report(found) + f.summary(after))
        self.assertNotIn("SECRET TITLE", text)
        self.assertNotIn("OTHER", text)

    def test_small_changes_count(self):
        for sql, want in (
            ("UPDATE recipes SET title=NULL WHERE id='q'", ("recipes", "q", "title")),
            ("UPDATE recipes SET thumbnail_jpeg='\x01' WHERE id='r'", ("recipes", "r", "thumbnail_jpeg")),
            ("UPDATE recipe_blocks SET text='1 '", ("recipe_blocks", "b", "text")),
            ("DELETE FROM recipe_versions", ("recipe_versions", "v", "-")),
            ("INSERT INTO recipes VALUES('n','u','',NULL)", ("recipes", "n", "-")),
            ("DROP TABLE recipe_chat_messages", ("recipe_chat_messages", "-", "-")),
            ("DROP TRIGGER t", ("trigger:t", "-", "-")),
            ("DELETE FROM sessions WHERE token_hash='new'", None),
            ("UPDATE sync_counter SET seq=4", ("sync_counter", "1", "seq")),
            ("DELETE FROM never_heard_of WHERE rowid=1", None),
        ):
            found = self.found(sql)
            self.assertEqual(len(found), 1, sql)
            if want:
                self.assertEqual(found[0], want)

    def test_expected_changes(self):
        for sql in ("DELETE FROM sessions WHERE token_hash='old'", "UPDATE sync_counter SET seq=9",
                    "UPDATE recipe_chat_messages SET status='failed',content='x' WHERE id='c'",
                    "INSERT INTO _sqlx_migrations VALUES(100); DROP TRIGGER t; CREATE TABLE n(x)"):
            self.assertEqual(self.found(sql), [], sql)
        self.assertEqual(len(self.found("INSERT INTO _sqlx_migrations VALUES(101)")), 1)
        self.assertEqual(len(self.found("UPDATE recipe_chat_messages SET status='failed' WHERE id='d'")), 1)

    def test_losses(self):
        gone = "DELETE FROM recipes WHERE id='q';"
        self.assertEqual(f.losses(self.before, self.after(gone)), [("recipes", "q")])
        self.assertEqual(f.losses(self.before, self.after(
            gone + "INSERT INTO sync_deletions VALUES('recipe','q','')")), [])

    def test_refusals(self):
        open(self.dir + "/empty", "w").close()
        with open(self.db, "rb") as g:
            data = bytearray(g.read())
        data[8192:12288] = b"X" * 4096
        with open(self.dir + "/damaged", "wb") as g:
            g.write(data)
        for name in ("empty", "missing", "damaged"):
            with self.assertRaises(f.Bad, msg=name):
                f.take(f"{self.dir}/{name}", self.key)
        other = f.take(self.db, f.load_key(self.dir + "/key2"))
        with self.assertRaises(f.Bad):
            f.compare(self.before, other)
        self.assertEqual(os.stat(self.dir + "/key").st_mode & 0o777, 0o600)


if __name__ == "__main__":
    unittest.main()
