#!/bin/bash
# build-step1.sh TAG [COMMIT]: the Rust app of COMMIT (default main) plus
# migration 0100 from this branch. Builds from a clean export, never from the
# working tree. Nothing is started.
set -euo pipefail
tag=${1:?usage: build-step1.sh TAG [COMMIT]}
commit=${2:-main}
root=$(git -C "$(dirname "$0")" rev-parse --show-toplevel)
migration=migrations/0100_portable_sync_triggers.sql
dir=$(mktemp -d "${CUTOVER_TMP:-$HOME/.cache}/cutover-step1.XXXXXX")
trap 'rm -rf "$dir"' EXIT
git -C "$root" archive "$commit" | tar x -C "$dir"
cp "$root/$migration" "$dir/$migration"
docker build -t "$tag" "$dir"
echo "built $tag from $(git -C "$root" rev-parse --short "$commit") plus $migration"
