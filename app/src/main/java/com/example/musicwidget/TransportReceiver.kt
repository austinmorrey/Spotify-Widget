package com.example.musicwidget

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.session.MediaController
import android.widget.Toast

class TransportReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val what = intent.action?.substringAfterLast('.')

        // Tapping the output icon cycles the colour set. Works even when nothing is playing.
        if (what == "theme") {
            val t = Themes.next(context)
            WidgetRenderer.fullUpdate(context)
            Toast.makeText(context, t.name, Toast.LENGTH_SHORT).show()
            return
        }

        val c = NowPlayingStore.controller ?: return
        val tc = c.transportControls
        when (what) {
            "prev" -> tc.skipToPrevious()
            "next" -> tc.skipToNext()
            "toggle" -> if (NowPlayingStore.current.isPlaying) tc.pause() else tc.play()
            // Spotify exposes shuffle / like as custom actions. Names vary, so match loosely.
            // Check Logcat (tag MW) for the real names and tighten these if needed.
            "shuffle" -> ShuffleModes.advance(c)   // off -> shuffle -> smart shuffle -> off
            "like" -> custom(c, "CHECK", "ADD", "PLUS", "LIKE", "SAVE", "HEART", "FAVOR") // CHECK_FILL = already saved
        }
    }

    private fun custom(c: MediaController, vararg keys: String) {
        val actions = c.playbackState?.customActions ?: return
        val hit = actions.firstOrNull { a ->
            keys.any { k -> a.action.contains(k, true) || a.name.toString().contains(k, true) }
        } ?: return
        c.transportControls.sendCustomAction(hit, null)
    }
}
