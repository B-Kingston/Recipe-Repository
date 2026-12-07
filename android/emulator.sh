#!/usr/bin/env bash
# Runs the app on the official Android Emulator installed on this machine.
# APKs are still built in Docker (build.sh); only the emulator and adb run on the host.
#
#   ./emulator.sh boot [phone|tablet]   start a headless emulator and wait for boot
#   ./emulator.sh run                   build, install and launch the debug app
#   ./emulator.sh test                  build and run the instrumented tests
#   RR_NETWORK_TESTS=1 ./emulator.sh test   also run the tests that need the network
#   ./emulator.sh shots <dir>           pull the screenshot tour's PNGs into <dir>
#   ./emulator.sh shot <file.png>       save a screenshot
#   ./emulator.sh logs                  this app's log since launch
#   ./emulator.sh stop                  shut the emulator down
set -euo pipefail

SDK="${ANDROID_HOME:-$HOME/opt/android-sdk}"
ADB="$SDK/platform-tools/adb"
HERE="$(cd "$(dirname "$0")" && pwd)"
APP_ID=com.reciperepository.app
APK="$HERE/app/build/outputs/apk/debug/app-debug.apk"
TEST_APK="$HERE/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"

# The kvm group applies only to sessions started after joining it; borrow it until then.
if [[ ! -w /dev/kvm ]] && grep -q "^kvm:.*\b$USER\b" /etc/group; then
  exec sg kvm -c "$(printf '%q ' "$0" "$@")"
fi

wait_for_boot() {
  "$ADB" wait-for-device
  until [[ "$("$ADB" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" == 1 ]]; do sleep 2; done
  "$ADB" shell input keyevent 82 >/dev/null 2>&1 || true
}

case "${1:-}" in
  boot)
    avd="rr-${2:-phone}"
    "$SDK/emulator/emulator" -avd "$avd" -no-window -no-audio -no-boot-anim \
      -no-snapshot-save -gpu swiftshader_indirect >"/tmp/emulator-$avd.log" 2>&1 &
    wait_for_boot
    echo "$avd booted"
    ;;
  run)
    "$HERE/build.sh" assembleDebug
    "$ADB" install -r "$APK" >/dev/null
    "$ADB" logcat -c
    "$ADB" shell monkey -p "$APP_ID" -c android.intent.category.LAUNCHER 1 >/dev/null
    echo "launched $APP_ID"
    ;;
  test)
    "$HERE/build.sh" assembleDebug assembleDebugAndroidTest
    "$ADB" install -r -t "$APK"
    "$ADB" install -r -t "$TEST_APK"
    # Every run starts from a fresh install state: no recipes, keyset, or jobs.
    "$ADB" shell pm clear "$APP_ID" >/dev/null
    network=()
    if [[ "${RR_NETWORK_TESTS:-0}" == 1 ]]; then
      network=(-e network true)
    fi
    "$ADB" shell am instrument -w -r "${network[@]}" "$APP_ID.test/androidx.test.runner.AndroidJUnitRunner"
    ;;
  shots)
    dest="${2:?usage: shots <dir>}"
    mkdir -p "$dest"
    "$ADB" pull "/sdcard/Android/data/$APP_ID/files/screenshots/." "$dest" >/dev/null
    find "$dest" -name '*.png' | sort
    ;;
  shot)
    "$ADB" exec-out screencap -p >"${2:?usage: shot <file.png>}"
    echo "$2"
    ;;
  logs)
    "$ADB" logcat -d --pid="$("$ADB" shell pidof "$APP_ID" | tr -d '\r')" 2>/dev/null \
      || "$ADB" logcat -d -s AndroidRuntime
    ;;
  stop)
    "$ADB" emu kill
    ;;
  *)
    sed -n '2,13p' "$0"
    exit 1
    ;;
esac
