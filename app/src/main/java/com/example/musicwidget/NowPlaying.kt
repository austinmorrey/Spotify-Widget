package com.example.musicwidget

import android.graphics.Bitmap
import android.os.SystemClock

data class NowPlaying(
    val title: String = "Nothing playing",
    val artist: String = "",
    val art: Bitmap? = null,
    val trackUri: String = "",
    val isPlaying: Boolean = false,
    val durationMs: Long = 0L,
    val positionMs: Long = 0L,      // position at sampleTimeMs
    val sampleTimeMs: Long = 0L,    // SystemClock.elapsedRealtime() when positionMs was valid
    val speed: Float = 1f,
    val output: String = "This phone",
    val shuffle: Int = ShuffleModes.OFF,   // OFF / SHUFFLE / SMART
    val saved: Boolean = false,            // track is in the user's library
) {
    /** Current position, extrapolated from the last sample so we only need to ask Spotify every few seconds. */
    fun positionNow(): Long {
        if (!isPlaying) return positionMs
        val p = positionMs + ((SystemClock.elapsedRealtime() - sampleTimeMs) * speed).toLong()
        return if (durationMs > 0) p.coerceIn(0L, durationMs) else p
    }
}

object NowPlayingStore {
    @Volatile var current = NowPlaying()

    /** Bumped on every button press, so a poll that was already in flight can be thrown away. */
    @Volatile var epoch = 0

    /** Library status of one track, remembered so we only ask Spotify once per track. */
    @Volatile var savedFor: String? = null
    @Volatile var savedValue = false
}
