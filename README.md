# Spotify Widget

A custom Spotify home screen widget for Samsung phones, styled after the One UI 9 media player. I built it for my own phone, from scratch, in Kotlin.

<!-- Add a screenshot or screen recording here -->
<!-- ![Widget preview](docs/preview.gif) -->

## Features

- Track title and artist, with the album art dimmed behind the card
- Seek bar with a live wave animation that runs from the start of the bar to the thumb
- Thumb and time update smoothly while music plays
- Working controls: previous, play/pause, next
- Shuffle button that cycles through off, shuffle and smart shuffle
- Save to library button (plus when unsaved, tick when saved)
- Colour sets for the wave and seek bar, including one that takes its colours from the album art
- Tap the output icon to switch colour sets
- Tap the card to open Spotify

## How it works

The widget doesn't use the Spotify Web API, so there are no API keys and no login. Instead it reads Spotify's Android media session.

1. `MediaListenerService` is a notification listener. It finds Spotify's media session and watches the track, cover art, playback state and position.
2. `WidgetRenderer` builds the widget with plain `RemoteViews` and sends it to the launcher.
3. Buttons send commands back to Spotify through the media session's transport controls and custom actions.

Shuffle and save use the custom actions Spotify exposes on its session, such as `TURN_SHUFFLE_ON` and `CHECK_FILL`.

## Requirements

- Android 12 (API 31) or higher
- A Samsung phone running One UI (other launchers should work, but I've only tested Samsung's)
- Spotify installed
- Android Studio to build it
- Notification access granted to the app

## Setup

1. Clone the repo and open it in Android Studio.
2. Let Gradle sync. The project needs these dependencies:
   ```
   implementation("androidx.palette:palette-ktx:1.0.0")
   implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
   ```
3. Run it on your phone. USB debugging or wireless debugging both work.
4. When the app opens, grant notification access. You can also find it under Settings > Notifications > Notification access.
5. Play something in Spotify.
6. Long-press the home screen, open Widgets, find the widget and add it.

If the widget doesn't update, turn notification access off and on again for the app, and set the app's battery usage to Unrestricted in Settings.

## Project structure

| File | What it does |
|---|---|
| `MediaListenerService.kt` | Watches Spotify's media session and drives the updates |
| `WidgetRenderer.kt` | Builds the widget: background, wave frames, seek bar and buttons |
| `MusicWidgetProvider.kt` | The widget's entry point for the launcher |
| `TransportReceiver.kt` | Handles button taps |
| `ShuffleModes.kt` | Works out the shuffle state and moves to the next one |
| `Themes.kt` | Colour sets, including the album art colours |
| `NowPlaying.kt` | The data the widget shows |
| `res/layout/widget_music.xml` | The widget layout |
| `res/xml/music_widget_info.xml` | Widget size and launcher settings |

## Things you can change

- **Colour set:** tap the output icon on the widget, or change the starting theme in `Themes.kt`.
- **Wave speed:** `android:flipInterval` on the `ViewFlipper` in `widget_music.xml`. A bigger number is slower.
- **Smoothness vs battery:** `TICK_MS` in `MediaListenerService.kt`. A smaller number gives smoother movement but sends more updates.
- **Album art look:** `ART_ZOOM` in `WidgetRenderer.kt`, and the brightness value in `background()`.
- **Size:** the card height in `widget_music.xml`, and the size settings in `music_widget_info.xml`.

## Limitations

- Widgets can't animate on their own. The seek bar only moves when the app sends an update, so it moves in small steps rather than a true slide.
- You can't drag the seek bar. Widgets only accept taps.
- The output device name is a best guess. Android doesn't give apps the Spotify Connect device name.
- Shuffle and save depend on the custom actions Spotify offers. Spotify can change these in any update.
- The album art colours use Android's Palette tool, so they won't always match Samsung's own player.

## What I learned

- Why Jetpack Glance couldn't do what I wanted, and how `RemoteViews` works instead
- How the launcher merges and re-applies widget updates, and why sending the whole widget several times a second makes it freeze
- Using `ViewFlipper` to run an animation inside a widget, and why adding its frames in code made it reset
- Reading media sessions and custom actions through a notification listener

## Notes

This is a personal project. It isn't affiliated with or endorsed by Spotify or Samsung. I used AI to help me debug and speed things up, and I tested it on my own phone.
