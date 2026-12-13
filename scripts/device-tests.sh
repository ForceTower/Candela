#!/usr/bin/env bash
# Runs Candela's on-device playback tests against a Plex server, on every connected device.
#
# Devices reach the server through `adb reverse`, so it only has to be reachable from this
# machine. Video renders offscreen and audio is muted, so screens can stay off.
#
#   PLEX_TOKEN=xxxx CASES='dv_p8|/library/parts/1/2/file.mkv;truehd|/library/parts/...' \
#     scripts/device-tests.sh [DevicePlaybackTest|Hdr10PlusDecoderTest]
#
# Optional: PLEX_PORT (default 32400), SECONDS_PER_CASE (default 8).
set -euo pipefail
cd "$(dirname "$0")/.."

: "${PLEX_TOKEN:?PLEX_TOKEN is required}"
: "${CASES:?CASES is required}"
PLEX_PORT=${PLEX_PORT:-32400}
TEST=${1:-DevicePlaybackTest}
OUT_DIR=build/device-tests
mkdir -p "$OUT_DIR"

./gradlew -q :player:assembleDebugAndroidTest
APK=player/build/outputs/apk/androidTest/debug/player-debug-androidTest.apk

run_device() {
  local serial=$1
  local model
  model=$(adb -s "$serial" shell getprop ro.product.model | tr -d '\r')
  adb -s "$serial" reverse "tcp:$PLEX_PORT" "tcp:$PLEX_PORT" >/dev/null
  adb -s "$serial" install -r -t "$APK" >/dev/null
  {
    echo "=== $model ($serial) — $TEST"
    adb -s "$serial" shell am instrument -w -r \
      -e class "dev.forcetower.candela.player.$TEST" \
      -e baseUrl "http://127.0.0.1:$PLEX_PORT" \
      -e token "$PLEX_TOKEN" \
      -e cases "'$CASES'" \
      -e seconds "${SECONDS_PER_CASE:-8}" \
      dev.forcetower.candela.player.test/androidx.test.runner.AndroidJUnitRunner |
      tr -d '\r' |
      sed -n 's/^INSTRUMENTATION_STATUS: //p; /^Tests run\|^OK (\|^FAILURES/p' |
      grep -vE '^(class|current|id|numtests|stream|test)='
  } >"$OUT_DIR/$serial-$TEST.txt" 2>&1
}

pids=()
for serial in $(adb devices | awk 'NR>1 && $2=="device" {print $1}'); do
  run_device "$serial" &
  pids+=($!)
done
for pid in "${pids[@]}"; do wait "$pid" || true; done
cat "$OUT_DIR"/*-"$TEST".txt
