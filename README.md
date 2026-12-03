# FloatTube — Android (1.3.0-boom)

Floating / Picture-in-Picture and background YouTube player for Android, rebuilt as a real
Gradle project from the decompiled `com.floattube.app`, with **youtubedl-boom-lite** (yt-dlp +
lite ffmpeg) added as a second extraction engine and a **device-tier quality policy** so 2 GB
phones behave and flagships are not artificially capped.

> Sideload only. Third-party YouTube extraction is against YouTube's ToS, and yt-dlp's
> self-updating binaries are a Play "Device and Network Abuse" violation. Personal builds only.

## ⬇️ Download the APK

Direct binary links (GitHub release assets — **not** an HTML page):

| Device | Download | Size |
|---|---|---|
| 64-bit ARM (nearly all phones since ~2017) | [`FloatTube-1.3.0-boom-arm64-v8a.apk`](https://github.com/opendeta/floatetube/releases/latest/download/FloatTube-1.3.0-boom-arm64-v8a.apk) | 35 MB |
| Older 32-bit ARM | [`FloatTube-1.3.0-boom-armeabi-v7a.apk`](https://github.com/opendeta/floatetube/releases/latest/download/FloatTube-1.3.0-boom-armeabi-v7a.apk) | 33 MB |
| Unsure / both ABIs | [`FloatTube-1.3.0-boom-universal.apk`](https://github.com/opendeta/floatetube/releases/latest/download/FloatTube-1.3.0-boom-universal.apk) | 56 MB |

Checksums: [`SHA256SUMS.txt`](https://github.com/opendeta/floatetube/releases/latest/download/SHA256SUMS.txt)

### Install

```bash
adb uninstall com.floattube.app        # signature differs from the original build
adb install -r FloatTube-1.3.0-boom-arm64-v8a.apk
```

Or copy the APK to the phone, open it, and allow *install unknown apps*.
If a file manager says **"corrupted or unsupported format"**, you downloaded an HTML page
instead of the APK — use the release links above, and check with `sha256sum`.

## Engines

| Engine | Cost | Used for |
|---|---|---|
| `InnerTubeExtractor` — `youtubei/v1/player`, ANDROID_VR + ANDROID clients, plain OkHttp | ~200 ms, no extra RAM | primary (AUTO / FAST) |
| `BoomExtractor` — yt-dlp via `youtubedl-boom-lite`, lazy init, coroutine-wrapped | ~1.5–3 s cold, ~60–100 MB RSS | fallback (AUTO), downloads, ROBUST |

`EngineRouter` modes, switchable in Settings:

* **AUTO** (default) — InnerTube first, yt-dlp on failure (403/410, bot check, SABR-only response, age gate, empty streams)
* **FAST** — InnerTube only
* **ROBUST** — yt-dlp only

Extraction is single-flight (a `Mutex`), so a 2 GB phone never runs two Pythons at once.

## Quality policy (device tier)

| Tier | Detection | Allowed | Blocked |
|---|---|---|---|
| **WEAK** | `isLowRamDevice` **or** RAM ≤ 3 GB | 360p ceiling (picks **muxed** itag 18 → one decoder) | 480p, 720p, 1080p, 1440p, 2160p |
| **STRONG** | RAM ≥ 4 GB | 360p / 720p / 1080p | 1440p, 2160p |

Enforced in four places: quality picker UI, resolver format filter (`maxHeight` is passed to
both engines), yt-dlp format selection, and `ExoPlayer` `TrackSelectionParameters.setMaxVideoSize()`
as the final safety net.

Tuning knobs — `app/src/main/java/com/floattube/app/core/DeviceProfile.kt`:

```kotlin
const val WEAK_MAX_RAM_GB = 3.0
const val WEAK_MAX_HEIGHT = 360
const val STRONG_MAX_HEIGHT = 1080
```

Weak tier also gets: 15 s/30 s buffers + 16 MB target (vs 30 s/60 s + 64 MB), single in-flight
extraction, lazy yt-dlp init, WebView destroyed with the activity.

## Build

```bash
./gradlew :app:assembleDebug      # -> app/build/outputs/apk/debug/
./gradlew :app:assembleRelease    # debug-signed, sideload only
```

`local.properties` must point at your SDK (`sdk.dir=/path/to/android-sdk`).
Toolchain: JDK 17–21, Gradle 8.13, AGP 8.7.3, compileSdk/targetSdk 34, minSdk 24, Kotlin 2.0.21.

`build.sh` is the CI/sandbox helper. It exports
`JAVA_TOOL_OPTIONS=-Djava.net.preferIPv6Addresses=true`, which is required on IPv6-only build
hosts — without it Gradle cannot resolve a single dependency.

CI: `.github/workflows/build.yml` builds debug APKs on every push and uploads them as artifacts.

## Layout

```
app/src/main/java/com/floattube/app/
├── App.kt                     Application: settings, device profile, engine router
├── MainActivity.kt            WebView shell, JS bridge, 5 tabs, settings, playback trigger
├── core/DeviceProfile.kt      tier detection + quality ceilings (the policy)
├── prefs/Settings.kt          SharedPreferences (mode/size/maxq/engine/adblock/…)
├── web/WebBridge.kt           @JavascriptInterface onAction(action, videoId, title)
├── extract/                   Extractor, InnerTubeExtractor, BoomExtractor, EngineRouter
└── player/                    PlayerService (MediaSessionService), PlayerActivity (PiP)
app/src/main/assets/inject.js  page script: floating button, menu hooks, video id reporting
```

`yt_source-code.txt` at the repo root is the **original JADX decompile bundle** (2,098 Java files,
2,099 smali, decoded resources) this project was reconstructed from — kept for provenance.

## Status

- [x] Gradle project, app-owned resources, boots with the original UI shell
- [x] Playback: Media3 `MediaSessionService`, video+audio `MergingMediaSource`, PiP
- [x] `InnerTubeExtractor` verified live (playability OK, 27 plain-url streams, 0 cipher-only)
- [x] `BoomExtractor` (yt-dlp lite) wired as fallback
- [ ] Downloads tab via yt-dlp + ffmpeg merge → `Movies/FloatTube`
- [ ] Real `SYSTEM_ALERT_WINDOW` floating overlay (PiP is used for now)
- [ ] Verified on real 2 GB / flagship hardware

## Known limitations

* **yt-dlp has no JS runtime bundled** (Boom ships none), so YouTube may return fewer formats or
  fail. Measured from a datacenter IP: 2/6 videos resolved, 4/6 hit "confirm you're not a bot".
  Real phones on residential IPs do much better — this is exactly why InnerTube stays primary.
* ANDROID_VR responses omit `vcodec`/`acodec`; codecs are parsed from `mimeType` instead.
* Some InnerTube responses are SABR-only (`serverAbrStreamingUrl`, no per-format URLs); those
  throw a distinct `SABR-only response` error and AUTO falls back to yt-dlp.
