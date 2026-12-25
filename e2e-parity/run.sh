#!/usr/bin/env bash
# One-command browser parity suite: builds both servers, starts them on fresh
# copies of the parity seed database with the parity stub services on own
# ports/networks, runs Playwright browser tests, and writes results under
# e2e-parity/results/.
#
#   ./e2e-parity/run.sh                      # every suite
#   SUITES="behaviour htmx" ./e2e-parity/run.sh
#   KEEP_IMAGES=1 ./e2e-parity/run.sh        # keep wb-rust:main / wb-blood:join
#   REBUILD=1 ./e2e-parity/run.sh            # rebuild images from source
#   WB_BUILD_DIR=/path ./e2e-parity/run.sh   # scratch/build directory
set -uo pipefail

D=$(cd "$(dirname "$0")" && pwd)
ROOT=$(cd "$D/.." && pwd)
BUILD=${WB_BUILD_DIR:-$D/.build}
RESULTS="$D/results"
LOGS="$BUILD/logs"
PLAYWRIGHT_IMAGE=${PLAYWRIGHT_IMAGE:-mcr.microsoft.com/playwright:v1.66.1-noble}
NODE_IMAGE=${NODE_IMAGE:-node:22.23.4-bookworm-slim}
SUITES=${SUITES:-"setup pages behaviour htmx kindle dropped browsers"}
PREFIX=wb-e2e
RUST_PORT=3301
BLOOD_PORT=3302
STUB_RUST_PORT=3311
STUB_BLOOD_PORT=3312
TLS_HOSTS="auth.openai.com api.openai.com api.anthropic.com platform.claude.com claude.ai api.search.brave.com api.exa.ai api.tavily.com"
SEED="$ROOT/blood/parity/fixtures/seed.sqlite3"

mkdir -p "$BUILD" "$RESULTS" "$LOGS"

log() { printf '%s %s\n' "$(date +%H:%M:%S)" "$*"; }

docker_rm() { docker rm -f "$@" >/dev/null 2>&1 || true; }
docker_net_rm() { docker network rm "$@" >/dev/null 2>&1 || true; }

stop_all() {
  docker_rm ${PREFIX}-rust ${PREFIX}-blood ${PREFIX}-stub-rust ${PREFIX}-stub-blood
  docker_net_rm ${PREFIX}-rust-net ${PREFIX}-blood-net
}

cleanup() {
  stop_all
  if [ "${KEEP_IMAGES:-0}" != "1" ]; then
    docker image rm -f wb-rust:main wb-blood:join >/dev/null 2>&1 || true
  fi
}
trap cleanup EXIT INT TERM

ensure_tool_images() {
  local img slug
  for img in "$NODE_IMAGE" "$PLAYWRIGHT_IMAGE"; do
    if ! docker image inspect "$img" >/dev/null 2>&1; then
      slug=$(printf %s "$img" | tr '/:' '__')
      log "pulling $img"
      timeout 1200 docker pull "$img" > "$LOGS/pull-$slug.log" 2>&1 || { log "could not pull $img"; tail -10 "$LOGS/pull-$slug.log"; exit 1; }
    fi
  done
}

ensure_images() {
  if [ "${REBUILD:-0}" = "1" ] || ! docker image inspect wb-rust:main >/dev/null 2>&1; then
    log "building wb-rust:main from main (a22df27) with blood/parity/Dockerfile.rust"
    local src="$BUILD/rust-src"
    rm -rf "$src"
    mkdir -p "$src"
    git -C "$ROOT" archive a22df27 | tar -x -C "$src"
    mkdir -p "$src/blood/parity"
    cp "$ROOT/blood/parity/entrypoint.sh" "$src/blood/parity/"
    timeout 1800 docker build --progress=plain -f "$ROOT/blood/parity/Dockerfile.rust" -t wb-rust:main "$src" > "$LOGS/rust-build.log" 2>&1 || {
      log "Rust image build failed (see $LOGS/rust-build.log)"; tail -20 "$LOGS/rust-build.log"; exit 1;
    }
  fi
  if [ "${REBUILD:-0}" = "1" ] || ! docker image inspect wb-blood:join >/dev/null 2>&1; then
    log "building Blood browser assets from the blood-join branch"
    if [ ! -d "$ROOT/node_modules" ]; then
      timeout 600 docker run --rm --log-driver none --user 1000:1000 --network bridge -v "$ROOT:$ROOT" -w "$ROOT" -e HOME=/tmp -e npm_config_cache=/tmp/npm-cache "$NODE_IMAGE" npm ci --no-audit --no-fund > "$LOGS/npm-root.log" 2>&1 || { log "root npm ci failed"; tail -20 "$LOGS/npm-root.log"; exit 1; }
    fi
    timeout 600 docker run --rm --log-driver none --user 1000:1000 --network none -v "$ROOT:$ROOT" -w "$ROOT" -e HOME=/tmp "$NODE_IMAGE" npm run build:web > "$LOGS/web-build.log" 2>&1 || { log "web build failed"; tail -20 "$LOGS/web-build.log"; exit 1; }
    log "building Blood app.main binary with the self-contained bookworm builder"
    timeout 1800 docker build --progress=plain -f "$ROOT/Dockerfile.blood" --target blood-builder -t wb-blood-builder:join "$ROOT" > "$LOGS/blood-build.log" 2>&1 || {
      log "Blood build failed (see $LOGS/blood-build.log)"; tail -30 "$LOGS/blood-build.log"; exit 1;
    }
    docker rm -f wb-blood-bin >/dev/null 2>&1 || true
    docker create --name wb-blood-bin wb-blood-builder:join >/dev/null
    docker cp wb-blood-bin:/src/kindle-recipes "$ROOT/blood/kr.bin" >/dev/null
    docker rm -f wb-blood-bin >/dev/null
    local ctx="$BUILD/blood-ctx"
    rm -rf "$ctx"; mkdir -p "$ctx/blood/parity/certs" "$ctx/pi" "$ctx/static"
    cp "$ROOT/blood/kr.bin" "$ctx/kr.bin"
    cp "$ROOT/static/app.js" "$ROOT/static/htmx.js" "$ctx/static/"
    cp "$ROOT/blood/parity/certs/ca.pem" "$ctx/blood/parity/certs/"
    cp "$ROOT/pi/backup-db.py" "$ROOT/pi/check-db.py" "$ctx/pi/"
    cp "$D/Dockerfile.blood-wb" "$ctx/Dockerfile"
    timeout 300 docker build --progress=plain -f "$ctx/Dockerfile" --build-arg BINARY=kr.bin -t wb-blood:join "$ctx" > "$LOGS/blood-image.log" 2>&1 || {
      log "Blood image build failed"; tail -20 "$LOGS/blood-image.log"; exit 1;
    }
  fi
}

ensure_node_modules() {
  if [ ! -d "$D/node_modules" ]; then
    log "installing browser test dependencies"
    timeout 600 docker run --rm --log-driver none --user 1000:1000 --network bridge -v "$ROOT:$ROOT" -w "$D" -e HOME=/tmp -e npm_config_cache=/tmp/npm-cache "$PLAYWRIGHT_IMAGE" npm ci --no-audit --no-fund > "$LOGS/npm-e2e.log" 2>&1 || { log "e2e npm ci failed"; tail -20 "$LOGS/npm-e2e.log"; exit 1; }
  fi
}

prepare_db() {
  local side=$1 fresh=$2 out=$3
  rm -rf "$out"; mkdir -p "$out/pi-agent"
  if [ "$fresh" = "1" ]; then return; fi
  if [ "$side" = "rust" ]; then
    cp "$SEED" "$out/recipes.sqlite3"; chmod 644 "$out/recipes.sqlite3"
  else
    local tmp="$BUILD/run/blood-seed.sqlite3"
    mkdir -p "$BUILD/run"
    timeout 120 docker run --rm --log-driver none --user 1000:1000 --network none -v "$ROOT:$ROOT" -v "$BUILD/run:$BUILD/run" -w "$D" -e HOME=/tmp "$NODE_IMAGE" node --disable-warning=ExperimentalWarning prepare-db.mjs "$SEED" "$tmp" "$ROOT" > "$LOGS/prepare-db.log" 2>&1 || { log "Blood database prepare failed"; tail -20 "$LOGS/prepare-db.log"; exit 1; }
    cp "$tmp" "$out/recipes.sqlite3"; chmod 644 "$out/recipes.sqlite3"; rm -f "$tmp"
  fi
}

wait_stub() {
  local port=$1
  for _ in $(seq 1 100); do
    curl -sf "http://127.0.0.1:$port/__state" >/dev/null 2>&1 && return 0
    sleep 0.1
  done
  return 1
}

start_servers() {
  local fresh=$1 extra_env=${2:-}
  stop_all
  mkdir -p "$BUILD/run"
  for side in rust blood; do
    local port stubport image net
    if [ "$side" = "rust" ]; then
      port=$RUST_PORT; stubport=$STUB_RUST_PORT; image=wb-rust:main
    else
      port=$BLOOD_PORT; stubport=$STUB_BLOOD_PORT; image=wb-blood:join
    fi
    net=${PREFIX}-${side}-net
    docker network create "$net" >/dev/null
    local stubdir="$BUILD/stub"
    mkdir -p "$stubdir"
    if [ ! -f "$stubdir/stub.ts" ] || [ "$ROOT/blood/parity/stub.ts" -nt "$stubdir/stub.ts" ] || [ "$D/patch-stub.py" -nt "$stubdir/stub.ts" ]; then
      python3 "$D/patch-stub.py" "$ROOT/blood/parity/stub.ts" "$stubdir/stub.ts" || return 1
    fi
    docker run -d --log-driver none --user 1000:1000 --name ${PREFIX}-stub-${side} --network "$net" --network-alias stubs \
      -p 127.0.0.1:${stubport}:8099 \
      -v "$stubdir:/parity:ro" -v "$ROOT/blood/parity/certs:/parity-certs:ro" \
      "$NODE_IMAGE" node /parity/stub.ts >/dev/null
    wait_stub "$stubport" || { log "stub $side did not start"; return 1; }
    local data="$BUILD/run/${side}-data" clock="$BUILD/run/${side}-clock"
    prepare_db "$side" "$fresh" "$data"
    rm -rf "$clock"; mkdir -p "$clock"; printf '2026-12-24 12:00:00' > "$clock/now"
    local stubip hosts=()
    stubip=$(docker inspect -f '{{range .NetworkSettings.Networks}}{{.IPAddress}}{{end}}' ${PREFIX}-stub-${side})
    for h in www.instagram.com $TLS_HOSTS; do hosts+=(--add-host "$h:$stubip"); done
    local envs=(
      -e DATABASE_URL=sqlite:/data/recipes.sqlite3 -e APP_BIND=0.0.0.0:3000
      -e PI_CODING_AGENT_DIR=/data/pi-agent -e EMBEDDING_URL=http://stubs:8080
      -e NODE_EXTRA_CA_CERTS=/parity-certs/ca.pem -e RUST_LOG=kindle_recipes=info
      -e TZ=UTC -e HOME=/tmp
      -e PATH=/parity-bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin
      -e FAKETIME_TIMESTAMP_FILE=/parity-clock/now -e FAKETIME_NO_CACHE=1 -e FAKETIME_DONT_FAKE_MONOTONIC=1
    )
    if [ -n "$extra_env" ]; then
      IFS=',' read -ra pairs <<< "$extra_env"
      for pair in "${pairs[@]}"; do envs+=(-e "$pair"); done
    fi
    docker run -d --log-driver none --user 1000:1000 --name ${PREFIX}-${side} --network "$net" \
      -p 127.0.0.1:${port}:3000 "${hosts[@]}" \
      -v "$data:/data" -v "$clock:/parity-clock:ro" \
      -v "$ROOT/blood/parity/certs:/parity-certs:ro" -v "$ROOT/blood/parity/fake-bin:/parity-bin:ro" \
      "${envs[@]}" --entrypoint /usr/bin/env "$image" -u FAKETIME /usr/local/bin/rr-parity-entrypoint kindle-recipes >/dev/null
    local ok=0
    for _ in $(seq 1 200); do
      if curl -sf "http://127.0.0.1:$port/healthz" >/dev/null 2>&1; then ok=1; break; fi
      if ! docker inspect -f '{{.State.Running}}' ${PREFIX}-${side} 2>/dev/null | grep -q true; then break; fi
      sleep 0.1
    done
    if [ "$ok" != "1" ]; then
      log "$side server did not start"
      docker inspect ${PREFIX}-${side} --format '{{.State.Status}} {{.State.ExitCode}} {{.State.Error}}' 2>&1 || true
      timeout 2 docker start -a ${PREFIX}-${side} 2>&1 | head -20 || true
      return 1
    fi
  done
  # give background folder prototypes/search a moment before browser scripts
  sleep 1
}

run_suite() {
  local suite=$1 fresh=$2 extra_env=$3 script=$4
  log "=== suite $suite ==="
  rm -rf "$RESULTS/$suite"
  start_servers "$fresh" "$extra_env" || { log "start failed for $suite"; return 1; }
  local out="$LOGS/${suite}.log"
  timeout 3000 docker run --rm --log-driver none --user 1000:1000 --network host --shm-size=1g \
    -v "$ROOT:$ROOT" -e HOME=/tmp -e PLAYWRIGHT_BROWSERS_PATH=/ms-playwright \
    -e OUT_DIR="$RESULTS" ${PAGE_FILTER:+-e "PAGE_FILTER=$PAGE_FILTER"} -w "$ROOT" "$PLAYWRIGHT_IMAGE" node "e2e-parity/$script" > "$out" 2>&1
  local rc=$?
  tail -5 "$out"
  if [ "$rc" != "0" ]; then log "$suite exited $rc (see $out)"; fi
  [ "$rc" = "0" ]
}

ensure_tool_images
ensure_images
ensure_node_modules

overall=0
for suite in $SUITES; do
  case "$suite" in
    setup)      run_suite setup 1 "" setup.mjs || overall=1 ;;
    pages)      run_suite pages 0 "" pages.mjs || overall=1 ;;
    behaviour)  run_suite behaviour 0 "" behaviour.mjs || overall=1 ;;
    htmx)       run_suite htmx 0 "" htmx.mjs || overall=1 ;;
    kindle)     run_suite kindle 0 "" kindle.mjs || overall=1 ;;
    dropped)    run_suite dropped 0 "CLOUD_SYNC_URL=http://stubs:8083" dropped.mjs || overall=1 ;;
    browsers)   run_suite browsers 0 "" browsers.mjs || overall=1 ;;
    *) log "unknown suite $suite"; overall=1 ;;
  esac
done

# machine + markdown summary
timeout 120 docker run --rm --log-driver none --user 1000:1000 --network none -v "$ROOT:$ROOT" -w "$D" -e HOME=/tmp "$PLAYWRIGHT_IMAGE" node summarize.mjs > "$LOGS/summarize.log" 2>&1 || true
cat "$LOGS/summarize.log" | tail -30
exit $overall
