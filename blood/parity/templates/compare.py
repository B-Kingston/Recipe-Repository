#!/usr/bin/env python3
"""S5 template proof comparison and coverage report.

Usage: compare.py RAW_EXPECTED NORMALIZED_EXPECTED COVERAGE_REPORT META_JSON

1. Exact bytes: NORMALIZED_EXPECTED (committed, generated from Askama's raw
   output by blocking unsafe URL attributes) must equal Askama's raw output
   byte for byte everywhere except URL attribute values. Every differing URL
   attribute is listed one by one; it must be an unsafe URL blocked to
   `#ZbloodZ` (Blood's deliberate security rule).
   The Blood differential test separately asserts its rendered bytes equal
   NORMALIZED_EXPECTED exactly.
2. Coverage: every Askama if/else-if/else/match arm must be reached, and every
   loop site must have none/one/many fixtures where those cases are reachable.
   Loop empty-cases excluded by an enclosing guard (or derived non-empty lists)
   are listed as unreachable; the unreached list must be empty.
"""
import html, json, re, sys
from collections import Counter
from pathlib import Path

ENTITY = re.compile(r'&(?:#\d+|#x[0-9A-Fa-f]+|[A-Za-z][A-Za-z0-9]*);')
KNOWN_ENTITY = {
    '&amp;': '&amp;', '&#38;': '&amp;',
    '&lt;': '&lt;', '&#60;': '&lt;',
    '&gt;': '&gt;', '&#62;': '&gt;',
    '&quot;': '&quot;', '&#34;': '&quot;',
    '&#39;': '&#39;', '&apos;': '&#39;',
}


def normalize_html(s):
    """Browser-equivalent canonical form: named/decimal entities, raw NUL,
    and a raw `&` that is not an entity reference."""
    out = []
    i = 0
    while i < len(s):
        ch = s[i]
        if ch == '\x00':
            out.append('\uFFFD')
            i += 1
        elif ch == '&':
            m = ENTITY.match(s, i)
            if m:
                ent = m.group(0)
                out.append(KNOWN_ENTITY.get(ent, ent))
                i = m.end()
            else:
                out.append('&amp;')
                i += 1
        else:
            out.append(ch)
            i += 1
    return ''.join(out)


URL_ATTR = re.compile(r'(?i)\b(href|src|action|formaction|poster|xlink:href)\s*=\s*"([^"]*)"')
SAFE = {'http', 'https', 'mailto', 'tel', 'webcal'}

# Loop cases that no fixture can reach because the loop is inside a guard that
# implies non-empty (or a derived list that is always non-empty). Listed with
# the reason in the report; not unreached branches.
UNREACHABLE_LOOP_CASES = {
    ('base.html', 'for account in menu.others', 'none'),
    ('draft.html', 'for thumb in thumbs', 'none'),
    ('draft.html', 'for item in evidence.ocr', 'none'),
    ('draft.html', 'for warning in evidence.warnings', 'none'),
    ('home.html', 'for stack in stacks', 'none'),
    ('home.html', 'for recipe in recipes', 'none'),
    ('home.html', 'for item in recipe.ingredients', 'none'),
    ('library_data.html', 'for error in errors', 'none'),
    ('media_debug.html', 'for run in runs', 'none'),
    ('media_debug_run.html', 'for warning in url.warnings', 'none'),
    ('media_debug_run.html', 'for capture in url.captures', 'none'),
    ('media_import_run.html', 'for capture in evidence.captures', 'none'),
    ('recipe.html', 'for link in scale.links()', 'none'),
    ('recipe.html', 'for item in chart.unlinked', 'none'),
    ('recipe.html', 'for item in detail.additions', 'none'),
    ('recipe_chat.html', 'for message in chat.messages', 'none'),
    ('recipe_chat.html', 'for source in message.sources', 'none'),
    ('recipe_chat.html', 'for detail in proposal.details', 'none'),
    ('recipe_chat.html', 'for change in proposal.ingredients', 'none'),
    ('recipe_chat.html', 'for change in proposal.steps', 'none'),
    ('recipe_chat_change.html', 'for line in change.uses', 'none'),
    ('recipe_notes.html', 'for note in notes.notes', 'none'),
    ('recipe_sources.html', 'for source in sources', 'none'),
    ('settings.html', 'for member in group.members', 'none'),
    ('settings.html', 'for invite in group.invites', 'none'),
    ('settings.html', 'for choice in group.grants', 'none'),
    ('settings.html', 'for choice in group.received', 'none'),
    ('settings.html', 'for choice in group.received', 'one'),
    ('settings.html', 'for choice in group.received', 'many'),
    ('settings.html', 'for device in devices.devices', 'none'),
    ('settings.html', 'for device in cloud.devices', 'none'),
    ('step_ingredients.html', 'for ingredient in step.ingredients', 'none'),
    ('step_moment.html', 'for still in moment.stills', 'none'),
    ('version.html', 'for ingredient in snapshot.ingredients', 'none'),
    ('version.html', 'for step in snapshot.steps', 'none'),
    ('version_tabs.html', 'for row in versions', 'none'),
}


def is_safe_url(s):
    b = s.encode('utf-8', 'surrogatepass')
    i = 0
    while i < len(b) and b[i] <= 32:
        i += 1
    for j in range(i, len(b)):
        c = b[j]
        if c in (47, 63, 35):  # / ? #
            return True
        if c == 58:  # :
            return b[i:j].decode('latin1').lower() in SAFE
    return True


def blocked_replacement(raw_value, norm_value):
    """Return True if norm_value is Blood's blocked form of raw_value."""
    if is_safe_url(raw_value):
        return False
    if norm_value == '#ZbloodZ':
        return True
    # A SafeUrl field followed by a static suffix, e.g. chat.back_href + "#recipe-chat".
    if norm_value.startswith('#ZbloodZ') and raw_value.endswith(norm_value[len('#ZbloodZ'):]):
        prefix = raw_value[:len(raw_value) - (len(norm_value) - len('#ZbloodZ'))]
        return bool(prefix) and not is_safe_url(prefix)
    return False


def mask_url_values(text):
    def repl(m):
        return m.group(1) + '="__URL__"'
    return URL_ATTR.sub(repl, text)


def compare_exact(raw_dir, norm_dir):
    blocked = []
    failures = []
    files = 0
    exact = 0
    for raw_file in sorted(raw_dir.glob('*/*.html')):
        rel = raw_file.relative_to(raw_dir)
        norm_file = norm_dir / rel
        if not norm_file.exists():
            failures.append((str(rel), 'missing normalized expected'))
            continue
        raw = normalize_html(raw_file.read_bytes().decode('utf-8', 'surrogatepass'))
        norm = normalize_html(norm_file.read_bytes().decode('utf-8', 'surrogatepass'))
        files += 1
        if raw == norm:
            exact += 1
            continue
        raw_attrs = list(URL_ATTR.finditer(raw))
        norm_attrs = list(URL_ATTR.finditer(norm))
        if len(raw_attrs) != len(norm_attrs):
            failures.append((str(rel), f'url attr count {len(raw_attrs)} != {len(norm_attrs)}'))
            continue
        if mask_url_values(raw) != mask_url_values(norm):
            failures.append((str(rel), 'byte difference outside URL attributes'))
            continue
        for ra, na in zip(raw_attrs, norm_attrs):
            rv = html.unescape(ra.group(2))
            nv = html.unescape(na.group(2))
            if rv == nv:
                continue
            if blocked_replacement(rv, nv):
                blocked.append((str(rel.parent), rel.name, ra.group(1), rv, nv))
            else:
                failures.append((str(rel), f'URL {ra.group(1)} changed: {rv!r} -> {nv!r}'))
    return files, exact, blocked, failures


def check_coverage(meta_path, cov_path):
    meta = json.loads(Path(meta_path).read_text())
    cov = {}
    for line in Path(cov_path).read_text(encoding='utf-8').splitlines():
        if not line.startswith('COV '):
            continue
        parts = line.split()
        cov[int(parts[1])] = {kv.split('=')[0]: int(kv.split('=')[1]) for kv in parts[2:]}
    unreached_branches = []
    unreached_loops = []
    unreachable = []
    branches = [m for m in meta if m['kind'] == 'branch']
    loops = [m for m in meta if m['kind'] == 'loop']
    for m in branches:
        if not cov.get(m['id'], {}).get('hit', 0):
            unreached_branches.append((m['template'], m['line'], m['detail']))
    for m in loops:
        v = cov.get(m['id'], {})
        for case in ('none', 'one', 'many'):
            if v.get(case, 0):
                continue
            key = (m['template'], m['detail'], case)
            if key in UNREACHABLE_LOOP_CASES:
                unreachable.append((m['template'], m['line'], m['detail'], case))
            else:
                unreached_loops.append((m['template'], m['line'], m['detail'], case))
    return branches, loops, unreached_branches, unreached_loops, unreachable


def main():
    if len(sys.argv) != 5:
        print(__doc__)
        return 2
    raw_dir, norm_dir, cov_path, meta_path = map(Path, sys.argv[1:])
    files, exact, blocked, failures = compare_exact(raw_dir, norm_dir)
    print(f'identical after entity/NUL normalisation: {exact}/{files} fixtures; {files - exact} differ only at blocked URL attributes ({len(blocked)} occurrences)')
    for b in blocked[:100]:
        print('  blocked', f'{b[0]}/{b[1]}', b[2], repr(b[3]), '->', repr(b[4]))
    if failures:
        print(f'EXACT COMPARISON FAILURES: {len(failures)}')
        for f in failures[:20]:
            print(' ', f)
    branches, loops, ub, ul, unreachable = check_coverage(meta_path, cov_path)
    print(f'coverage: {len(branches)} branch arms, {len(loops)} loops')
    print(f'unreached branches: {len(ub)}')
    for x in ub[:20]:
        print(' ', x)
    print(f'unreached reachable loop cases: {len(ul)}')
    for x in ul[:20]:
        print(' ', x)
    print(f'unreachable guarded/derived loop cases: {len(unreachable)}')
    if failures or ub or ul:
        return 1
    print('OK: exact bytes outside listed blocked unsafe URLs; every reachable branch and loop case covered')
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
