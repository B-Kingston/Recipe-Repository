#!/bin/sh
# Test stand-in for yt-dlp: mode and call log live in $TMPDIR/kr-media-<token>,
# where <token> is the last path segment of the /p/<token> URL passed last.
[ "$1" = "--selftest" ] && exit 0
url=""
for arg in "$@"; do url="$arg"; done
token=$(printf '%s' "$url" | sed -n 's#.*/p/\([^/]*\).*#\1#p')
root="${TMPDIR:-/tmp}/kr-media-$token"
echo "$*" >> "$root/calls.log"
case "$*" in
  *--skip-download*) printf '{"title":"Meta only","description":"D"}'; exit 0 ;;
esac
case "$(cat "$root/mode")" in
  ok)
    out=""; prev=""
    for arg in "$@"; do [ "$prev" = "-o" ] && out="$arg"; prev="$arg"; done
    printf video > "${out%\%(ext)s}mp4"
    printf '{"title":"Combined","description":"D","duration":12}' ;;
  fail) echo boom >&2; exit 1 ;;
  garbage) echo "not json" ;;
esac
