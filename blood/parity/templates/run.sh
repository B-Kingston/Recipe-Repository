#!/usr/bin/env bash
# The template proof: Askama (Rust) and Blood must give the same bytes.
#
#   run.sh             check the committed set, then a large generated set
#   run.sh --update    also rewrite the committed expected/ pages from Askama
#
# The committed fixtures/ and expected/ are a small set that reaches every
# template branch and loop case; tools/gate checks Blood against them. Only this
# script runs Askama itself, so run it after every change to templates/.
set -euo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
REPO=$(cd "$HERE/../../.." && pwd)
CACHE_ROOT=${S5_CACHE:-$HOME/.cache/blood-port/s5}
WORK=${S5_WORK:-$CACHE_ROOT/parity-run}
CARGO_HOME_DIR=${S5_CARGO_HOME:-$CACHE_ROOT/cargo-home}
TARGET=${S5_TARGET:-$CACHE_ROOT/parity-target}
SEED=${S5_SEED:-11}
VIEWS=$REPO/blood/pkg/views
rm -rf "$WORK"
mkdir -p "$WORK" "$CARGO_HOME_DIR" "$TARGET"

python3 "$VIEWS/gen_templates.py" "$WORK/templates_gen.blood" > /dev/null
cmp "$WORK/templates_gen.blood" "$VIEWS/templates_gen.blood" || {
  echo "templates_gen.blood is out of date: run python3 pkg/views/gen_templates.py" >&2; exit 1; }

# The large set: hand-made pages plus random hostile ones, with and without unsafe URLs.
mkdir -p "$WORK/large/fixtures" "$WORK/py/fixtures"
cp "$HERE/gen_new_fixtures.py" "$WORK/py/"
cp -r "$HERE/fixtures/recipe" "$HERE/fixtures/settings" "$WORK/py/fixtures/"
cp "$VIEWS/testdata/recipe_0000.json" "$WORK/py/fixtures/recipe/0000.json"
cp "$VIEWS/testdata/settings_0000.json" "$WORK/py/fixtures/settings/0000.json"
python3 "$WORK/py/gen_new_fixtures.py" > /dev/null
python3 "$HERE/gen_random.py" "$VIEWS" "$WORK/random" 600 150 "$SEED"
python3 "$HERE/gen_random.py" "$VIEWS" "$WORK/unsafe" 200 60 "$SEED" unsafe
for page in "$WORK"/random/*; do
  name=$(basename "$page"); mkdir -p "$WORK/large/fixtures/$name"
  for set in py/fixtures random unsafe; do
    for f in "$WORK/$set/$name"/*.json; do cp "$f" "$WORK/large/fixtures/$name/${set%%/*}_$(basename "$f")"; done
  done
done

python3 "$HERE/cover.py" "$REPO/templates" "$WORK/cov/templates" "$WORK/cov/meta.json"
mkdir -p "$WORK/cov-crate/src"
cp "$HERE/src/main.rs" "$WORK/cov-crate/src/main.rs"
cp "$HERE/Cargo.lock" "$WORK/cov-crate/Cargo.lock"
sed 's/name = "s5-oracle"/name = "s5-oracle-cov"/' "$HERE/Cargo.toml" > "$WORK/cov-crate/Cargo.toml"
printf '[general]\ndirs = ["/work/cov/templates"]\n' > "$WORK/cov-crate/askama.toml"

offline=""
if [ -d "$CARGO_HOME_DIR/registry" ]; then offline="--offline"; fi
if ! timeout 600 docker run --rm --log-driver none --user "$(id -u):$(id -g)" --cpus 3 --memory 4g \
  -v "$REPO":/src:ro -v "$CARGO_HOME_DIR":/cargo -v "$TARGET":/target -v "$WORK":/work \
  -e CARGO_HOME=/cargo -e CARGO_TARGET_DIR=/target -w /src/blood/parity/templates \
  rust:1.88-slim sh -c "set -e
    # Worktrees share this target under one path, so cargo may not see that templates changed.
    cargo clean --release -p s5-oracle 2>/dev/null || true
    cargo build --release --locked $offline -q
    /target/release/s5-oracle render-all /src/blood/parity/templates/fixtures /work/small_raw
    /target/release/s5-oracle render-all /work/large/fixtures /work/large_raw
    cd /work/cov-crate
    cargo clean --release -p s5-oracle-cov 2>/dev/null || true
    cargo build --release $offline -q
    /target/release/s5-oracle-cov render-all /src/blood/parity/templates/fixtures /work/cov_expected --cov > /work/cov_report.txt" \
  > "$WORK/oracle.log" 2>&1; then
  echo "oracle build/render failed:" >&2; tail -80 "$WORK/oracle.log" >&2; exit 1
fi

python3 "$HERE/make_expected.py" "$WORK/small_raw" "$WORK/small_expected"
python3 "$HERE/make_expected.py" "$WORK/large_raw" "$WORK/large/expected"
if [ "${1:-}" = --update ]; then
  rm -rf "$HERE/expected"; cp -r "$WORK/small_expected" "$HERE/expected"
fi
diff -rq "$WORK/small_expected" "$HERE/expected" || {
  echo "expected/ is not what Askama renders now: check the change, then run.sh --update" >&2; exit 1; }

cd "$REPO/blood"
timeout 600 tools/bd blood test pkg/views/views_tests.blood pkg/views/differential_tests.blood --engine native
BD_MOUNTS="$WORK/large:/parity_in:ro" timeout 900 tools/bd blood test --release pkg/views -k "differential:"

python3 "$HERE/compare.py" "$WORK/small_raw" "$HERE/expected" "$WORK/cov_report.txt" "$WORK/cov/meta.json"
echo "large set: $(find "$WORK/large/expected" -name '*.html' | wc -l) pages identical"
