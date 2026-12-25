#!/usr/bin/env python3
"""Ask an app for every page, photo, version, note, chat and export of every account.

Runs inside a trial container (stdin: JSON {"tokens": [...], "paths": [...]}),
and prints JSON {"<account> <path>": [status, content type, body in base64]}.
Its functions also list the paths and compare two results; cutover.py uses them.
"""
import base64
import http.client
import json
import re
import sqlite3
import sys
import urllib.parse


def crawl(tokens, paths, host="127.0.0.1", port=3000):
    out = {}
    for account, token in enumerate(tokens, 1):
        con = http.client.HTTPConnection(host, port, timeout=30)
        for path in paths:
            for last in (False, True):
                try:
                    con.request("GET", path, headers={"Cookie": f"recipe_session={token}"})
                    r = con.getresponse()
                    body = r.read()
                    break
                except (OSError, http.client.HTTPException):
                    con.close()
                    if last:
                        raise
            out[f"{account} {path}"] = [
                r.status, r.getheader("Content-Type", "").replace(" ", "").lower(),
                base64.b64encode(body).decode()]
    return out


def all_paths(database):
    db = sqlite3.connect(f"file:{database}?mode=ro&immutable=1", uri=True)
    try:
        paths = ["/", "/recipes/new", "/ai/generate", "/settings", "/settings/library-data",
                 "/settings/library-data/export", "/settings/display", "/settings/password",
                 "/settings/delete-account", "/accounts/new", "/display.css", "/healthz",
                 "/?folder=unsorted", "/?q=salt", "/?q=chicken+soup"]
        for column in ("folder", "cuisine"):
            for (name,) in db.execute(
                    f"SELECT DISTINCT {column} FROM recipes WHERE {column} IS NOT NULL ORDER BY 1"):
                paths.append("/?folder=" + urllib.parse.quote(name))
        for (r,) in db.execute("SELECT id FROM recipes ORDER BY id"):
            paths += [f"/recipes/{r}{p}" for p in ("", "/thumbnail", "/chat", "/export", "/delete",
                                                   "?edit_meta=true", "?servings=7", "?view=chart",
                                                   "?view=chart&step=1")]
        for r, b in db.execute("SELECT recipe_id,id FROM recipe_blocks ORDER BY id"):
            paths.append(f"/recipes/{r}?edit={b}")
        for r, v in db.execute("SELECT recipe_id,version FROM recipe_versions ORDER BY 1,2"):
            paths.append(f"/recipes/{r}/versions/{v}")
        for r, s in db.execute("SELECT recipe_id,seconds FROM recipe_moment_stills ORDER BY 1,2"):
            paths.append(f"/recipes/{r}/stills/{s}")
        for r, n in db.execute("SELECT recipe_id,id FROM recipe_notes ORDER BY id"):
            paths.append(f"/recipes/{r}/notes/{n}/photo")
        return paths
    finally:
        db.close()


def normal(kind, body):
    if kind.startswith("application/json"):
        try:
            data = json.loads(body)
            if isinstance(data, dict):
                data.pop("exported_at", None)
                data.pop("exportedAt", None)
            return json.dumps(data, sort_keys=True).encode()
        except ValueError:
            return body
    if kind.startswith("text/html"):
        return re.sub(rb"\s+", b" ", body)
    return body


def compare(before, after):
    """[(serious, page, what)]: serious means a page is gone, or a picture or export differs."""
    found = []
    for page, (status, kind, body) in before.items():
        new = after.get(page)
        if new is None or new[0] != status:
            found.append((True, page, f"status {status}, now {new and new[0]}"))
        elif new[1] != kind:
            found.append((True, page, f"content type {kind}, now {new[1]}"))
        elif normal(kind, base64.b64decode(body)) != normal(kind, base64.b64decode(new[2])):
            found.append((not kind.startswith("text/"), page, "content differs"))
    return found


if __name__ == "__main__":
    job = json.load(sys.stdin)
    json.dump(crawl(job["tokens"], job["paths"]), sys.stdout)
