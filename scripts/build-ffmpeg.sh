#!/usr/bin/env bash
# Fetches the pinned FFmpeg revision and builds the static libraries the :ffmpeg module links
# (armeabi-v7a, arm64-v8a, x86, x86_64). Gradle runs this automatically when they're missing.
#
# FFmpeg master is pinned (not a release) because releases up to 9.1 decode DTS:X only as its
# 7.1 bed; master decodes the height channel set too (7.1.4).
#
#   scripts/build-ffmpeg.sh            # uses ANDROID_NDK_HOME or the NDK from local.properties
set -euo pipefail
cd "$(dirname "$0")/.."

FFMPEG_REPO=https://github.com/FFmpeg/FFmpeg.git
FFMPEG_COMMIT=6f15ff604593a812df10eb506960fe870557fc76
ANDROID_ABI=29

MODULE=ffmpeg/src/main
SRC="$MODULE/jni/ffmpeg"

# Audio: everything a video file carries. Video: software fallbacks for what phones lack in
# hardware (MPEG-1/2, VC-1 / WMV3, MPEG-4 Part 2, 10-bit H.264).
DECODERS=(
  aac ac3 eac3 truehd mlp dca flac alac opus vorbis mp1 mp2 mp3 pcm_mulaw pcm_alaw
  amrnb amrwb wmav1 wmav2 wmapro
  h264 mpeg1video mpeg2video vc1 wmv3 mpeg4 msmpeg4v3
)

sdk_dir() {
  if [[ -f local.properties ]]; then
    sed -n 's/^sdk.dir=//p' local.properties
  fi
}

NDK="${ANDROID_NDK_HOME:-}"
if [[ -z "$NDK" ]]; then
  SDK="$(sdk_dir)"
  SDK="${SDK:-${ANDROID_HOME:-$HOME/Library/Android/sdk}}"
  NDK="$(ls -d "$SDK"/ndk/* 2>/dev/null | sort -V | tail -1 || true)"
fi
[[ -d "$NDK" ]] || { echo "Android NDK not found (set ANDROID_NDK_HOME)" >&2; exit 1; }

case "$(uname -s)" in
  Darwin) HOST=darwin-x86_64 ;;
  Linux) HOST=linux-x86_64 ;;
  *) echo "Unsupported host $(uname -s)" >&2; exit 1 ;;
esac

if [[ ! -d "$SRC/.git" ]]; then
  rm -rf "$SRC"
  git init -q "$SRC"
  git -C "$SRC" remote add origin "$FFMPEG_REPO"
fi
if [[ "$(git -C "$SRC" rev-parse HEAD 2>/dev/null || true)" != "$FFMPEG_COMMIT" ]]; then
  echo "Fetching FFmpeg $FFMPEG_COMMIT"
  git -C "$SRC" fetch -q --depth 1 origin "$FFMPEG_COMMIT"
  git -C "$SRC" checkout -q --detach FETCH_HEAD
  rm -rf "$SRC/android-libs"
fi

echo "Building FFmpeg with NDK $NDK"
"$MODULE/jni/build_ffmpeg.sh" "$(pwd)/$MODULE" "$NDK" "$HOST" "$ANDROID_ABI" "${DECODERS[@]}"
echo "FFmpeg libraries: $SRC/android-libs"
