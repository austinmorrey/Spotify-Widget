package com.example.musicwidget

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Starts the updater after the phone restarts, if you've already signed in. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED && SpotifyAuth.isSignedIn(context)) {
            PlayerService.start(context.applicationContext)
        }
    }
}
