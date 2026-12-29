# RuvaMusic Privacy Policy

Last updated: 2026-12-29

RuvaMusic is a local-first music player. It has **no account, no
analytics, no tracking, no ads, and no server of its own**. Your music
and everything the app learns about it stay on your device.

## Data stored on your device

The app stores the following locally, in its private app storage:

- Your library index (titles, artists, albums, durations and file
  locations of songs already on your phone)
- Playlists, folders, favorites, pins and queue state
- Track analysis results (BPM, musical key, waveform peaks) used for
  Automix transitions
- Listening statistics for the Replay screen (play counts and listening
  time), starting from when the feature was introduced
- Lyrics you import or fetch, saved per track
- Your settings: theme, font, language, display name, alarm and
  playback preferences

None of this is uploaded anywhere. Uninstalling the app deletes all of
it. (Songs themselves are your files and are never modified or deleted
by the app.)

## Network use

The app makes network requests in exactly one place, and only when you
ask it to:

- **Get lyrics**: when you press the button, the app sends the track's
  title and artist name to the free [LRCLIB](https://lrclib.net)
  service to search for lyrics, and saves the result on your device.
  Nothing is sent automatically or in the background.

The separate **Search lyrics on web** button simply opens a web search
in your browser; from that point your browser's own privacy policy
applies.

There are no other network connections: no telemetry, no crash
reporting, no update checks, no advertising SDKs.

## Permissions and why

- **Audio / media access** (`READ_MEDIA_AUDIO`, and
  `READ_EXTERNAL_STORAGE` on Android 12 and older): to find and play
  the music already on your phone.
- **Notifications** (`POST_NOTIFICATIONS`): playback controls and the
  wake-up alarm notification.
- **Foreground service / media playback**: to keep music playing while
  the app is in the background.
- **Internet** (`INTERNET`): only for the opt-in Get lyrics lookup
  described above.
- **Wake lock**: to prevent playback from being interrupted when the
  screen turns off.
- **Vibrate**: optional vibration for the wake-up alarm.
- **Boot completed** (`RECEIVE_BOOT_COMPLETED`): to reschedule the
  wake-up alarm after a reboot.
- **Full-screen intent** (`USE_FULL_SCREEN_INTENT`): to show the
  wake-up alarm over the lock screen.

## Children

RuvaMusic does not collect personal data from anyone, including
children.

## Changes

If this policy changes, the updated version will be published in this
repository with a new date above.

## Contact

Questions about privacy can be raised as an issue in this repository.
