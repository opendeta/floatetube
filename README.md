# FloatTube Android App - Project Reconstruction

## Overview
This repository contains the decompiled source code and resources for the **FloatTube** Android application (`com.floattube.app`). It is a floating/Picture-in-Picture (PiP) and background media player built with **AndroidX Media3 (ExoPlayer)** and a custom **WebView JavaScript Bridge**.

## Core Architecture & File Map
- `sources/com/floattube/app/` — **Primary Application Source Code**
  - `App.java` — Global `Application` initialization.
  - `MainActivity.java` — Main UI container hosting the primary WebView and navigation controls.
  - `web/WebBridge.java` — `@JavascriptInterface` bridge linking injected web scripts to native Android services.
  - `player/PlayerActivity.java` — Dedicated video player screen handling PiP transitions and playback controls.
  - `player/PlayerService.java` — Foreground service managing background playback, Media3 `ExoPlayer`, and media notifications.
- `resources/assets/inject.js` — JavaScript injected into the WebView to intercept media streams/DOM events and pass video URLs to `WebBridge`.
- `resources/AndroidManifest.xml` — App permissions (`SYSTEM_ALERT_WINDOW`, `FOREGROUND_SERVICE`), activities, and service declarations.
- `resources/res/` — XML layouts, drawables, strings, and notification templates.
- `smali/` — Original Dalvik bytecode (use as fallback reference if any Java method failed JADX decompilation).
- `jadx-report.json` — Decompilation log and error report from JADX.

## Key Libraries
- **AndroidX Media3 (`androidx.media3.*`)**: ExoPlayer engine and UI components.
- **OkHttp3 (`okhttp3.*`)**: Networking and HTTP client.
- **Chromium Support Lib (`org.chromium.support_lib_boundary`)**: Modern WebView compatibility.

## Instructions for AI Agent
1. **Focus Scope**: Analyze `sources/com/floattube/app/*`, `resources/assets/inject.js`, and `resources/AndroidManifest.xml` first.
2. **Ignore Obfuscated Packages**: Top-level short-named packages in `sources/` (e.g., `J0`, `F`, `B1`, `N`, `U`, `P`, `G0`, `O0`) are R8/ProGuard-minified third-party dependencies. Do not refactor them unless tracing a direct call from `com.floattube.app`.
3. **Handling Decompilation Gaps**: If a method inside `com.floattube.app` has JADX decompilation errors, check `jadx-report.json` and reconstruct it from the matching `.smali` file under `smali/com/floattube/app/`.
