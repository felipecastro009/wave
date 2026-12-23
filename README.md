<div align="center">

<picture>
  <source media="(prefers-color-scheme: light)" srcset="docs/assets/wave-github-banner-light.webp" />
  <source media="(prefers-color-scheme: dark)" srcset="docs/assets/wave-github-banner.webp" />
  <img src="docs/assets/wave-github-banner-light.webp" width="100%" alt="Wave — Sound in motion. Native Android music and podcast player with Acústica Tinta OKLCH dynamic palettes." />
</picture>

# Wave

**Sound in motion.**

Music from YouTube Music, podcasts, local audio files, and configurable lossless sources.<br />
One native Android player whose Acústica Tinta interface takes its colors from whatever you’re listening to.

<br />

<a href="https://github.com/felipecastro009/wave/releases">
  <picture>
    <source media="(max-width: 600px) and (prefers-color-scheme: light)" srcset="docs/assets/wave-release-mobile-light.svg" />
    <source media="(max-width: 600px)" srcset="docs/assets/wave-release-mobile.svg" />
    <source media="(prefers-color-scheme: light)" srcset="docs/assets/wave-release-light.svg" />
    <img src="docs/assets/wave-release.svg" alt="Latest pre-release v1.0.0-beta.11" />
  </picture>
</a>
&nbsp;
<a href="LICENSE">
  <picture>
    <source media="(max-width: 600px) and (prefers-color-scheme: light)" srcset="docs/assets/wave-license-mobile-light.svg" />
    <source media="(max-width: 600px)" srcset="docs/assets/wave-license-mobile.svg" />
    <source media="(prefers-color-scheme: light)" srcset="docs/assets/wave-license-light.svg" />
    <img src="docs/assets/wave-license.svg" alt="Licensed under GNU GPL-3.0" />
  </picture>
</a>
&nbsp;
<a href="CHANGELOG.md">
  <picture>
    <source media="(max-width: 600px) and (prefers-color-scheme: light)" srcset="docs/assets/wave-changelog-mobile-light.svg" />
    <source media="(max-width: 600px)" srcset="docs/assets/wave-changelog-mobile.svg" />
    <source media="(prefers-color-scheme: light)" srcset="docs/assets/wave-changelog-light.svg" />
    <img src="docs/assets/wave-changelog.svg" alt="View Changelog" />
  </picture>
</a>

<br />

### Get Wave

<a href="https://github.com/felipecastro009/wave/releases">
  <picture>
    <source media="(max-width: 600px) and (prefers-color-scheme: light)" srcset="docs/assets/wave-github-download-mobile-light.svg" />
    <source media="(max-width: 600px)" srcset="docs/assets/wave-github-download-mobile.svg" />
    <source media="(prefers-color-scheme: light)" srcset="docs/assets/wave-github-download-light.svg" />
    <img src="docs/assets/wave-github-download.svg" alt="Download Wave APK from GitHub Releases" />
  </picture>
</a>
&nbsp;&nbsp;
<a href="#build-from-source">
  <picture>
    <source media="(max-width: 600px) and (prefers-color-scheme: light)" srcset="docs/assets/wave-source-mobile-light.svg" />
    <source media="(max-width: 600px)" srcset="docs/assets/wave-source-mobile.svg" />
    <source media="(prefers-color-scheme: light)" srcset="docs/assets/wave-source-light.svg" />
    <img src="docs/assets/wave-source.svg" alt="Build Wave from source" />
  </picture>
</a>

<br />

<sub>Android 8.0+ (API 26) &nbsp;·&nbsp; 32 languages (including RTL) &nbsp;·&nbsp; Account-free by default &nbsp;·&nbsp; GNU GPL v3.0</sub>

<br />

<sub><a href="#screenshots">Screenshots</a> &nbsp;·&nbsp; <a href="#audio-sources">Sources</a> &nbsp;·&nbsp; <a href="#features">Features</a> &nbsp;·&nbsp; <a href="#languages">Languages</a> &nbsp;·&nbsp; <a href="#install--verify">Install</a> &nbsp;·&nbsp; <a href="#build-from-source">Build</a> &nbsp;·&nbsp; <a href="#faq">FAQ</a></sub>

</div>

<br />

> [!IMPORTANT]
> **Unofficial client & lawful use.** Wave uses an unofficial YouTube Music integration and is independent of Google and YouTube. Upstream service changes can affect sign-in, catalog access, or playback. Optional third-party sources (such as Qobuz addon or a personal Muzo Data API key) and optional Gemini AI features remain governed by their respective terms. Please use Wave lawfully and support artists.

## Why Wave?

Most music apps make you choose between streaming convenience, local audio quality, and visual calm. **Wave** is built natively in Kotlin and Jetpack Compose to bring those together without visual clutter or forced accounts:

- **Acústica Tinta OKLCH theming:** A pure-Kotlin OKLCH palette engine derives adaptive light and dark color schemes from the current album or episode cover, with automatic WCAG AA (4.5:1) and high-contrast AAA (7:1) legibility guards, Outfit variable typography, and full reduced-motion support.
- **Multi-source audio under your control:** Wave defaults to **Downloads → Local files → Qobuz → YouTube Music → Muzo Data**, keeping **Qobuz** above YouTube Music for Hi-Res/lossless priority. In **Lossless** mode, Wave runs a strict two-pass search and honestly reports the detected input codec and format.
- **Local ownership & optional sign-in:** Start listening immediately without signing in, pick your **Preferred quality** (Automatic / High / Lossless) right in onboarding, and export local favorites and playlists as JSON anytime (never including cookies or credentials).
- **True Offline mode:** Turn on **Offline mode** to block app network connections before the socket layer and play strictly from downloaded tracks and local files.

## Screenshots

All captures below are real **Acústica Tinta Light Mode** screens running on Android 15 with live playback and artwork theming (no mock fixtures).

<p align="center">
  <a href="docs/assets/showcase/row-01-home-library.webp">
    <picture>
      <source media="(max-width: 600px)" srcset="docs/assets/showcase/row-01-home-library-mobile.webp" />
      <img src="docs/assets/showcase/row-01-home-library.webp" width="100%" alt="Wave Home with Featured Today above Jump back in, floating mini player, Library with Downloads card, and Onboarding Preferred quality selector" />
    </picture>
  </a>
</p>

<p align="center">
  <a href="docs/assets/showcase/row-02-player-lyrics.webp">
    <picture>
      <source media="(max-width: 600px)" srcset="docs/assets/showcase/row-02-player-lyrics-mobile.webp" />
      <img src="docs/assets/showcase/row-02-player-lyrics.webp" width="100%" alt="Wave artwork-tinted Expanded Player with MP3 320 KBPS codec badge, live LRCLIB Synced Lyrics, Up Next Queue, and tinted mini player" />
    </picture>
  </a>
</p>

<p align="center">
  <a href="docs/assets/showcase/row-03-podcasts-search.webp">
    <picture>
      <source media="(max-width: 600px)" srcset="docs/assets/showcase/row-03-podcasts-search-mobile.webp" />
      <img src="docs/assets/showcase/row-03-podcasts-search.webp" width="100%" alt="Wave Podcasts hub with Featured spotlight and Discover grid, Search with Radio, Podcasts, Search by lyrics, Moods, and Genres" />
    </picture>
  </a>
</p>

<p align="center">
  <a href="docs/assets/showcase/row-04-audio-insights.webp">
    <picture>
      <source media="(max-width: 600px)" srcset="docs/assets/showcase/row-04-audio-insights-mobile.webp" />
      <img src="docs/assets/showcase/row-04-audio-insights.webp" width="100%" alt="Wave Quality and Sources with Qobuz above YouTube Music, Sound and Transitions with 5-band Equalizer presets, Settings, and Listening Insights" />
    </picture>
  </a>
</p>

## Audio sources

Default resolution order prioritizes local files and lossless streaming before standard catalog fallback:

| Priority | Source | Lossless / Hi-Res | Offline | Account required | API key required |
| :-: | :--- | :-: | :-: | :-: | :-: |
| 1 | **Downloads** | Yes (per file) | Yes | No | No |
| 2 | **Local files** (`FLAC`, `WAV`, `ALAC`, `MP3`, `OPUS`, `AAC`, `M4A`, `OGG`) | Yes | Yes | No | No |
| 3 | **Qobuz** addon *(ordered above YouTube Music)* | Yes (`FLAC · Hi-Res`) | No | No | No |
| 4 | **YouTube Music** (InnerTube + InnerTubeX + NewPipe fallback) | No (`OPUS` / `AAC`) | No | Optional | No |
| 5 | **Muzo Data** *(opt-in)* | Yes (`FLAC` / `AAC`) | No | No | Yes (BYOK) |

## Features

### Playback & audio
- **Resilient Media3 engine:** ExoPlayer with gapless queue transitions (`StableSessionPlayer`), persistent process playback runtime, 512 MiB LRU audio cache, and bounded two-attempt seek and stream recovery (InnerTubeX, native client ladder, and NewPipeExtractor fallback).
- **Quality modes & transparent reporting:** Choose **Automatic**, **High**, or **Lossless** in **Onboarding** or **Settings → Quality & sources** (two-pass lossless search, optional fallback, Wi-Fi-only lossless guard, fast start). Tap the codec badge in the player to open **Audio Info** (source, format, codec, bit depth, sample rate, bitrate, match type, and fallback reason).
- **64-bit 5-band parametric Equalizer & DSP:** Pure-Kotlin biquad equalizer (60 / 230 / 910 / 3600 / 14000 Hz + soft-knee limiter) with **Off**, **Studio**, **Bass**, **Vocal**, and **Acoustic** presets and live curve preview, plus **Volume transition / crossfade** (**0–12 s**; quick presets **Off / 3 s / 5 s / 8 s**), **Skip silence**, opt-in **Normalize volume** (attenuation-only from native loudness metadata), **Sleep timer**, and **Playback speed**.

### Library, offline & imports
- **Account-free by default:** Explore, build local playlists, save favorites, and play local audio without signing in.
- **Optional YouTube Music sync:** Connect your Google account for opt-in outbox-based sync of likes, playlists, and eligible listening history, with per-account isolation and playlist conflict resolution.
- **Local files, downloads & integrity check:** MediaStore scanner for local audio; offline downloads with pause, resume, cancel, storage overview, and **Download health** verification for incomplete files; **Offline mode** that blocks app network sockets.
- **Import from Spotify & local backups:** Paste any public Spotify playlist URL to match tracks on YouTube Music and save locally (or to your account) with optional re-sync. Export and restore local favorites and playlists as `.json` anytime — cookies and credentials are never exported.

### Lyrics & discovery
- **Synced lyrics & lyric search:** Line-synced and plain lyrics via **LRCLIB** with YouTube Music fallback, tap-to-seek verses, **Search by lyrics** to find a song from a remembered line, and **Live lyrics in notification** (media notification and compatible Dynamic/Atomic Islands on ColorOS, OriginOS, and HyperOS).
- **Shareable lyric cards & translation:** Render 1080×1350 editorial lyric quote cards in the active track’s dynamic palette, and translate lyrics into your app language with nothing to configure — a Gemini API key, when you add one, is used as an optional upgrade.
- **Smart Radio & modular Home:** Start a radio mix from favorites, discover new tracks, or blend up to five seed songs. **Home** defaults to **Featured Today** above **Jump back in**, with customizable shelf ordering and visibility. **DiversityEngine** deduplicates clones, enforces artist cooldown, and respects **Don’t recommend** and excluded artists.

### Podcasts
- **Dedicated Podcasts hub:** **Featured** spotlight card, **Discover** 2-column grid, **Continue listening** with remaining time, **Your shows**, and **New episodes** with *All*, *In progress*, and *Downloads* filters.
- **Episode details & transcript excerpt search:** Show notes, chapters, playback speed, ±10 s / 15 s / 30 s skip controls, sleep timer, and **Find a passage** — search a timed transcript and jump straight to the matching timestamp without an AI key.
- **Cached AI episode summaries (optional):** Add your own Gemini API key to generate episode summaries cached locally by episode and language.

### Privacy & optional integrations
- **Private session:** Pauses local listening history, stats, playback checkpointing, and recommendation learning (does not anonymize requests to upstream streaming services).
- **On-device Listening Insights:** Listening time, tracks played, unique and discovered artists, streaks, peak hour, hourly activity, and top artists/tracks/albums across 7 d, 30 d, 6 m, Year, or All time — with history clearing and **LGPD JSON export**.
- **Hardened local storage:** Session cookies, Gemini API key, Muzo API key, and scrobbling credentials are encrypted with **Android Keystore AES-GCM** in `noBackupFilesDir`, with `android:allowBackup="false"`, `usesCleartextTraffic="false"`, and no bundled analytics SDKs.
- **Optional integrations:** **SponsorBlock**, **Last.fm / Libre.fm** and **ListenBrainz** scrobbling, optional BYOK **Gemini API**, Android Auto (`MediaLibrarySession`), Home Screen widget, and an in-app **GitHub Releases** update checker.
- **What leaves the device, and when:** lyric translation sends the lyric text to Google’s public translate endpoint (`translate.googleapis.com`, plus `inputtools.google.com` for romanization) — no key, no account, and only for the song you asked to translate. The update check asks `api.github.com` for Wave’s own releases with a `WaveMusic/<version>` user agent, at most once every 24 hours, and **Check automatically** in Settings turns it off. Beyond that, requests only go where the feature you are using needs them: catalogue and stream lookups to YouTube Music and to the sources you enable in **Quality & sources**, metadata to MusicBrainz, lyrics to LRCLIB, scrobbles only to the account you connected, and Gemini or Muzo calls only when you have added their key.

## Languages

Wave ships with **32 interface languages**, including **4 right-to-left (RTL)** layouts (`ar`, `fa`, `he`, `ur`), and a searchable per-app language picker in **Settings → Language & region**.

<p align="center">
  <picture>
    <source media="(max-width: 600px) and (prefers-color-scheme: light)" srcset="docs/assets/wave-languages-mobile-light.svg" />
    <source media="(max-width: 600px)" srcset="docs/assets/wave-languages-mobile.svg" />
    <source media="(prefers-color-scheme: light)" srcset="docs/assets/wave-languages-light.svg" />
    <img src="docs/assets/wave-languages.svg" alt="Wave supports 32 interface languages across 6 writing systems: 18 Latin, 4 RTL, 4 CJK, 3 Indic and Thai, 2 Cyrillic, and 1 Greek" />
  </picture>
</p>

<details>
<summary><strong>All 32 supported locales</strong></summary>

- **Latin (18):** English (`en`), Português (Brasil) (`pt-BR`), Português (Portugal) (`pt-PT`), Español (`es`), Français (`fr`), Deutsch (`de`), Italiano (`it`), Čeština (`cs`), Filipino (`fil`), Magyar (`hu`), Bahasa Indonesia (`id`), Bahasa Melayu (`ms`), Nederlands (`nl`), Polski (`pl`), Română (`ro`), Svenska (`sv`), Türkçe (`tr`), Tiếng Việt (`vi`)
- **RTL (4):** العربية (`ar`), فارسی (`fa`), עברית (`he`), اردو (`ur`)
- **CJK (4):** 日本語 (`ja`), 한국어 (`ko`), 简体中文 (`zh-CN`), 繁體中文 (`zh-TW`)
- **Indic & Thai (3):** বাংলা (`bn`), हिन्दी (`hi`), ไทย (`th`)
- **Cyrillic (2):** Русский (`ru`), Українська (`uk`)
- **Greek (1):** Ελληνικά (`el`)

</details>

## Install & verify

1. Download the signed `wave-<version>.apk` and `wave-<version>.apk.sha256` from [GitHub Releases](https://github.com/felipecastro009/wave/releases).
2. *(Optional, recommended)* Verify integrity before installing:
   ```sh
   sha256sum -c wave-<version>.apk.sha256
   ```
3. Allow installing unknown apps for your browser or file manager when prompted by Android, then open the APK.

> [!NOTE]
> Public releases (`com.wave.music`) are signed with the publishing certificate. Local QA variants (`internal` signed with the debug keystore, and `rcIntegrated` installed as `com.wave.music.rcintegrated`) use a different signature and cannot directly overwrite a public release.

### What’s not included yet
- No Wear OS, Android TV, or desktop companion app.
- No exclusive USB DAC / bit-perfect output mode.
- Tablet / landscape orientation remains locked to portrait until dedicated medium/expanded layouts are approved.

## Build from source

### Requirements
- **JDK 17** (Eclipse Temurin 17 is used in CI)
- **Android SDK Platform 37** (`platforms;android-37.0`) and **Build Tools 37.0.0**
- **Gradle 9.4.1** (included via `./gradlew`)

### Debug APK with YouTube Music catalog & playback

```sh
export WAVE_REAL_PLAYBACK=1 WAVE_YTM_PILOT=1
./gradlew :app:assembleDebug
```

The APK is written to `app/build/outputs/apk/debug/app-debug.apk`. A default debug build without those flags runs simulated playback with sample data for offline UI development.

<details>
<summary><strong>Other builds, checks &amp; core stack</strong></summary>

- **Unit tests, instrumented test compile & lint:**
  ```sh
  ./gradlew :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin :app:lintDebug
  ```
- **Minified local QA builds (R8, debug-signed):**
  ```sh
  ./gradlew :app:assembleInternal -Dorg.gradle.jvmargs=-Xmx4g
  # Side-by-side private RC package (com.wave.music.rcintegrated):
  ./gradlew :app:assembleRcIntegrated -Dorg.gradle.jvmargs=-Xmx4g
  ```
- **Signed release build:** Set `WAVE_RELEASE_STORE_FILE`, `WAVE_RELEASE_STORE_PASSWORD`, `WAVE_RELEASE_KEY_ALIAS`, and `WAVE_RELEASE_KEY_PASSWORD` before running `./gradlew :app:assembleRelease -Dorg.gradle.jvmargs=-Xmx4g`. Without those variables, release APKs are intentionally produced unsigned.
- **Core stack:** Kotlin 2.5.0 · Jetpack Compose (BOM 2026.09.00) & Material 3 Expressive · Media3 1.11.1 (ExoPlayer, MediaSession, HLS/DASH) · Room 2.8.5 · WorkManager 2.10.1 · Coil 3 · OkHttp 5 · Ktor 3 · InnerTube + InnerTubeX + NewPipeExtractor fallback.

</details>

## FAQ

- **Do I need a Google account to use Wave?** No. You can browse, play music, listen to podcasts, use local files, and pick your preferred audio quality in onboarding without signing in.
- **Does Muzo Data spend credits automatically?** No. Muzo Data is disabled by default, requires your own API key (BYOK), and asks for explicit consent before any paid lookup or lossless promotion.
- **Why did Android say *App not installed / signatures do not match*?** You likely tried installing a debug-signed build (`internal` / debug) over a public release (`com.wave.music`), or vice versa. Install matching release builds to upgrade in place without losing data.

## Contributing & changelog

Found a bug or have a focused improvement? [Open an issue](https://github.com/felipecastro009/wave/issues) with your device model, Android version, Wave version, and reproduction steps (for playback bugs, note whether you were streaming, playing offline, or playing a local file, and remove any cookies, tokens, or API keys from logs and screenshots).

- Release APKs: [GitHub Releases](https://github.com/felipecastro009/wave/releases)
- Release history: [CHANGELOG.md](CHANGELOG.md)
- License: [GNU General Public License v3.0](LICENSE)

### Contributors

- **Felipe Castro** ([@felipecastro009](https://github.com/felipecastro009))

---

<div align="center">
  <sub><strong>Wave</strong> · Sound in motion. · Licensed under <a href="LICENSE">GNU GPL v3.0</a></sub>
</div>
