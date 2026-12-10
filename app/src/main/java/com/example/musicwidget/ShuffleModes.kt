package com.example.musicwidget

/**
 * Spotify's shuffle button has three states: off -> shuffle -> smart shuffle.
 * The Web API can only switch plain shuffle on or off, so the widget toggles between those two.
 * If smart shuffle was turned on in Spotify, the widget still shows it, and a tap turns shuffle off.
 */
object ShuffleModes {
    const val OFF = 0
    const val SHUFFLE = 1
    const val SMART = 2

    fun fromApi(shuffle: Boolean, smart: Boolean) = when {
        smart -> SMART
        shuffle -> SHUFFLE
        else -> OFF
    }
}
