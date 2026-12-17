<p align="center">
  <img src="docs/assets/wave-cover.png" width="100%" alt="Wave. Sound in motion. The Android player takes its warm colors from the cover of Primeiro Amor (Ao Vivo)." />
</p>

<p align="center">
  <strong>Music from YouTube Music, podcasts, and the files on your phone.</strong><br />
  One native Android player that takes its colors from whatever you’re listening to.
</p>

<p align="center">
  <a href="https://github.com/felipecastro009/wave/releases"><strong>Browse Android releases</strong></a>
  &nbsp; · &nbsp; <a href="#install-wave">Installation</a>
  &nbsp; · &nbsp; <a href="#build-from-source">Build from source</a>
  &nbsp; · &nbsp; <a href="https://github.com/felipecastro009/wave/issues">Report a bug</a>
</p>

## A little more room for the music

Scroll down Home and the mini player folds into a tiny record sleeve beside the navigation bar. The ring around the artwork keeps time with the song. Scroll back up and the controls return.

Tap the artwork to open the full player. Swipe across the cover to change tracks, follow the lyrics line by line when synced lyrics are available, or open the queue to see what’s next.

<p align="center">
  <a href="docs/assets/screen-home.png"><img src="docs/assets/screen-home.png" width="30%" alt="Home with recently played tracks and the floating mini player" /></a>
  <a href="docs/assets/screen-search.png"><img src="docs/assets/screen-search.png" width="30%" alt="Search with recent queries and genre and mood filters" /></a>
  <a href="docs/assets/screen-podcasts.png"><img src="docs/assets/screen-podcasts.png" width="30%" alt="Podcasts with an episode ready to resume and a list of new episodes" /></a>
</p>

### The version you played last night

The studio recording and the live take can have the same title. **Listen again** keeps distinct versions in your recent history and puts the last one you heard first. Start a radio station from a track you like, or add the exact song you want to hear next. Wave filters repeated suggestions and leaves your own queue choices alone.

### The part of the interview you want to hear again

Remember a phrase but forgot when the guest said it? Open an episode with a timed transcript, search for a word, and tap a result to play from its timestamp. You can also resume a long episode, change the speed, or set a sleep timer.

### The files you’ve kept for years

Open **Settings → Downloads and storage → Local files** to play music stored on your phone. Listening Insights shows your listening time, favorite artists, and busiest hours on the device. If you already keep a listening diary, you can connect Last.fm or ListenBrainz.

## Install Wave

Wave runs on **Android 8.0 and later** and supports **32 interface languages**, including right-to-left layouts.

1. Open [GitHub Releases](https://github.com/felipecastro009/wave/releases) and download the latest Wave `.apk` from **Assets**. If no Wave APK is listed, the next build is still in development.
2. Open the APK on your phone. If prompted, allow the app you used to open the file to install it.
3. Choose **Continue without account** to explore, or **Connect Google account** to bring in your YouTube Music playlists, liked songs, and listening history.

Wave uses an unofficial YouTube Music integration. Changes to the service can affect sign-in, catalog access, or playback. Wave is independent of Google and YouTube.

## What leaves your device?

- **Listening history.** Turn on **Private session** to keep new plays out of Wave’s local history and listening statistics. This setting does not make requests to streaming services anonymous.
- **Optional AI.** Transcript search works without an AI key. For episode summaries or lyric translation, add your own Gemini API key in **Settings → Advanced & AI**. Wave sends the relevant text to Gemini and caches summaries by episode and language, so reopening a saved summary does not require another request.
- **Optional integrations.** Connect a scrobbling service to send it playback information, or enable SponsorBlock to look up segments to skip. You can listen without either integration.

## Build from source

Use JDK 17, Android SDK Platform 37, and Build Tools 37.0.0. The screenshots and features above preview Wave. The public source may trail this preview. From the repository root, use the flags defined in `app/build.gradle.kts` to enable the YouTube Music catalog and playback.

```sh
if grep -q WAVE_REAL_PLAYBACK app/build.gradle.kts; then
  export WAVE_REAL_PLAYBACK=1 WAVE_YTM_PILOT=1
else
  export RESONANCE_REAL_PLAYBACK=1 RESONANCE_YTM_PILOT=1
fi
./gradlew :app:assembleDebug
```

The APK is written to `app/build/outputs/apk/debug/app-debug.apk`. A default debug build without those flags is intended for development with sample data.

<details>
<summary><strong>Development and checks</strong></summary>

Wave is written in Kotlin. Jetpack Compose renders the interface, Media3 handles playback, Room stores library data, and Coil loads artwork.

```sh
./gradlew :app:testDebugUnitTest :app:lintDebug
```

Release builds require a signing key to produce an installable APK. See the [Android build configuration](app/build.gradle.kts) for signing options.

</details>

## Found a rough edge?

[Open an issue](https://github.com/felipecastro009/wave/issues) with your phone model, Android version, Wave version, and the steps that led to the problem. For playback issues, mention whether you were streaming, listening offline, or playing a local file. Remove account details, cookies, and API keys from screenshots and logs.

[Changelog](CHANGELOG.md) · [GNU General Public License v3.0](LICENSE)
