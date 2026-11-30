package com.example.musicwidget

import android.media.session.MediaController
import android.media.session.PlaybackState

/**
 * Spotify's shuffle button has three states: off -> shuffle -> smart shuffle -> off.
 * Spotify tells us the state only through the custom actions it offers on its media session
 * (e.g. TURN_SHUFFLE_ON means "shuffle is currently off"), so we classify those by name.
 */
object ShuffleModes {
    const val OFF = 0
    const val SHUFFLE = 1
    const val SMART = 2

    private enum class Kind { SHUFFLE_ON, SHUFFLE_OFF, SMART_ON, SMART_OFF }

    // Remembers that we just switched smart shuffle on, in case Spotify then only offers "off".
    @Volatile private var smartHint = false

    private fun kindOf(a: PlaybackState.CustomAction): Kind? {
        val text = "${a.action} ${a.name}".lowercase()
        if (!text.contains("shuffle")) return null
        val words = text.split(Regex("[^a-z]+")).toSet()
        val smart = text.contains("smart")
        return when {
            "off" in words -> if (smart) Kind.SMART_OFF else Kind.SHUFFLE_OFF
            "on" in words -> if (smart) Kind.SMART_ON else Kind.SHUFFLE_ON
            else -> null
        }
    }

    /** Which mode Spotify is in right now, worked out from the actions it is offering. */
    fun stateOf(actions: List<PlaybackState.CustomAction>): Int {
        val kinds = actions.mapNotNull { kindOf(it) }.toSet()
        return when {
            Kind.SHUFFLE_ON in kinds -> { smartHint = false; OFF }        // offered "turn shuffle on"
            Kind.SMART_ON in kinds -> { smartHint = false; SHUFFLE }      // offered "turn smart shuffle on"
            Kind.SMART_OFF in kinds -> SMART
            Kind.SHUFFLE_OFF in kinds -> if (smartHint) SMART else SHUFFLE
            else -> OFF
        }
    }

    /** One tap: off -> shuffle -> smart shuffle -> off. */
    fun advance(c: MediaController) {
        val actions = c.playbackState?.customActions ?: return
        val byKind = LinkedHashMap<Kind, PlaybackState.CustomAction>()
        for (a in actions) kindOf(a)?.let { byKind.putIfAbsent(it, a) }

        val next = when (stateOf(actions)) {
            OFF -> byKind[Kind.SHUFFLE_ON]
            SHUFFLE -> byKind[Kind.SMART_ON] ?: byKind[Kind.SHUFFLE_OFF]   // no smart shuffle? straight to off
            else -> byKind[Kind.SHUFFLE_OFF] ?: byKind[Kind.SMART_OFF]
        } ?: return

        if (kindOf(next) == Kind.SMART_ON) smartHint = true
        c.transportControls.sendCustomAction(next, null)
    }
}
