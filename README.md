# Candela

A phone-first Android video player for Plex libraries that plays everything without codec packs:
Dolby Vision, HDR10+, HDR10, HLG, Dolby Atmos, TrueHD, DTS-HD MA / DTS:X, 7.1 and 5.1.

Built with Kotlin, Jetpack Compose and Material 3 on top of Media3 (ExoPlayer).

## Highlights

- **Dolby Vision → HDR10+ on devices without a Dolby Vision decoder.** Profile 7 (UHD Blu-ray,
  including FEL) and profile 8.1 streams are rewritten on the fly: the Dolby Vision RPU of every
  frame is parsed, its per-shot brightness metadata (level 1) is converted into HDR10+
  (SMPTE ST 2094-40) dynamic metadata, and the result is played on the regular HEVC decoder.
  Phones such as the Galaxy S24 Ultra and Pixel 9 Pro XL support HDR10+ but not Dolby Vision.
- **Dolby Vision profile 5 on the GPU.** Profile 5 (IPTPQc2, as used by streaming services) has
  no HDR10 base layer, so it can't be converted like 7 and 8. Each frame is reconstructed on the
  GPU with its own RPU (reshaping curves, IPT → LMS → BT.2020 RGB, following libplacebo) and
  presented as HDR10.
- **Capability-aware audio.** Each device gets the decoder that yields the most channels:
  e.g. Samsung's Dolby decoder renders E-AC-3 Atmos to 7.1.4, while devices without an Atmos
  decoder use FFmpeg. TrueHD, DTS and DTS-HD MA are decoded by the bundled FFmpeg, and DTS:X
  keeps its height channels (7.1.4).
- **Software video fallback.** MPEG-1/2, VC-1, MPEG-4 Part 2 and 10-bit H.264 (which phone
  hardware rejects) are decoded by FFmpeg and drawn straight into the video surface.
- **Watching shows.** Skip intro / credits from Plex's markers (optionally automatic, never
  after a seek), an up next countdown over the final credits, and audio / subtitle choices kept
  for the whole show and matched across episodes. Otherwise tracks follow your languages, then
  Atmos / DTS:X, then lossless; subtitles can come on only when the audio is in another language.
- **ASS / SSA subtitles rendered by libass**, as mpv and Infuse do: typesetting, karaoke,
  positioning and transforms, with the fonts attached to the file (read from the MKV with range
  requests). Other formats use Media3's subtitle view with your size / colour / style settings.
- **Zoom modes**: fit, fit width (fills the screen with 16:9 files that carry a widescreen film's
  bars), fit height, fill and stretch. Tap the zoom button for the next one, long-press for the
  list, or pinch; kept per show.
- **Picture-in-picture** (whose next button plays the next episode), a media session for headset
  and Bluetooth buttons, subtitle size / colour / style settings, and search.

## Modules

| Module | What it is |
|---|---|
| `dovi` | Pure Kotlin: Dolby Vision RPU parser (port of FFmpeg's), HDR10+ writer, access unit converter |
| `plex` | Pure Kotlin: Plex sign-in, server discovery and library API client |
| `ffmpeg` | FFmpeg decoders for Media3: audio (from Media3's decoder_ffmpeg) and Candela's software video decoder |
| `ass` | libass (with FreeType, FriBidi, HarfBuzz) built from source: a Media3 renderer for ASS / SSA and its overlay view |
| `player` | Media3 integration: renderers, decoder policy, Dolby Vision conversion, diagnostics |
| `app` | Jetpack Compose + Material 3 UI |

## Building

Requires JDK 21, the Android SDK (compile SDK 37) with NDK 28 and CMake 3.30, plus `git` and
`bash`.

```sh
./gradlew :app:assembleDebug     # dev.forcetower.candela.debug, "Candela (D)"
./gradlew :app:assembleRelease   # dev.forcetower.candela, shrunk with R8
./gradlew test                   # JVM unit tests
```

Debug builds install next to release builds. Release builds are signed with the key described
in `keystore.properties` in the project root (git-ignored):

```properties
storeFile=signing/candela-release.jks
storePassword=...
keyAlias=candela
keyPassword=...
```

Create a key with `keytool -genkeypair -keystore signing/candela-release.jks -storetype PKCS12
-alias candela -keyalg RSA -keysize 4096 -validity 10000`. Without `keystore.properties`, release
builds are signed with the debug key. Keep a backup of the keystore and its password: Android only
updates an installed app with the key that signed it.

Working on the code (debug hooks, device testing, diagnostics): see [AGENTS.md](AGENTS.md).

The first build also fetches libass, FreeType, FriBidi and HarfBuzz at pinned releases
(`scripts/fetch-libass.sh`); the `ass` module's CMake build compiles them.

The first build fetches FFmpeg (a pinned commit of master) and builds it for armeabi-v7a,
arm64-v8a, x86 and x86_64 (`scripts/build-ffmpeg.sh`, a few minutes). Master is used because
released versions decode DTS:X only as its 7.1 bed.

## Device tests

`scripts/device-tests.sh` plays real files from a Plex server on every connected device,
headless (offscreen surface, muted), and reports decoders, audio output layout, frame rate and
the Dolby Vision conversion. See the script header for its arguments.

## License

Candela is free software under the [GNU General Public License v3.0](LICENSE).

It bundles FFmpeg (LGPL 2.1+, built without GPL parts), code from AndroidX Media3 (Apache 2.0),
libass (ISC), FriBidi (LGPL 2.1+), HarfBuzz (MIT) and FreeType (FreeType License), which keep their
own licenses. Portions of this software are copyright © 2024 The FreeType Project
(www.freetype.org). All rights reserved.
