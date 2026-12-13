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
- **Capability-aware audio.** Each device gets the decoder that yields the most channels:
  e.g. Samsung's Dolby decoder renders E-AC-3 Atmos to 7.1.4, while devices without an Atmos
  decoder use FFmpeg. TrueHD and DTS (including DTS-HD MA) are decoded with FFmpeg, bundled in
  the app.

## Modules

| Module | What it is |
|---|---|
| `dovi` | Pure Kotlin: Dolby Vision RPU parser (port of FFmpeg's), HDR10+ writer, access unit converter |
| `plex` | Pure Kotlin: Plex sign-in, server discovery and library API client |
| `player` | Media3 integration: renderers, decoder policy, Dolby Vision conversion, diagnostics |
| `app` | Jetpack Compose + Material 3 UI |

## Building

Requires JDK 21 and the Android SDK (compile SDK 37).

```sh
./gradlew :app:assembleDebug
./gradlew test            # JVM unit tests
```
