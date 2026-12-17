#!/usr/bin/env bash
#
# Build the Android project in Docker. Use from any directory:
#
#   android/build.sh assembleDebug testDebugUnitTest
#   android/build.sh lint
#
# The image is built on first use and rebuilt when docker/Dockerfile (or the
# host uid/gid baked into the image) changes. Gradle's home lives in the named
# volume `kr-android-gradle`; the checkout the script lives in is mounted at
# /work, so several checkouts (git worktrees) can build concurrently.

set -euo pipefail

SCRIPT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
IMAGE="recipe-android-build"
DOCKERFILE="${SCRIPT_DIR}/docker/Dockerfile"
VOLUME="kr-android-gradle"
# ~/.android holds the debug signing key; without it every build signs with a
# new key and cannot install over the last one.
ANDROID_HOME_VOLUME="kr-android-home"
USER_ID="$(id -u)"
GROUP_ID="$(id -g)"

if [[ ! -f "${DOCKERFILE}" ]]; then
  echo "error: missing ${DOCKERFILE}" >&2
  exit 1
fi

# The label also covers the uid/gid because the image creates its build user
# from them.
BUILD_KEY="$(sha256sum "${DOCKERFILE}" | cut -d' ' -f1)-${USER_ID}-${GROUP_ID}"

needs_build=1
if docker image inspect "${IMAGE}" > /dev/null 2>&1; then
  current_key="$(docker image inspect \
    --format '{{ index .Config.Labels "recipe.android.build-key" }}' \
    "${IMAGE}" 2>/dev/null || true)"
  if [[ "${current_key}" == "${BUILD_KEY}" ]]; then
    needs_build=0
  fi
fi

if [[ "${needs_build}" -eq 1 ]]; then
  echo "Building ${IMAGE} (this happens once per Dockerfile change)..." >&2
  docker build \
    --tag "${IMAGE}" \
    --label "recipe.android.build-key=${BUILD_KEY}" \
    --build-arg "USER_ID=${USER_ID}" \
    --build-arg "GROUP_ID=${GROUP_ID}" \
    "${SCRIPT_DIR}/docker"
fi

run_args=(
  run
  --rm
  --volume "${SCRIPT_DIR}:/work"
  --volume "${VOLUME}:/home/builder/.gradle"
  --volume "${ANDROID_HOME_VOLUME}:/home/builder/.android"
  --volume "${SCRIPT_DIR}/../sync:/sync:ro"
  --workdir /work
)

# Keep Gradle's colour output when the caller has a terminal.
if [[ -t 0 && -t 1 ]]; then
  run_args+=(-t)
fi

exec docker "${run_args[@]}" "${IMAGE}" ./gradlew --no-daemon "$@"
