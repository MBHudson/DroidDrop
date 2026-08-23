# DroidDrop

**Turn any folder on your Android phone into a website you can reach over your local network.**

DroidDrop is an Android app that hosts a folder you pick as a simple web server —
no root required. It runs in the foreground, shows you the LAN address of the hosted
content, and copies that address to your clipboard with one tap.

## MVP features

- Pick a folder and host it over LAN
- Show the LAN address of the hosted content
- Copy the address with one tap (no root required)

## What's later (not in this MVP)

- Running in the background (foreground service)
- The embedded PHP server variant (bundling PHP on Android)
- WAN/cellular IP with NAT port-forwarding
- Custom port selection

## Tech

- **Language:** Kotlin
- **Min / target SDK:** 24 / 34
- **HTTP server:** hand-rolled on `ServerSocket`, serving a Storage Access Framework
  (SAF) tree via `androidx.documentfile` — only external dependency, tiny footprint.
- **LAN IP:** resolved via `NetworkInterface` (site-local) with a `WifiManager` fallback.

## Build

Prerequisites: JDK 17 and the Android SDK (compileSdk 34).

```sh
./gradlew assembleDebug
```

The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`.
