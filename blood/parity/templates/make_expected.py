#!/usr/bin/env python3
"""Turn Askama's raw pages into the pages Blood must produce.

Usage: make_expected.py RAW_DIR OUT_DIR
The only change is the views' URL rule: an href or src whose value has a scheme
other than http, https, mailto, tel or webcal becomes #ZbloodZ. The chat's
return link keeps its fixed #recipe-chat suffix.
"""
import html, re, sys
from pathlib import Path

ATTR = re.compile(rb'\b(href|src)="([^"]*)"')
SAFE = {'http', 'https', 'mailto', 'tel', 'webcal'}


def safe(url):
    url = url.lstrip(''.join(map(chr, range(33))))
    for i, c in enumerate(url):
        if c in '/?#':
            return True
        if c == ':':
            return url[:i].lower() in SAFE
    return True


def fix(m):
    if safe(html.unescape(m[2].decode())):
        return m[0]
    return m[1] + b'="#ZbloodZ' + (b'#recipe-chat' if m[2].endswith(b'#recipe-chat') else b'') + b'"'


raw, out = Path(sys.argv[1]), Path(sys.argv[2])
for p in raw.glob('*/*.html'):
    q = out / p.relative_to(raw)
    q.parent.mkdir(parents=True, exist_ok=True)
    q.write_bytes(ATTR.sub(fix, p.read_bytes()))
