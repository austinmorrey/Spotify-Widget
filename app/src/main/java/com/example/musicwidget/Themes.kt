package com.example.musicwidget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.core.content.edit
import androidx.core.graphics.get
import androidx.core.graphics.scale

/** fill = played part of the bar + thumb. wave = 3 ARGB colours, back layer to front layer. */
class WidgetTheme(val name: String, val fill: Int, val wave: IntArray)

object Themes {
    private const val PREFS = "mw_prefs"
    private const val KEY = "theme"

    // Which colour set a fresh install starts on (index into `all`).
    private const val DEFAULT_INDEX = 0

    val all: List<WidgetTheme> = listOf(
        WidgetTheme("Slate", 0xFF34457A.toInt(),
            intArrayOf(0x995C70B8.toInt(), 0x88A0A0AC.toInt(), 0xE6FFFFFF.toInt())),
        WidgetTheme("Spotify green", 0xFF1AA34A.toInt(),
            intArrayOf(0x991DB954.toInt(), 0x8890D8A8.toInt(), 0xE6F2FFF6.toInt())),
        WidgetTheme("Sunset", 0xFFD9552F.toInt(),
            intArrayOf(0x99FF7A59.toInt(), 0x88FFC48C.toInt(), 0xE6FFF1E0.toInt())),
        WidgetTheme("Ocean", 0xFF1E7FBF.toInt(),
            intArrayOf(0x9938B6FF.toInt(), 0x8890E0EF.toInt(), 0xE6EAFBFF.toInt())),
        WidgetTheme("Violet", 0xFF6F45C9.toInt(),
            intArrayOf(0x99A77BFF.toInt(), 0x88D0B8FF.toInt(), 0xE6F5EEFF.toInt())),
        WidgetTheme("Mono", 0xFF8A9099.toInt(),
            intArrayOf(0x99FFFFFF.toInt(), 0x66FFFFFF.toInt(), 0xE6FFFFFF.toInt())),
        // Empty wave array = "build the colours from the current album art".
        WidgetTheme("Album art", 0, intArrayOf()),
    )

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun index(c: Context): Int = prefs(c).getInt(KEY, DEFAULT_INDEX).coerceIn(0, all.lastIndex)

    /** Moves to the next colour set and saves it. */
    fun next(c: Context): WidgetTheme {
        val n = (index(c) + 1) % all.size
        prefs(c).edit { putInt(KEY, n) }
        return all[n]
    }

    /** The theme to draw with right now (resolves "Album art" using the current cover). */
    fun current(c: Context, art: Bitmap?): WidgetTheme {
        val t = all[index(c)]
        return if (t.wave.isEmpty()) fromAccent(accentFromArt(art)) else t
    }

    private fun fromAccent(a: Int) = WidgetTheme(
        "Album art", a,
        intArrayOf(
            withAlpha(a, 0x99),
            withAlpha(mixWithWhite(a, 0.55f), 0x88),
            withAlpha(mixWithWhite(a, 0.90f), 0xE6),
        )
    )

    // Most vivid colour on the cover, nudged so it stays readable on the dark card.
    private fun accentFromArt(art: Bitmap?): Int {
        val fallback = 0xFF5C70B8.toInt()
        if (art == null) return fallback
        val small = art.scale(24, 24)
        val hsv = FloatArray(3)
        var best = 0f
        var bestColor = fallback
        for (y in 0 until small.height) for (x in 0 until small.width) {
            val px = small[x, y]
            Color.colorToHSV(px, hsv)
            val score = hsv[1] * hsv[2]
            if (score > best) { best = score; bestColor = px }
        }
        Color.colorToHSV(bestColor, hsv)
        hsv[1] = hsv[1].coerceIn(0.45f, 0.90f)
        hsv[2] = hsv[2].coerceIn(0.55f, 0.85f)
        return Color.HSVToColor(hsv)
    }

    private fun withAlpha(c: Int, alpha: Int) = (c and 0x00FFFFFF) or (alpha shl 24)

    // Moves colour `a` towards white by `t` (0 = unchanged, 1 = white).
    private fun mixWithWhite(a: Int, t: Float): Int = Color.rgb(
        (Color.red(a) + (255 - Color.red(a)) * t).toInt(),
        (Color.green(a) + (255 - Color.green(a)) * t).toInt(),
        (Color.blue(a) + (255 - Color.blue(a)) * t).toInt(),
    )
}
