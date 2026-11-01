package com.example.musicwidget

import android.graphics.Bitmap
import android.media.session.MediaController
import android.os.SystemClock

data class NowPlaying(
    val title: String = "Nothing playing",
    val artist: String = "",
    val art: Bitmap? = null,
    val isPlaying: Boolean = false,
    val durationMs: Long = 0L,
    val positionMs: Long = 0L,      // position at sampleTimeMs
    val sampleTimeMs: Long = 0L,    // SystemClock.elapsedRealtime() when positionMs was valid
    val speed: Float = 1f,
    val output: String = "This phone",
    val shuffleOn: Boolean = false,   // Spotify is offering SHUFFLE_OFF
    val saved: Boolean = false,       // Spotify is offering CHECK_FILL (track already in library)
) {
    /** Current position, extrapolated from the last sample so we never need to poll Spotify. */
    fun positionNow(): Long {
        if (!isPlaying) return positionMs
        val p = positionMs + ((SystemClock.elapsedRealtime() - sampleTimeMs) * speed).toLong()
        return if (durationMs > 0) p.coerceIn(0L, durationMs) else p
    }
}

object NowPlayingStore {
    @Volatile var current = NowPlaying()
    @Volatile var controller: MediaController? = null
}
