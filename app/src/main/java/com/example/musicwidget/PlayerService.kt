package com.example.musicwidget

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlin.math.abs
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Replaces the old notification listener. It asks the Spotify Web API what is playing every few
 * seconds (only while the screen is on), and in between moves the seek bar by itself using the
 * last known position. It runs as a foreground service so Android keeps it alive.
 */
class PlayerService : Service() {

    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Main +
            CoroutineExceptionHandler { _, e -> Log.e(TAG, "uncaught in service", e) }
    )
    private var started = false
    private lateinit var notification: Notification
    private var lastEndPoll = 0L
    private var lastPollAt = 0L
    @Volatile private var forceFull = false     // next publish must redraw everything
    private var homePkg: String? = null
    private var lastHomeEvent = 0L

    private val screenOn = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = refreshNow()
    }

    /**
     * The widget has just become visible (screen on, unlocked, back on the home screen). While it
     * wasn't, the launcher may have missed updates and still show an old song, so redraw it now
     * and again as soon as fresh data arrives.
     */
    private var followUp: Job? = null

    private fun refreshNow() {
        forceFull = true
        WidgetRenderer.fullUpdate(applicationContext)
        wake.trySend(Unit)
        // Once more a moment later with the fresh data: the launcher may not have been on screen
        // yet (or may have been busy) the first time.
        followUp?.cancel()
        followUp = scope.launch {
            delay(2.seconds)
            WidgetRenderer.fullUpdate(applicationContext)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Widget updates", NotificationManager.IMPORTANCE_MIN)
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_spotify)
            .setContentTitle("Music widget")
            .setContentText("Keeping the widget up to date")
            .setContentIntent(open)
            .setOngoing(true)
            .build()
        running = true
        goForeground()
    }

    // Android kills the whole app if a startForegroundService() call isn't answered with
    // startForeground(). That applies to every call, not just the first, so this runs on each start.
    private fun goForeground() {
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        goForeground()
        if (!started) {
            started = true
            homePkg = packageManager.resolveActivity(
                Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY
            )?.activityInfo?.packageName
            ContextCompat.registerReceiver(
                this, screenOn,
                IntentFilter(Intent.ACTION_SCREEN_ON).apply { addAction(Intent.ACTION_USER_PRESENT) },
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            scope.launch { pollLoop() }
            scope.launch { tickLoop() }
        }
        wake.trySend(Unit)   // every start (login finished, button pressed...) means "look now"
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        try { unregisterReceiver(screenOn) } catch (_: IllegalArgumentException) {}
        scope.cancel()
        super.onDestroy()
    }

    // ---- asking Spotify ----

    private suspend fun pollLoop() {
        val pm = getSystemService(PowerManager::class.java)
        while (true) {
            // One bad poll must never stop the loop for good, so everything is caught and logged.
            try {
                if (!SpotifyAuth.isSignedIn(this)) {
                    showSignedOut()
                    wake.receive()
                } else if (!pm.isInteractive) {
                    wake.receive()                      // screen off: sleep until it comes on
                } else {
                    val wait = pollOnce()
                    withTimeoutOrNull(wait.milliseconds) { wake.receive() }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "poll loop error", e)
                delay(ERROR_MS.milliseconds)
            }
        }
    }

    /** Returns how long to wait before the next poll. */
    private suspend fun pollOnce(): Long {
        val epoch = NowPlayingStore.epoch
        val t0 = SystemClock.elapsedRealtime()
        val result = SpotifyApi.player(this)
        val t1 = SystemClock.elapsedRealtime()
        // A button was pressed while this request was in flight, so its answer may be stale.
        if (epoch != NowPlayingStore.epoch) {
            Log.d(TAG, "poll discarded: a button was pressed while it was in flight")
            return 300L
        }
        lastPollAt = SystemClock.elapsedRealtime()

        return when (result) {
            is PlayerResult.Idle -> {
                Log.d(TAG, "poll: nothing playing")
                publish(NowPlaying())
                IDLE_MS
            }
            is PlayerResult.Active -> {
                val st = result.state
                Log.d(TAG, "poll: ${st.title} playing=${st.isPlaying} pos=${st.progressMs}/${st.durationMs} device=${st.deviceName}")
                publish(toNowPlaying(st, (t0 + t1) / 2))
                if (result.state.isPlaying) PLAYING_MS else IDLE_MS
            }
            is PlayerResult.Failure -> {
                Log.w(TAG, "player failed: ${result.code} (retry-after ${result.retryAfterSec}s)")
                // Show the problem on the widget so it isn't just silently frozen.
                when (result.code) {
                    -1 -> {}   // no connection: keep showing what we have
                    429 -> publish(NowPlaying(title = "Spotify rate limit, retrying in ${maxOf(result.retryAfterSec, 5)}s"))
                    else -> publish(NowPlaying(title = "Spotify error ${result.code}"))
                }
                if (result.code == 429) maxOf(result.retryAfterSec, 5) * 1000L else ERROR_MS
            }
        }
    }

    private suspend fun toNowPlaying(st: PlayerState, sampleMs: Long): NowPlaying {
        val old = NowPlayingStore.current

        // Cover art: only downloaded when the track changes.
        val art = when (st.artUrl) {
            null -> null
            artUrl if artBmp != null -> artBmp
            else -> SpotifyApi.fetchArt(st.artUrl).also { if (it != null) { artUrl = st.artUrl; artBmp = it } }
        }

        // Library status: only asked once per track (button presses update it directly).
        val uri = st.trackUri
        if (uri.isNotBlank() && NowPlayingStore.savedFor != uri) {
            SpotifyApi.isSaved(this, uri)?.let { NowPlayingStore.savedFor = uri; NowPlayingStore.savedValue = it }
        }
        val saved = uri.isNotBlank() && NowPlayingStore.savedFor == uri && NowPlayingStore.savedValue

        // If our own extrapolated position is already within ~1s of Spotify's, keep it,
        // otherwise the thumb would twitch a little on every poll.
        val sameTrack = old.trackUri == uri && old.isPlaying && st.isPlaying
        val keepAnchor = sameTrack && abs(old.positionNow() - st.progressMs) < 1200

        return NowPlaying(
            title = st.title,
            artist = st.artist,
            art = art,
            trackUri = uri,
            isPlaying = st.isPlaying,
            durationMs = st.durationMs,
            positionMs = if (keepAnchor) old.positionMs else st.progressMs,
            sampleTimeMs = if (keepAnchor) old.sampleTimeMs else sampleMs,
            output = st.deviceName,
            shuffle = ShuffleModes.fromApi(st.shuffle, st.smartShuffle),
            saved = saved,
        )
    }

    private var artUrl: String? = null
    private var artBmp: android.graphics.Bitmap? = null

    private fun showSignedOut() {
        val next = NowPlaying(title = "Tap to connect Spotify")
        if (NowPlayingStore.current.title != next.title) publish(next)
    }

    private fun publish(next: NowPlaying) {
        val old = NowPlayingStore.current
        val needFull = old.title != next.title || old.artist != next.artist ||
            old.isPlaying != next.isPlaying || old.art !== next.art ||
            old.output != next.output || old.durationMs != next.durationMs ||
            old.shuffle != next.shuffle || old.saved != next.saved || old.trackUri != next.trackUri
        NowPlayingStore.current = next
        if (needFull || forceFull) {
            Log.d(TAG, "publish: full update for '${next.title}' playing=${next.isPlaying} art=${next.art != null} forced=$forceFull")
            forceFull = false
            WidgetRenderer.fullUpdate(applicationContext)
        } else {
            WidgetRenderer.tick(applicationContext)
        }
    }

    // ---- moving the seek bar between polls ----

    /** True if the home screen was shown since we last looked. Needs the Usage access permission. */
    private fun launcherCameToFront(): Boolean {
        val home = homePkg ?: return false
        return UsageAccess.granted(this) && homeResumedSince(home)
    }

    private fun homeResumedSince(home: String): Boolean = try {
        val now = System.currentTimeMillis()
        val events = getSystemService(UsageStatsManager::class.java).queryEvents(now - 3_000, now)
        val e = UsageEvents.Event()
        var found = false
        while (events.hasNextEvent()) {
            events.getNextEvent(e)
            if (e.eventType == UsageEvents.Event.ACTIVITY_RESUMED && e.packageName == home && e.timeStamp > lastHomeEvent) {
                lastHomeEvent = e.timeStamp
                found = true
            }
        }
        found
    } catch (ex: Exception) {
        Log.w(TAG, "usage query failed: ${ex.message}")
        false
    }

    private suspend fun tickLoop() {
        val pm = getSystemService(PowerManager::class.java)
        var n = 0
        var beat = 0
        while (true) {
            delay(TICK_MS.milliseconds)
            try {
                val s = NowPlayingStore.current
                if (beat % 4 == 3 && pm.isInteractive && launcherCameToFront()) {
                    Log.d(TAG, "launcher came to the front")
                    refreshNow()
                }
                if (++beat % 20 == 0) {   // every ~5s: proof that this loop is alive
                    Log.d(TAG, "alive: '${s.title}' playing=${s.isPlaying} screenOn=${pm.isInteractive} " +
                        "lastPoll=${SystemClock.elapsedRealtime() - lastPollAt}ms ago")
                }
                if (s.isPlaying && pm.isInteractive) {
                    n++
                    // Every ~30s redraw everything, in case the launcher restarted and lost the images.
                    if (n % REFRESH_EVERY == 0) WidgetRenderer.fullUpdate(applicationContext)
                    else WidgetRenderer.tick(applicationContext)

                    // Track just ran out: ask Spotify straight away instead of waiting for the next poll.
                    val now = SystemClock.elapsedRealtime()
                    if (s.durationMs > 0 && s.positionNow() >= s.durationMs - 100 && now - lastEndPoll > 2000) {
                        lastEndPoll = now
                        wake.trySend(Unit)
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "tick failed", e)
            }
        }
    }

    companion object {
        private const val TAG = "MW"
        private const val CHANNEL = "widget_updates"
        private const val NOTIF_ID = 1

        // How often we ask Spotify. Their rate limit is a rolling 30-second window and is not
        // published, so don't go much lower than ~2s. Between polls the bar is extrapolated.
        private const val PLAYING_MS = 3_000L
        private const val IDLE_MS = 8_000L
        private const val ERROR_MS = 10_000L

        // How often the thumb/time are redrawn. Smaller = smoother but heavier on the launcher.
        private const val TICK_MS = 250L
        private const val REFRESH_EVERY = (30_000L / TICK_MS).toInt()

        @Volatile private var running = false
        private val wake = Channel<Unit>(Channel.CONFLATED)   // "poll now" / "screen came on"

        /** Asks the running service to poll right now. Only starts it if it isn't already running. */
        fun nudge(c: Context) {
            wake.trySend(Unit)
            if (!running) start(c)
        }

        /** Starts the service. Safe to call from anywhere. */
        fun start(c: Context) {
            try {
                ContextCompat.startForegroundService(c, Intent(c, PlayerService::class.java))
            } catch (e: Exception) {
                // Android refuses to start foreground services from the background in some cases.
                Log.w(TAG, "couldn't start service: ${e.message}")
            }
        }
    }
}
