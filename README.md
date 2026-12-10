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

The widget uses the Spotify Web API. You sign in once (Authorization Code flow with PKCE, so there is no client secret in the app).

1. `PlayerService` is a foreground service. While the screen is on it asks `GET /me/player` every 3 seconds (8 when paused) for the track, cover art, position, shuffle state and device name. Between polls it moves the seek bar itself from the last known position.
2. `WidgetRenderer` builds the widget with plain `RemoteViews` and sends it to the launcher.
3. Buttons call the Web API (`/me/player/play`, `pause`, `next`, `previous`, `shuffle`, and `/me/library` for save). The widget updates straight away and the next poll corrects it if Spotify disagreed.

## Requirements

- Android 12 (API 31) or higher
- A Samsung phone running One UI (other launchers should work, but I've only tested Samsung's)
- Spotify installed, with something playing on any of your devices
- A Spotify Premium account. Development Mode apps need the app owner to have Premium, and playback control needs it too
- Android Studio to build it

## Setup

1. Go to https://developer.spotify.com/dashboard and create an app. Tick "Web API" and add this redirect URI: `com.example.musicwidget://callback`
2. Copy the app's Client ID. You'll paste it into the app itself in step 5, so it never goes into the code.
3. Clone the repo, open it in Android Studio and let Gradle sync.
4. Run it on your phone. USB debugging or wireless debugging both work.
5. When the app opens, allow notifications (this only shows the small "keeping the widget up to date" notification), paste your Client ID into the box and tap Connect Spotify.
6. Long-press the home screen, open Widgets, find the widget and add it.

If the widget stops updating, set the app's battery usage to Unrestricted in Settings.

## Project structure

| File | What it does |
|---|---|
| `SpotifyAuth.kt` | Login (PKCE), token storage and refresh |
| `SpotifyApi.kt` | The Web API calls and parsing the playback state |
| `Http.kt` | Small HTTP helper |
| `PlayerService.kt` | Polls Spotify, moves the seek bar between polls, drives the updates |
| `WidgetRenderer.kt` | Builds the widget: background, wave frames, seek bar and buttons |
| `MusicWidgetProvider.kt` | The widget's entry point for the launcher |
| `TransportReceiver.kt` | Handles button taps |
| `BootReceiver.kt` | Restarts the service after a reboot |
| `ShuffleModes.kt` | Shuffle states |
| `Themes.kt` | Colour sets, including the album art colours |
| `NowPlaying.kt` | The data the widget shows |
| `res/layout/widget_music.xml` | The one-row widget layout (the default) |
| `res/layout/widget_music_tall.xml` | The two-row layout, used automatically when the widget is resized taller (`TALL_MIN_DP` in `WidgetRenderer.kt`) |
| `res/xml/music_widget_info.xml` | Widget size and launcher settings |

## Things you can change

- **Colour set:** tap the output icon on the widget, or change the starting theme in `Themes.kt`.
- **Wave speed:** `android:flipInterval` on the `ViewFlipper` in `widget_music.xml`. A bigger number is slower.
- **Smoothness vs battery:** `TICK_MS` in `PlayerService.kt` (and `PLAYING_MS` for how often Spotify is asked). A smaller number gives smoother movement but sends more updates.
- **Album art look:** `ART_ZOOM` in `WidgetRenderer.kt`, and the brightness value in `background()`.
- **Size:** the card height in `widget_music.xml`, and the size settings in `music_widget_info.xml`.

## Limitations

- Widgets can't animate on their own. The seek bar only moves when the app sends an update, so it moves in small steps rather than a true slide.
- You can't drag the seek bar. Widgets only accept taps.
- The Web API has no push updates, so changes made in Spotify can take up to 3 seconds to show.
- Smart shuffle can't be switched from the Web API, so the shuffle button toggles plain shuffle on and off.
- Spotify limits Development Mode apps (Premium owner, up to 5 users) and has no published rate limit, so don't poll much faster than every 2 seconds.
- The album art colours are worked out by the app, so they won't always match Samsung's own player.

## What I learned

- Why Jetpack Glance couldn't do what I wanted, and how `RemoteViews` works instead
- How the launcher merges and re-applies widget updates, and why sending the whole widget several times a second makes it freeze
- Using `ViewFlipper` to run an animation inside a widget, and why adding its frames in code made it reset
- Signing in with OAuth PKCE and polling the Spotify Web API from a foreground service

## Notes

This is a personal project. It isn't affiliated with or endorsed by Spotify or Samsung. I used AI to help me debug and speed things up, and I tested it on my own phone.
