package com.example.musicwidget

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import kotlinx.coroutines.*
import kotlin.time.Duration.Companion.milliseconds

class TransportReceiver : BroadcastReceiver() {

    private companion object {
        const val RESTART_AFTER_MS = 3_000L
    }

    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        val what = intent.action?.substringAfterLast('.')

        // Tapping the output icon cycles the colour set. Works even when nothing is playing.
        if (what == "theme") {
            val t = Themes.next(app)
            WidgetRenderer.fullUpdate(app)
            Toast.makeText(app, t.name, Toast.LENGTH_SHORT).show()
            return
        }
        if (!SpotifyAuth.isSignedIn(app)) return

        PlayerService.nudge(app)   // a widget tap is allowed to start it if Android had stopped it
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.Main).launch {
            try {
                run(app, what)
            } catch (e: Exception) {
                Log.e("MW", "command failed", e)
            } finally {
                pending.finish()
            }
        }
    }

    /**
     * Updates the widget straight away (so it feels instant), then tells Spotify. A moment later the
     * service polls and corrects the widget if Spotify disagreed.
     */
    private suspend fun run(c: Context, what: String?) {
        val s = NowPlayingStore.current
        NowPlayingStore.epoch++

        val code = when (what) {
            "toggle" -> {
                NowPlayingStore.current = s.copy(
                    isPlaying = !s.isPlaying, positionMs = s.positionNow(), sampleTimeMs = SystemClock.elapsedRealtime()
                )
                WidgetRenderer.fullUpdate(c)
                if (s.isPlaying) SpotifyApi.pause(c) else SpotifyApi.play(c)
            }
            "next" -> SpotifyApi.next(c)
            "prev" -> {
                // Like Spotify's own button: more than 3 seconds in, go back to the start of this
                // song; otherwise go to the previous one.
                if (s.positionNow() > RESTART_AFTER_MS) {
                    NowPlayingStore.current = s.copy(positionMs = 0, sampleTimeMs = SystemClock.elapsedRealtime())
                    WidgetRenderer.tick(c)
                    SpotifyApi.seek(c, 0)
                } else {
                    SpotifyApi.previous(c)
                }
            }
            "shuffle" -> {
                val on = s.shuffle == ShuffleModes.OFF          // off -> shuffle; shuffle or smart -> off
                NowPlayingStore.current = s.copy(shuffle = if (on) ShuffleModes.SHUFFLE else ShuffleModes.OFF)
                WidgetRenderer.fullUpdate(c)
                SpotifyApi.setShuffle(c, on)
            }
            "like" -> {
                if (s.trackUri.isBlank()) return
                val save = !s.saved
                NowPlayingStore.savedFor = s.trackUri
                NowPlayingStore.savedValue = save
                NowPlayingStore.current = s.copy(saved = save)
                WidgetRenderer.fullUpdate(c)
                val r = if (save) SpotifyApi.save(c, s.trackUri) else SpotifyApi.unsave(c, s.trackUri)
                if (!SpotifyApi.ok(r)) NowPlayingStore.savedValue = !save     // undo
                r
            }
            else -> return
        }

        Log.d("MW", "command $what -> HTTP $code")
        if (!SpotifyApi.ok(code)) {
            val msg = when (code) {
                403 -> "Spotify refused: controlling playback needs Premium"
                404 -> "No active Spotify device. Start playing in Spotify first."
                429 -> "Spotify is rate limiting requests. Try again in a moment."
                -1 -> "No connection"
                else -> "Spotify error $code"
            }
            Toast.makeText(c, msg, Toast.LENGTH_SHORT).show()
        }
        delay(600.milliseconds)                 // Spotify takes a moment to report the new state
        NowPlayingStore.epoch++    // make sure the poll below isn't discarded
        PlayerService.nudge(c)     // = poll now
    }
}
