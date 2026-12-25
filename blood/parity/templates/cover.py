#!/usr/bin/env python3
"""Instrument Askama templates for coverage.

Usage: cover.py TEMPLATE_DIR OUT_TEMPLATE_DIR METADATA_JSON

Branches: every if/else-if/else/end-if arm and every match/when arm gets a
`crate::cov(id)` call (emits nothing). Loops: each loop body asks
`crate::cov_last(id, loop.index0)` on its last iteration (one vs many) and the
loop `else` arm asks `crate::cov_empty(id)` (none).
"""
import json, re, sys
from pathlib import Path

src = Path(sys.argv[1]); out = Path(sys.argv[2]); meta_path = Path(sys.argv[3])
out.mkdir(parents=True, exist_ok=True)
TOKEN = re.compile(r"\{%.*?%\}", re.S)
meta = []
next_id = 0

def new_id(kind, template, line, detail):
    global next_id
    i = next_id; next_id += 1
    meta.append({"id": i, "kind": kind, "template": template, "line": line, "detail": detail})
    return i

def cov(i):
    return "{%% let _cov = crate::cov(%d) %%}" % i

def cov_last(i):
    return "{%% if loop.last %%}{%% let _cov = crate::cov_last(%d, loop.index0) %%}{%% endif %%}" % i

def cov_empty(i):
    return "{%% let _cov = crate::cov_empty(%d) %%}" % i

for path in sorted(src.glob("*.html")):
    text = path.read_text()
    pieces = []
    pos = 0
    stack = []  # {kind: if|for|match, ...}
    for m in TOKEN.finditer(text):
        pieces.append(text[pos:m.start()])
        pos = m.end()
        raw = m.group(0)
        inner = raw[2:-2].strip()
        line = text.count("\n", 0, m.start()) + 1
        if inner.startswith("if "):
            bid = new_id("branch", path.name, line, inner)
            pieces.append(raw + cov(bid))
            stack.append({"kind": "if", "line": line, "cond": inner, "has_else": False})
        elif inner.startswith("else if "):
            assert stack and stack[-1]["kind"] == "if", (path.name, line, inner)
            bid = new_id("branch", path.name, line, inner)
            pieces.append(raw + cov(bid))
        elif inner == "else":
            assert stack and stack[-1]["kind"] == "if", (path.name, line, inner)
            bid = new_id("branch", path.name, line, "else of " + stack[-1]["cond"])
            stack[-1]["has_else"] = True
            pieces.append(raw + cov(bid))
        elif inner == "endif":
            f = stack.pop()
            assert f["kind"] == "if"
            if not f["has_else"]:
                fid = new_id("branch", path.name, f["line"], "FALSE of " + f["cond"])
                pieces.append("{% else %}" + cov(fid) + raw)
            else:
                pieces.append(raw)
        elif inner.startswith("for "):
            lid = new_id("loop", path.name, line, inner)
            pieces.append(raw + cov_last(lid))
            stack.append({"kind": "for", "lid": lid})
        elif inner == "endfor":
            f = stack.pop()
            assert f["kind"] == "for"
            pieces.append("{% else %}" + cov_empty(f["lid"]) + raw)
        elif inner.startswith("match "):
            stack.append({"kind": "match"})
            pieces.append(raw)
        elif inner.startswith("when "):
            assert stack and stack[-1]["kind"] == "match", (path.name, line, inner)
            bid = new_id("branch", path.name, line, inner)
            pieces.append(raw + cov(bid))
        elif inner == "endmatch":
            assert stack and stack[-1]["kind"] == "match", (path.name, line, inner)
            stack.pop()
            pieces.append(raw)
        else:
            pieces.append(raw)
    pieces.append(text[pos:])
    assert not stack, (path.name, stack)
    (out / path.name).write_text("".join(pieces))

meta_path.parent.mkdir(parents=True, exist_ok=True)
meta_path.write_text(json.dumps(meta, ensure_ascii=False, indent=1))
print(f"instrumented {len(list(src.glob('*.html')))} templates: {len(meta)} sites ({sum(1 for m in meta if m['kind']=='branch')} branches, {sum(1 for m in meta if m['kind']=='loop')} loops)")
