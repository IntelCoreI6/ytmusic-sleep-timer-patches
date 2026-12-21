# YT Music Sleep Timer Patches

Custom Morphe patch bundle providing an **Automatic podcast sleep timer** for YouTube Music. It pauses eligible playback after a configurable duration during a local-time window (including cross-midnight windows like `22:00`–`06:00`).

## Add to Morphe

Click the button below, or manually add this repository URL in Morphe Manager (**Sources → + → GitHub**):

`https://github.com/IntelCoreI6/ytmusic-sleep-timer-patches`

<a href="https://morphe.software/add-source?github=IntelCoreI6/ytmusic-sleep-timer-patches">
  <img src=".github/assets/add-to-morphe.svg" alt="Add to Morphe" height="48">
</a>

## Patches list

<!-- PATCHES_START -->
> **[v1.3.0](https://github.com/IntelCoreI6/ytmusic-sleep-timer-patches/releases/tag/v1.3.0)**&nbsp;&nbsp;&middot;&nbsp;&nbsp;`main`&nbsp;&nbsp;&middot;&nbsp;&nbsp;**1 patch** across **1 app**&nbsp;&nbsp;&middot;&nbsp;&nbsp;[Full details](PATCHES.md)

| # | App | Patches | Version | Package |
|---|---|---|---|---|
| 1 | [**YouTube Music**](PATCHES.md#youtube-music-comgoogleandroidappsyoutubemusic) | 1 | `9.35.54`, `experimental 9.50.51` | [`com.google.android.apps.youtube.music`](https://play.google.com/store/apps/details?id=com.google.android.apps.youtube.music) |
<!-- PATCHES_END -->

## Options & behavior

- **Podcasts only** (`true`): Only arm the sleep timer for podcast episodes (uses YouTube Music's own `MUSIC_VIDEO_TYPE_PODCAST_EPISODE` check first, with metadata fallback).
- **Use built-in sleep timer** (`true`): Controls YouTube Music's real sleep timer controller so the sleep timer icon, countdown sheet, `+5 min`, and Cancel buttons work natively. Falls back gracefully to the `MediaSession` timer if unavailable.
- **Window start** (`22:00`): 24-hour local time (`HH:mm`). If equal to **Window end**, the timer is active all day.
- **Window end** (`06:00`): 24-hour local time (`HH:mm`). Cross-midnight windows like `22:00`–`06:00` keep working after midnight.
- **Timer duration (minutes)** (`30`): Integer, `1`–`180`.
- **Reset timer when paused** (`false`): When off (default), pausing preserves the remaining countdown and the timer only resets when you start a new show (episodes of the same show keep the running timer). Turn on to reset the countdown whenever playback is paused or stopped.
- **Minimum duration fallback (minutes)** (`0` = disabled): Optional fallback (`0`–`300`) that treats items at least this long as podcasts when explicit podcast metadata is missing.
- **Debug logging** (`false`): Logs `MediaMetadata` keys/extras and timer transitions to `logcat` under tag `AutoSleepTimer`.

Changing patch-time defaults requires repatching. When patched together with **Morphe Patches** (via Expert Mode), all options are also editable live inside YouTube Music under **Settings → Morphe → Podcast sleep timer** (stored separately in `auto_sleep_timer_prefs`, with a **Reset to patch defaults** action and live status readout).

### Testing metadata detection on device

If you enable **Debug logging** when patching, inspect what YouTube Music writes to `MediaSession` metadata with:

```bash
adb logcat -s AutoSleepTimer:D
```

### Building locally

```bash
./gradlew buildAndroid
```

The built `.mpp` bundle is written to `patches/build/libs/patches-*.mpp`.

## Notes

- Hooks all `android.media.session.MediaSession.setMetadata` and `setPlaybackState` call sites (covers framework `MediaSession`, AndroidX `MediaSessionCompat`, and Media3 legacy stubs).
- Currently declares experimental compatibility with YouTube Music `9.50.51`. Live APK/device testing is recommended before relying on it.
- Licensed under the [GNU General Public License v3.0](LICENSE). See [NOTICE](NOTICE) for details.
