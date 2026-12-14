#!/usr/bin/env bash
# Fetches libass and the libraries it needs (FreeType, FriBidi, HarfBuzz) at pinned releases into
# ass/src/main/cpp/third_party/. The ass module's CMake build compiles them for every ABI.
# Gradle runs this automatically the first time (task :ass:fetchLibass).
set -euo pipefail
cd "$(dirname "$0")/.."
DEST=ass/src/main/cpp/third_party
mkdir -p "$DEST"
TMP=$(mktemp -d)
trap 'rm -rf "$TMP"' EXIT

fetch() {
  local name=$1 url=$2 sha=$3
  if [ -f "$DEST/$name/.fetched" ]; then return; fi
  echo "Fetching $name"
  curl -sfL -o "$TMP/$name.tar.xz" "$url"
  echo "$sha  $TMP/$name.tar.xz" | shasum -a 256 -c - >/dev/null
  rm -rf "${DEST:?}/$name"
  mkdir -p "$DEST/$name"
  tar xf "$TMP/$name.tar.xz" -C "$DEST/$name" --strip-components=1
  touch "$DEST/$name/.fetched"
}

fetch freetype https://download.savannah.gnu.org/releases/freetype/freetype-2.13.3.tar.xz \
  0550350666d427c74daeb85d5ac7bb353acba5f76956395995311a9c6f063289
fetch fribidi https://github.com/fribidi/fribidi/releases/download/v1.0.16/fribidi-1.0.16.tar.xz \
  1b1cde5b235d40479e91be2f0e88a309e3214c8ab470ec8a2744d82a5a9ea05c
fetch harfbuzz https://github.com/harfbuzz/harfbuzz/releases/download/10.1.0/harfbuzz-10.1.0.tar.xz \
  6ce3520f2d089a33cef0fc48321334b8e0b72141f6a763719aaaecd2779ecb82
fetch libass https://github.com/libass/libass/releases/download/0.17.3/libass-0.17.3.tar.xz \
  eae425da50f0015c21f7b3a9c7262a910f0218af469e22e2931462fed3c50959
