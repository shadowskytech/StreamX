<div align="center">

<img src="docs/logo.svg" width="72" height="72" alt="StreamX logo">

# StreamX

Minimal Android music player fork with multi-source playback and no-login Listen Together (Jam).

[Releases](https://github.com/shadowskytech/StreamX/releases/latest) ·
[Server](https://github.com/shadowskytech/StreamXBot)

</div>

## Overview

Forked from [StreamXProject/StreamX](https://github.com/StreamXProject/StreamX) and tuned to work seamlessly with [shadowskytech/StreamXBot](https://github.com/shadowskytech/StreamXBot):

- **Sources** — StreamX / CloudStream servers, YouTube Music, JioSaavn, addons, and plugins with configurable playback order.
- **Listen Together (Jam)** — Synced group playback without login, background next-track preloading, and drift protection.
- **Playback** — ExoPlayer disk cache, lossless/ALAC native passthrough, Automix, crossfade, equalizer, lyrics, offline downloads, and Cast.

## Install

Download `StreamX-arm64-v8a-debug.apk` from [Releases](https://github.com/shadowskytech/StreamX/releases/latest) (Android 8.0+).

## Build

Automated debug APK builds and unit tests run in GitHub Actions on every push to `main`.  
To build locally (requires JDK 21, Android SDK, and NDK):

```sh
cp local.properties.example local.properties
./gradlew :app:assembleProdDebug
```

## Credits & License

- Forked from [StreamXProject/StreamX](https://github.com/StreamXProject/StreamX), which started as a fork of [BitChord](https://github.com/kushagrasinghx/BitChord).
- Licensed under [GPL-3.0](LICENSE).
