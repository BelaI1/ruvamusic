<p align="center">
  <img src="docs/images/icon.svg" alt="RuvaMusic icon" width="140">
</p>

<h1 align="center">RuvaMusic</h1>

<p align="center"><strong>Your local music, mixed like a DJ.</strong></p>

<p align="center">A local-first Android music player with a Rust core — Automix
transitions, synced lyrics, Made for You mixes, Arabic/English. By Belal.</p>

RuvaMusic is a local-first Android music player by Belal, built with a Rust
core and a native Android shell. It plays the music already on your phone —
no account, no streaming catalog, no ads — and treats transitions between
songs as a first-class feature: every track is analyzed on-device for tempo
and key, and songs are blended into each other with beat-matched Automix
transitions you can inspect and edit.

- **Platform:** Android 7.0+ (minSdk 24), arm64-v8a and armeabi-v7a
- **Current version:** v0.28.2
- **Languages:** English and Arabic, with full RTL layout
- **License:** MIT

**[Download the latest APK](https://github.com/BelaI1/ruvamusic/releases/latest)**
from the Releases page and install it (Android 7+). It installs over
previous versions, keeping your library, playlists and analysis cache.

## Screenshots

<p align="center">
  <img src="docs/images/listen-now.svg" alt="Listen Now with Made for You mixes" width="200">
  <img src="docs/images/now-playing.svg" alt="Now Playing" width="200">
  <img src="docs/images/mix-editor.svg" alt="Transition editor on a black canvas" width="200">
  <img src="docs/images/library.svg" alt="Library with pinned songs and BPM/key chips" width="200">
</p>

<p align="center"><em>Listen Now · Now Playing · Transition editor · Library
(shown with the bundled demo tracks)</em></p>

## Highlights

### Automix and the transition editor
- On-device analysis of every track: decimal BPM, beat phase, musical key
  with Camelot notation, energy, waveform peaks, intro/outro detection and
  16/32-beat phrases. Analysis runs in the background with a quick pass
  first, so playback never waits for it.
- Beat-matched transitions planned from BPM, Camelot compatibility and
  energy, with tempo sync inside about ±6% and phrase-boundary mix points.
- Transition presets: **Auto, Fade, Rise, Bass Swap, Echo Out, Blend,
  Filter Sweep** and **Drop Cut**, each with a short explanation of when to
  use it.
- A dedicated transition editor on a pure black canvas: two overlapping
  frequency-colored waveforms (blue lows, orange/gold mids, white highs),
  beat grid, highlighted transition region, and draggable volume / EQ /
  effect curves that change real playback.
- Pick any two songs yourself and choose exactly which segment of each one
  is used, with waveform handles and segment preview. Saved mixes can be
  played, edited and deleted.
- **Mixed Playlist** view for any playlist: average BPM, a colored
  compatibility pill between consecutive songs, tap a pill to edit that
  transition, and Smart Reorder with before/after preview and Undo.
- **Smart Shuffle** that plans the next track in advance so shuffled
  playback still gets real Automix transitions, weighted by compatibility
  with genuine randomness and no repeats until the cycle ends.

### Library and discovery
- Automatic scan of the phone's music after audio permission, with
  background metadata/artwork decoding and a thumbnail cache.
- Listen Now, Library, Mix, Search and Settings tabs with a floating glass
  tab bar and mini player.
- **Made for You** smart playlists built from your own library: Your Daily
  Mix, Rediscover, High Energy and Chill Mix, ordered for smooth Automix
  transitions, plus "Play more like this" from any song.
- Pin songs, playlists, albums, artists and folders to the top of the
  library, with manual reordering and search inside the pinned list.
- Playlist folders with Play/Shuffle for the whole folder, move-to-folder,
  rename and manual ordering of playlists and folders.
- Advanced search with scope filters (songs/artists/albums/favorites/
  pinned), BPM ranges, Camelot key filters and sorting by relevance, BPM,
  energy, newest or most played.
- **Replay** listening statistics: this month / this year / all time,
  listening time, streaks, a last-7-days chart, and top songs, artists
  and albums. All stored locally.
- **Play Next / Add to Queue** with a manual queue that takes priority over
  shuffle, an editable Up Next list, and Automix replanning for the song
  that will actually play next.

### Lyrics
- Synchronized lyrics in Now Playing with the current line highlighted;
  tap a line to seek to it.
- Import `.lrc` files inside the app, or read embedded lyrics from MP3
  (ID3 USLT/SYLT), FLAC/Ogg Vorbis and MP4/M4A tags where present.
- **Get lyrics** button: searches by title and artist and saves the result
  locally on the track. Lyric text comes from the free LRCLIB service
  (which can return synchronized lyrics); a separate button opens a web
  search for the lyrics in the browser. Searching only happens when you
  press the button.

### Playback and sound
- Background playback with a media session, notification controls and
  lock-screen controls.
- System equalizer (typically five bands, device-dependent) with presets, Bass Boost, Virtualizer, Loudness,
  Reverb, playback speed and pitch, crossfade (0–12 s) and a sleep timer.
- **Wake-up alarm:** wake to a chosen song, your favorites, Your Daily Mix
  or your most played, with a 45-second gentle volume ramp, Automix
  transitions afterwards, snooze/stop from the lock-screen notification,
  optional vibration, and daily or one-time scheduling that survives
  reboots.

### Home screen, car and watch
- Resizable home-screen widget: compact capsule player, and a large size
  with Made for You mix cards that start playing with Automix on tap.
- Android Auto browsing (Daily Mix, favorites, pinned, most played,
  recently played, playlists, folders, all songs) with voice search and
  Up Next. Browsing is restricted to car/watch clients.
- Wear OS media controls while playing.

> Note: Android Auto and Wear OS support are implemented and verified at
> the package level; they have not yet been tested in a real car or on a
> real watch.

### Personalization and accessibility
- 10 themes (Midnight, Ocean, Sunset, Forest, Violet, Gold, Crimson,
  Arctic light, Sand light, Mono) with adjustable glass transparency.
- 9 built-in system fonts with live preview, Arabic fallback, and
  small/medium/large font sizes. No font downloads.
- Full Arabic/English interface with RTL layout; a first-launch welcome
  screen asks for your display name.
- TalkBack labels across the app, including song rows announcing title,
  artist, album, duration and state, and comfortable 48dp touch targets.
- Skeleton loading rows while the library scans or tracks analyze;
  playback is never blocked by loading states.

## Install

Download the APK (about 1.6 MB) from the [Releases](../../releases) page and
install it on an Android 7.0+ phone. The app asks for audio permission to
scan your music and notification permission for playback controls; internet
access is used only by the opt-in Get lyrics lookup described above. Each new version installs over the previous one and
keeps your data and analysis cache. The APK is signed with a personal
debug key, so Android may ask you to allow installs from your browser or
file manager.

## Build from source

No Gradle and no external libraries or crates. You need:

- Rust (stable) with the `aarch64-linux-android` and
  `armv7-linux-androideabi` targets
- Android SDK with build-tools 35.0.0, platform android-35 and NDK
  27.2.12479018 (or set `ANDROID_SDK_ROOT`, `ANDROID_NDK_ROOT`,
  `BUILD_TOOLS`, `PLATFORM`)
- A JDK (`javac`, `keytool`)
- Python 3 with numpy and Pillow, plus ffmpeg, to generate the bundled
  demo tracks, cover art and launcher icons

```sh
python3 tools/gen_assets.py   # demo tracks, covers, launcher icons
./build.sh                    # -> dist/RuvaMusic-v0.28.2.apk
```

`build.sh` runs the Rust unit tests, builds the Rust core per ABI,
compiles the Java shell, packages and signs the APK. If no signing key
exists it creates a local debug keystore (never commit it — see
`.gitignore`); your own builds will have a different signature than the
release APK, so they cannot install over it without uninstalling first.

## How it works

- **Rust core** (`rust/`): player state, playlist and queue logic,
  waveform and accent-color computation, time formatting, and the
  analysis/transition planning math. No external crates.
- **Android shell** (`app/`): native Java UI drawn with Canvas/Views,
  MediaPlayer playback, background service, media session, widgets,
  Android Auto/Wear integration and the transition editor.
- **Analysis** (`TrackAnalyzer`): onset envelope, autocorrelation tempo
  detection with half/double-time handling, Goertzel chroma and
  Krumhansl–Schmuckler key matching, cached per track.
- The only network use inside the app is the opt-in **Get lyrics** lookup
  against LRCLIB, which sends the track title and artist when you press
  the button; the separate web-search button opens your browser. There is
  no account, analytics or tracking. Everything else — library, analysis,
  statistics, mixes — stays on the device.

BPM and key detection are approximate on complex real-world songs, and
beat-phase sync through MediaPlayer is not specialist DJ software; when
analysis is missing or uncertain, transitions fall back to a clean
crossfade instead of blocking playback.

## Privacy

No account, no analytics, no tracking, no ads. Everything stays on
your device except the opt-in lyrics lookup. See
[PRIVACY.md](PRIVACY.md).

## Changelog

See [CHANGELOG.md](CHANGELOG.md). Contributions are welcome — see
[CONTRIBUTING.md](CONTRIBUTING.md).

## License

MIT © BelaI1. See [LICENSE](LICENSE).

RuvaMusic is an independent project, not affiliated with any music
streaming or lyrics service, and contains no third-party music, artwork or
branding; the bundled demo tracks and covers are synthesized in
`tools/gen_assets.py`.
