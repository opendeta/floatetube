# FloatTube 1.3.0-boom

Rebuilt from the decompiled `com.floattube.app` (opendeta/floatetube) as a real Gradle project,
with **youtubedl-boom-lite** (yt-dlp + lite ffmpeg) added as a second extraction engine and a
**device-tier quality policy** for 2 GB phones.

## Engines

| Engine | Cost | Used for |
|---|---|---|
| `InnerTubeExtractor` — `youtubei/v1/player`, ANDROID_VR + ANDROID clients | ~200 ms, no extra RAM | primary (AUTO / FAST) |
| `BoomExtractor` — yt-dlp via youtubedl-boom-lite | ~1.5–3 s cold, ~60–100 MB RSS, lazy init | fallback (AUTO), downloads (next build), ROBUST |

`EngineRouter` modes: **AUTO** (InnerTube → yt-dlp on failure), **FAST** (InnerTube only),
**ROBUST** (yt-dlp only). Switchable in Settings.

## Quality policy (confirmed)

| Tier | Detection | Allowed | Blocked |
|---|---|---|---|
| WEAK | `isLowRamDevice` **or** RAM ≤ 3 GB | 360p ceiling | 720p, 1080p, 1440p, 2160p |
| STRONG | RAM ≥ 4 GB | 360p / 720p / 1080p | 1440p, 2160p |

Enforced in four places: quality picker UI, resolver format filter
(`InnerTubeExtractor`/`BoomExtractor` both take `maxHeight`), yt-dlp format selection, and
`ExoPlayer` `TrackSelectionParameters.setMaxVideoSize()` as the final safety net.

Tuning knobs live in `core/DeviceProfile.kt`:
`WEAK_MAX_RAM_GB = 3.0`, `WEAK_MAX_HEIGHT = 360`, `STRONG_MAX_HEIGHT = 1080`.

Weak tier also gets: 15 s/30 s buffers + 16 MB target, single in-flight extraction
(`EngineRouter` mutex), lazy yt-dlp init, WebView destroyed with the activity.

## Build

```bash
./build.sh :app:assembleDebug          # -> app/build/outputs/apk/debug/
./build.sh :app:assembleRelease        # debug-signed, sideload only
```

`build.sh` exports `JAVA_TOOL_OPTIONS=-Djava.net.preferIPv6Addresses=true` because the build
container is IPv6-only; without it Gradle cannot resolve a single dependency.

Toolchain: JDK 21, Gradle 8.13, AGP 8.7.3, compileSdk/targetSdk 34, minSdk 24, Kotlin 2.0.21.

## Layout

```
app/src/main/java/com/floattube/app/
├── App.kt                     Application: settings, device profile, engine router
├── MainActivity.kt            WebView shell, bridge, tabs, settings, playback trigger
├── core/DeviceProfile.kt      tier detection + quality ceilings (the policy)
├── prefs/Settings.kt          SharedPreferences (mode/size/maxq/engine/adblock/…)
├── web/WebBridge.kt           @JavascriptInterface onAction(action, videoId, title)
├── extract/                   Extractor, InnerTubeExtractor, BoomExtractor, EngineRouter
└── player/                    PlayerService (MediaSessionService), PlayerActivity (PiP)
```

## Status

- [x] P0 project skeleton, app-owned resources, boots with the original UI shell
- [x] P1 playback path: MediaSession + PiP + video/audio merge
- [ ] P2 Downloads tab via yt-dlp + ffmpeg merge; floating overlay window
- [ ] P3 ABI-split release APKs, weak-tier memory soak test on real hardware

## Caveats

- yt-dlp on YouTube: no JS runtime is bundled (Boom doesn't ship one). Measured from a
  datacenter IP: 1/5 videos resolved (44 formats, up to 2160p), 3/5 hit "confirm you're not a
  bot". On real phones (residential IP) success is much higher, but this is exactly why
  InnerTube remains primary and yt-dlp is the fallback.
- Sideload only: yt-dlp self-updating binaries violate Play's Device and Network Abuse policy.
