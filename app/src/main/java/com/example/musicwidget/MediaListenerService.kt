package com.example.musicwidget

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.PowerManager
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.util.Log
import kotlinx.coroutines.*

class MediaListenerService : NotificationListenerService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var msm: MediaSessionManager? = null
    private var controller: MediaController? = null
    private var ticker: Job? = null

    private var artKey: String? = null
    private var artScaled: Bitmap? = null

    private val component by lazy { ComponentName(this, MediaListenerService::class.java) }

    // When the screen comes on, redraw everything so the widget is right straight away.
    private val screenOn = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            WidgetRenderer.fullUpdate(applicationContext)
        }
    }

    private val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { pick(it) }

    private val callback = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) = publish()
        override fun onPlaybackStateChanged(state: PlaybackState?) = publish()
        override fun onSessionDestroyed() { detach(); publish() }
    }

    override fun onListenerConnected() {
        Log.d(TAG, "listener connected")
        val m = getSystemService(MediaSessionManager::class.java)
        msm = m
        m.addOnActiveSessionsChangedListener(sessionsListener, component)
        pick(m.getActiveSessions(component))
        startTicker()
        registerReceiver(screenOn, IntentFilter(Intent.ACTION_SCREEN_ON), Context.RECEIVER_NOT_EXPORTED)
    }

    override fun onListenerDisconnected() {
        Log.d(TAG, "listener disconnected")
        msm?.removeOnActiveSessionsChangedListener(sessionsListener)
        try { unregisterReceiver(screenOn) } catch (_: IllegalArgumentException) {}
        ticker?.cancel()
        detach()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    // ---- once a second while playing and the screen is on ----

    private fun startTicker() {
        ticker?.cancel()
        val pm = getSystemService(PowerManager::class.java)
        ticker = scope.launch {
            var n = 0
            while (isActive) {
                delay(TICK_MS)
                try {
                    if (NowPlayingStore.current.isPlaying && pm.isInteractive) {
                        n++
                        // Every ~30s do a complete redraw, in case the launcher restarted and lost
                        // the background/wave images. In between, send the small updates.
                        if (n % REFRESH_EVERY == 0) WidgetRenderer.fullUpdate(applicationContext)
                        else WidgetRenderer.tick(applicationContext)
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "tick failed", e)
                }
            }
        }
    }

    // ---- session handling ----

    private fun pick(sessions: List<MediaController>?) {
        // Spotify only. Remove the filter to follow any player.
        val target = sessions?.firstOrNull { it.packageName == SPOTIFY }
        if (target?.sessionToken == controller?.sessionToken) { publish(); return }
        detach()
        controller = target
        target?.registerCallback(callback)
        Log.d(TAG, "picked session: ${target?.packageName}")
        publish()
    }

    private fun detach() {
        controller?.unregisterCallback(callback)
        controller = null
    }

    private fun publish() {
        val c = controller
        val md = c?.metadata
        val ps = c?.playbackState
        val old = NowPlayingStore.current

        val actions = ps?.customActions.orEmpty()
        fun offers(key: String) = actions.any { it.action.contains(key, true) }

        val next = if (c == null || md == null) {
            NowPlaying()
        } else {
            NowPlaying(
                title = md.getString(MediaMetadata.METADATA_KEY_TITLE) ?: "Unknown",
                artist = md.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: "",
                art = artFor(md),
                isPlaying = ps?.state == PlaybackState.STATE_PLAYING,
                durationMs = md.getLong(MediaMetadata.METADATA_KEY_DURATION),
                positionMs = ps?.position ?: 0L,
                sampleTimeMs = ps?.lastPositionUpdateTime?.takeIf { it > 0 } ?: SystemClock.elapsedRealtime(),
                speed = ps?.playbackSpeed?.takeIf { it > 0f } ?: 1f,
                output = outputName(c),
                shuffle = ShuffleModes.stateOf(actions),
                saved = offers("CHECK"),
            )
        }

        Log.d(TAG, "publish: ${next.title} playing=${next.isPlaying} pos=${next.positionMs}/${next.durationMs}")
        ps?.customActions?.let { list ->
            if (list.isNotEmpty()) Log.d(TAG, "custom actions: " + list.joinToString { "${it.action} (${it.name})" } + " -> shuffle state ${ShuffleModes.stateOf(list)}")
        }

        val needFull = old.title != next.title || old.artist != next.artist ||
            old.isPlaying != next.isPlaying || (old.art == null) != (next.art == null) ||
            old.output != next.output || old.durationMs != next.durationMs ||
            old.shuffle != next.shuffle || old.saved != next.saved

        NowPlayingStore.current = next
        NowPlayingStore.controller = c

        if (needFull) WidgetRenderer.fullUpdate(applicationContext) else WidgetRenderer.tick(applicationContext)
    }

    // controller.metadata hands back a brand-new Bitmap object on every call, so we can't compare
    // covers by identity. Key the cache on the track instead.
    private fun artFor(md: MediaMetadata): Bitmap? {
        val key = "${md.getString(MediaMetadata.METADATA_KEY_TITLE)}|" +
            "${md.getString(MediaMetadata.METADATA_KEY_ARTIST)}|" +
            "${md.getString(MediaMetadata.METADATA_KEY_ALBUM)}"
        val src = md.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: md.getBitmap(MediaMetadata.METADATA_KEY_ART)
        if (src == null) return if (key == artKey) artScaled else null
        if (key == artKey && artScaled != null) return artScaled
        artKey = key
        artScaled = if (src.width > 640)
            Bitmap.createScaledBitmap(src, 640, (src.height * 640f / src.width).toInt(), true)
        else src
        return artScaled
    }

    // Best effort. Spotify Connect targets (e.g. a MacBook) are NOT exposed to apps,
    // so for those this just says "Another device".
    private fun outputName(c: MediaController): String {
        if (c.playbackInfo?.playbackType == MediaController.PlaybackInfo.PLAYBACK_TYPE_REMOTE) return "Another device"
        val am = getSystemService(AudioManager::class.java)
        val dev = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull {
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || it.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET || it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                it.type == AudioDeviceInfo.TYPE_USB_HEADSET
        }
        return dev?.productName?.toString()?.takeIf { it.isNotBlank() } ?: "This phone"
    }

    companion object {
        private const val TAG = "MW"

        // How often we check whether the thumb needs to move. Smaller = smoother but heavier
        // on the launcher. Try 500 if scrolling around your home screen gets laggy.
        private const val TICK_MS = 250L
        private val REFRESH_EVERY = (30_000L / TICK_MS).toInt()
        private const val SPOTIFY = "com.spotify.music"
    }
}
