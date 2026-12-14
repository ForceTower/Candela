# Working on Candela

Notes for coding agents (and people) building, testing and debugging this repository. The
README covers what Candela is; this file covers how to work on it without breaking things.

## Build variants

| Variant | Package | Launcher name | Notes |
|---|---|---|---|
| `debug` | `dev.forcetower.candela.debug` | Candela (D) | Debug hooks below; installs next to a release build |
| `release` | `dev.forcetower.candela` | Candela | R8 + resource shrinking; signed with the release key |

```sh
./gradlew :app:installDebug                      # debug on every connected device
./gradlew :app:assembleRelease                   # app/build/outputs/apk/release/app-release.apk
./gradlew :app:installDebug -Pcandela.minifyDebug=true   # debug shrunk with the release R8 rules
./gradlew test                                   # JVM tests (dovi, plex, app)
```

- **Release signing** comes from `keystore.properties` in the project root (`storeFile`,
  `storePassword`, `keyAlias`, `keyPassword`; the keystore lives in `signing/`). Both are
  git-ignored and must never be committed. Without them, release builds fall back to the debug
  key. A release build can't update an install signed with another key (uninstall first, which
  deletes that install's data).
- **R8 rules**: `app/proguard-rules.pro` (kotlinx.serialization models, navigation routes) and
  `ffmpeg/proguard-rules.txt` (JNI: FFmpeg binds native methods and `growOutputBuffer` by name).
  After changing either, check on a device with `-Pcandela.minifyDebug=true`: play Dolby Vision
  profile 5, a TrueHD or DTS track (FFmpeg audio) and MPEG-2 / VC-1 (FFmpeg video), and look for
  `UnsatisfiedLinkError`, `ClassNotFoundException` and `SerializationException` in logcat.
  Deobfuscate release traces with `app/build/outputs/mapping/release/mapping.txt`.
- The first build fetches and builds FFmpeg (`scripts/build-ffmpeg.sh`), a few minutes, and fetches
  libass and its libraries (`scripts/fetch-libass.sh`; CMake compiles them in the `ass` module).
- ASS / SSA subtitles bypass Media3's parser (`AssSubtitleParserFactory`) and go to
  `AssSubtitleRenderer` (libass) drawn by `AssSubtitleView`; fonts come from the MKV's attachments
  (`MatroskaFonts`, range requests) with `/system/fonts/NotoSansCJK-Regular.ttc` as the fallback.
  Test with typeset anime (karaoke openings, signs): compare against mpv on the same file.

## Driving the debug app from adb

The debug app connects straight to a Plex Media Server, without plex.tv. With a server on the
development machine:

```sh
adb reverse tcp:32400 tcp:32400
adb shell am start -n dev.forcetower.candela.debug/dev.forcetower.candela.MainActivity \
  --es debugServerUrl http://127.0.0.1:32400 --es debugServerToken <server token>

# Play an item (rating key from the Plex API / web app URL):
adb shell am start -n dev.forcetower.candela.debug/dev.forcetower.candela.player.PlayerActivity \
  --es rating_key <key> --ei media_index 0 --el start_ms 600000 --ez debugReportPlayback false

adb shell input keyevent KEYCODE_BACK              # close the player when done
```

- **Always pass `--ez debugReportPlayback false` to the player.** Otherwise the app reports
  progress like any Plex client: items show up in Continue Watching, playing into the credits
  marks episodes watched and adds history. The flag lasts until the app process dies (an install
  kills it), so pass it on every player launch. Sending it to `MainActivity` isn't enough: if its
  task already exists, `am start` only brings it to the front and drops the extras (watch for
  "brought to the front" in `am start`'s output; don't discard it).
- If watch state leaks anyway, find the app's requests in the server log (on macOS
  `~/Library/Logs/Plex Media Server/`, requests from `127.0.0.1` to `/:/timeline` and
  `/:/scrobble`) and undo them on the server: `/:/unscrobble?key=<id>&identifier=com.plexapp.plugins.library`,
  `DELETE /status/sessions/history/<historyKey>`, `PUT /actions/removeFromContinueWatching?ratingKey=<id>`.
- `--es debugOpen <ratingKey>` to MainActivity opens a detail page.
- Close the player after each check: don't leave video playing on a test phone.
- Don't turn screens off with `KEYCODE_SLEEP` / `KEYCODE_POWER`: phones with a PIN lock and need a
  person to unlock them.
- `uiautomator dump` doesn't work while video plays (the window never idles); use
  `adb exec-out screencap -p` and tap by coordinates. Player controls auto-hide after 4 seconds,
  so chain taps in one call: `adb shell "input tap X Y; sleep 0.6; input tap X2 Y2; screencap -p /sdcard/s.png"`.
- Multi-touch (pinch) can't be sent with `adb shell input`; see `PinchZoomTest`.

## Plex accounts and tokens

- Never call plex.tv with a server's own token (`PlexOnlineToken` in the server's preferences): it
  rewrites the server's device record on the account. Use it only against the server itself.
- Don't sign in to plex.tv in automated tests: each sign-in (and each new client identifier, e.g.
  after clearing app data or uninstalling) appears as a new device on the user's account.
- Tokens, server URLs and personal library details stay out of the repository: tests read them
  from instrumentation arguments or `device-tests.local.json` (git-ignored).

## Tests

- **JVM** (`./gradlew test`): Dolby Vision RPU parsing checked field by field against libavcodec,
  HDR10+ encoding, the Plex client (MockWebServer), the track planner and zoom maths. Opt-in tests
  on real data: `-Pdovi.sampleDir`, `-Pdovi.p5FrameDir`, `-Pdovi.p8FrameDir`, `-Pplex.responseDir`.
- **Device playback matrix**: `scripts/device-tests.sh` (see its header) plays real files on every
  connected device, offscreen and muted, and reports decoders, audio layout, frame rate and the
  Dolby Vision route. It installs only the player module's test APK and never reports progress.
  The 60 fps case can read ~24 fps on phones whose idle display drops to 24 Hz; that's the test,
  not playback (the app votes the content frame rate).
- **App instrumentation** (`app/src/androidTest`, e.g. `PinchZoomTest`): install with
  `./gradlew :app:installDebug :app:installDebugAndroidTest` and run with `am instrument`
  (command in the test's header). Never use `connectedAndroidTest`: it uninstalls the app
  afterwards, losing its server connection and creating a new Plex client identifier next time.

## Diagnostics

- **Player info overlay** (ⓘ in the player): video decoder, HDR route (native, Dolby Vision →
  HDR10+, profile 5 → GPU reconstruction), the shot's L1 metadata, `RPU own / nearest / none` (on
  the GPU path, how many frames were reshaped with their own RPU; anything but "own" is a bug),
  audio decoder and output layout, buffer and dropped frames.
- **Log tags**: `libass` (font selection, script warnings), `VideoOutputController`, `DoviGlRenderer`, `FfmpegLibrary`, `FfmpegAudioRenderer`,
  `ffmpeg_jni`, `ffmpeg_video_jni`, and `CandelaDeviceTest` for device test output.
- **Display refresh rate**: `adb shell dumpsys SurfaceFlinger` shows the active mode
  (`vsyncRate`) and each layer's `frameRate` vote; the video's `SurfaceView` layer should carry
  the content frame rate on both the direct and the GPU path.
- **HDR metadata**: `dumpsys SurfaceFlinger` lists the layer's dataspace and HDR metadata types;
  `Hdr10PlusDecoderTest` checks that decoders report the injected HDR10+ metadata.
- **Dolby Vision profile 5 colour**: compare a device screenshot with the CPU reference
  (`DoviReshaperTest` with `-Pdovi.p5FrameDir`, frames dumped as `frameN.yuv` yuv420p10le plus
  `frameN.rpu`) at the same timestamp. Expect brightness to differ (the phone tone-maps HDR) but
  not hue.
