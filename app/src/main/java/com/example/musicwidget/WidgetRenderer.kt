package com.example.musicwidget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.*
import android.os.SystemClock
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * Builds the widget with plain RemoteViews.
 *
 *  fullUpdate(): everything (track change, play/pause, resize, colour change).
 *  tick():       only the bits that move (time, bar, thumb, wave width), sent as a
 *                partial update so it is cheap enough to run once a second.
 *
 * The wave animation is a ViewFlipper cycling through pre-drawn frames. The launcher
 * runs it by itself. Speed = android:flipInterval in res/layout/widget_music.xml
 * (bigger number = slower).
 */
object WidgetRenderer {

    private const val SPOTIFY = "com.spotify.music"

    // The widget switches to res/layout/widget_music_tall.xml once the launcher gives it at least
    // this much height (dp). One row is about 100dp, two rows about 200dp on most launchers.
    private const val TALL_MIN_DP = 150f

    // After a full update (several MB of bitmaps) the launcher needs a moment to unpack it. If another
    // update arrives before it has finished, it abandons the first one and the widget stays on the
    // old song. So the small seek-bar updates wait this long after every full update.
    private const val SETTLE_MS = 1200L
    private var lastFullAt = 0L

    // Must match res/layout/widget_music.xml and widget_music_tall.xml
    private const val H_PADDING_DP = 22f
    private const val THUMB_DP = 14f

    private const val TRACK_INSET_DP = THUMB_DP / 2

    // Album-art backdrop: 1.0 = whole cover fits the card height, bigger = zoomed in / more cropped.
    private const val ART_ZOOM = 1.25f

    // The frames are real children of the ViewFlipper in the layout (not added at runtime),
    // so the one-second partial updates can no longer rebuild the flipper and reset it.
    private const val WAVE_FRAMES = 30
    private val FRAME_IDS = intArrayOf(R.id.wf0, R.id.wf1, R.id.wf2, R.id.wf3, R.id.wf4, R.id.wf5, R.id.wf6, R.id.wf7, R.id.wf8, R.id.wf9, R.id.wf10, R.id.wf11, R.id.wf12, R.id.wf13, R.id.wf14, R.id.wf15, R.id.wf16, R.id.wf17, R.id.wf18, R.id.wf19, R.id.wf20, R.id.wf21, R.id.wf22, R.id.wf23, R.id.wf24, R.id.wf25, R.id.wf26, R.id.wf27, R.id.wf28, R.id.wf29)

    private var waveFrames: List<Bitmap>? = null
    private var waveKey = 0
    private var thumbBmp: Bitmap? = null
    private var thumbColor = 0
    private var bgArt: Bitmap? = null
    private var bgCompact: Bitmap? = null
    private var bgTall: Bitmap? = null
    private var coverArt: Bitmap? = null
    private var coverBmp: Bitmap? = null
    private val tallOf = HashMap<Int, Boolean>()   // which layout each widget is currently using
    private val widthCache = HashMap<Int, Float>()
    private val lastKey = HashMap<Int, Long>()   // what each widget is currently showing

    private fun ids(context: Context, mgr: AppWidgetManager): IntArray =
        mgr.getAppWidgetIds(ComponentName(context, MusicWidgetProvider::class.java))

    private fun layoutFor(tall: Boolean) = if (tall) R.layout.widget_music_tall else R.layout.widget_music

    // Height the launcher currently gives this widget: portrait uses the max height, landscape the min.
    private fun isTall(context: Context, mgr: AppWidgetManager, id: Int): Boolean {
        val land = context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val dp = mgr.getAppWidgetOptions(id).getInt(
            if (land) AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT else AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0
        )
        return dp >= TALL_MIN_DP
    }

    fun fullUpdate(context: Context) {
        val mgr = AppWidgetManager.getInstance(context)
        val s = NowPlayingStore.current
        widthCache.clear()
        for (id in ids(context, mgr)) {
            val tall = isTall(context, mgr, id)
            tallOf[id] = tall
            val rv = RemoteViews(context.packageName, layoutFor(tall))
            applyStatic(context, rv, s, tall)
            applyTick(context, mgr, id, rv, s)
            lastKey[id] = keyFor(context, mgr, id, s)
            mgr.updateAppWidget(id, rv)
        }
        lastFullAt = SystemClock.elapsedRealtime()
    }

    /**
     * Called several times a second while playing, but only sends anything when the picture
     * would actually change: the seconds label ticks over, or the thumb moves a whole pixel.
     *
     * Deliberately sent as a small FULL update rather than a "partial" one. A partial update is
     * merged by the system into the widget's stored state, which still holds the background and
     * all 30 wave bitmaps, so every tick re-sent and re-applied several MB. A small full update
     * only carries these few actions and is applied on top of the views the launcher already has
     * (bitmaps, click handlers and the wave stay as they were). fullUpdate() refreshes everything
     * now and then in case the launcher rebuilt the widget.
     */
    fun tick(context: Context) {
        if (SystemClock.elapsedRealtime() - lastFullAt < SETTLE_MS) return   // let the last full update land first
        val mgr = AppWidgetManager.getInstance(context)
        val s = NowPlayingStore.current
        for (id in ids(context, mgr)) {
            val key = keyFor(context, mgr, id, s)
            if (lastKey[id] == key) continue
            lastKey[id] = key
            // Must be the same layout as the last full update, or the launcher would rebuild the widget.
            val tall = tallOf.getOrPut(id) { isTall(context, mgr, id) }
            val rv = RemoteViews(context.packageName, layoutFor(tall))
            applyTick(context, mgr, id, rv, s)
            mgr.updateAppWidget(id, rv)
        }
    }

    // Changes whenever the seconds label or the thumb's pixel position changes.
    private fun keyFor(context: Context, mgr: AppWidgetManager, id: Int, s: NowPlaying): Long {
        val pos = s.positionNow()
        val frac = if (s.durationMs > 0) (pos.toFloat() / s.durationMs).coerceIn(0f, 1f) else 0f
        val px = (frac * trackWidthDp(context, mgr, id) * context.resources.displayMetrics.density).toInt()
        return (pos / 1000) * 100_000L + px
    }

    // ---------- things that only change on track / state / colour change ----------

    private fun applyStatic(context: Context, rv: RemoteViews, s: NowPlaying, tall: Boolean) {
        val theme = Themes.current(context, s.art)

        if (tall) {
            rv.setTextViewText(R.id.title, s.title)
            rv.setTextViewText(R.id.artist, s.artist)
            val cv = cover(s.art)
            if (cv != null) {
                rv.setViewVisibility(R.id.cover, View.VISIBLE)
                rv.setImageViewBitmap(R.id.cover, cv)
            } else {
                rv.setViewVisibility(R.id.cover, View.INVISIBLE)
            }
        } else {
            rv.setTextViewText(R.id.title, if (s.artist.isBlank()) s.title else "${s.title}  \u2022  ${s.artist}")
        }
        rv.setTextViewText(R.id.device, s.output)
        rv.setImageViewResource(R.id.btn_play, if (s.isPlaying) R.drawable.ic_pause else R.drawable.ic_play)
        // Shuffle looks dim when off; the like button is a tick when saved, a plus when not.
        rv.setImageViewResource(
            R.id.btn_shuffle,
            if (s.shuffle == ShuffleModes.SMART) R.drawable.ic_smart_shuffle else R.drawable.ic_shuffle
        )
        rv.setInt(R.id.btn_shuffle, "setImageAlpha", if (s.shuffle == ShuffleModes.OFF) 110 else 255)
        rv.setImageViewResource(R.id.btn_like, if (s.saved) R.drawable.ic_check_circle else R.drawable.ic_add_circle)
        rv.setImageViewBitmap(R.id.bg, background(s.art, tall))

        // Colours: bar fill is a white shape tinted with the theme colour; thumb is a bitmap.
        rv.setInt(R.id.track_fill, "setColorFilter", theme.fill)
        rv.setImageViewBitmap(R.id.thumb, thumb(theme.fill))

        // Wave: frames are only filled in while playing.
        rv.setViewVisibility(R.id.wave, if (s.isPlaying) View.VISIBLE else View.GONE)
        if (s.isPlaying) {
            val fr = frames(theme)
            for (i in FRAME_IDS.indices) rv.setImageViewBitmap(FRAME_IDS[i], fr[i])
        }

        rv.setOnClickPendingIntent(R.id.btn_shuffle, action(context, "shuffle"))
        rv.setOnClickPendingIntent(R.id.btn_prev, action(context, "prev"))
        rv.setOnClickPendingIntent(R.id.btn_play, action(context, "toggle"))
        rv.setOnClickPendingIntent(R.id.btn_next, action(context, "next"))
        rv.setOnClickPendingIntent(R.id.btn_like, action(context, "like"))
        rv.setOnClickPendingIntent(R.id.output_icon, action(context, "theme"))

        // Tapping the card itself opens Spotify. getLaunchIntentForPackage needs the <queries> entry
        // in the manifest; the fallback names the package directly in case it still comes back null.
        val spotify = context.packageManager.getLaunchIntentForPackage(SPOTIFY)
            ?: Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(SPOTIFY)
        rv.setOnClickPendingIntent(
            R.id.root,
            PendingIntent.getActivity(context, 0, spotify, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        )
        // Not signed in yet: tapping the card opens the connect screen instead.
        if (!SpotifyAuth.isSignedIn(context)) {
            rv.setOnClickPendingIntent(
                R.id.root,
                PendingIntent.getActivity(
                    context, 1, Intent(context, MainActivity::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )
        }
    }

    // ---------- things that move every second ----------

    private fun applyTick(context: Context, mgr: AppWidgetManager, id: Int, rv: RemoteViews, s: NowPlaying) {
        val pos = s.positionNow()
        val frac = if (s.durationMs > 0) (pos.toFloat() / s.durationMs).coerceIn(0f, 1f) else 0f
        val filledDp = frac * trackWidthDp(context, mgr, id)

        rv.setTextViewText(R.id.time_elapsed, fmt(pos))
        rv.setTextViewText(R.id.time_total, fmt(s.durationMs))
        rv.setViewLayoutWidth(R.id.track_fill, filledDp, TypedValue.COMPLEX_UNIT_DIP)
        // Wave always runs from the start of the bar to the thumb.
        rv.setViewLayoutWidth(R.id.wave, filledDp, TypedValue.COMPLEX_UNIT_DIP)
        rv.setViewLayoutMargin(R.id.wave, RemoteViews.MARGIN_START, TRACK_INSET_DP, TypedValue.COMPLEX_UNIT_DIP)
        rv.setViewLayoutMargin(R.id.thumb, RemoteViews.MARGIN_START, filledDp, TypedValue.COMPLEX_UNIT_DIP)
    }

    private fun trackWidthDp(context: Context, mgr: AppWidgetManager, id: Int): Float =
        widthCache.getOrPut(id) {
            val o = mgr.getAppWidgetOptions(id)
            val land = context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
            val dp = o.getInt(
                if (land) AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH else AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0
            )
            val widgetDp = if (dp > 0) dp.toFloat() else 320f
            // widget width - side padding - room for half a thumb at each end
            (widgetDp - 2 * H_PADDING_DP - THUMB_DP).coerceAtLeast(50f)
        }

    private fun fmt(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        return "%02d:%02d".format(s / 60, s % 60)
    }

    private fun action(c: Context, name: String): PendingIntent =
        PendingIntent.getBroadcast(
            c, name.hashCode(),
            Intent(c, TransportReceiver::class.java).setAction("com.example.musicwidget.$name"),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    // ---------- card background: dimmed album art with rounded corners ----------

    private fun background(art: Bitmap?, tall: Boolean): Bitmap {
        if (bgArt !== art) { bgArt = art; bgCompact = null; bgTall = null }
        (if (tall) bgTall else bgCompact)?.let { return it }
        // Same shape as the card (about 3.8 : 1 compact, 1.85 : 1 tall) so the corners don't stretch.
        val out = drawBackground(art, if (tall) 540 else 260)
        if (tall) bgTall = out else bgCompact = out
        return out
    }

    // Square, rounded cover for the tall layout. Cropped from the centre of the album art.
    private fun cover(art: Bitmap?): Bitmap? {
        if (art == null) return null
        if (coverArt === art) coverBmp?.let { return it }
        val size = 320
        val side = min(art.width, art.height)
        val src = Rect((art.width - side) / 2, (art.height - side) / 2, (art.width + side) / 2, (art.height + side) / 2)
        val dst = RectF(0f, 0f, size.toFloat(), size.toFloat())
        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        c.drawRoundRect(dst, 48f, 48f, p)                       // the rounded mask
        p.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN) // keep the art only inside it
        p.isFilterBitmap = true
        c.drawBitmap(art, src, dst, p)
        coverArt = art
        coverBmp = out
        return out
    }

    private fun drawBackground(art: Bitmap?, h: Int): Bitmap {
        val w = 1000
        val radius = 74f

        val tmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val tc = Canvas(tmp)
        tc.drawColor(if (art == null) 0xFF0B0B0D.toInt() else Color.BLACK)

        if (art != null) {
            // Colour taken from the cover, fading out to black towards the left and right edges.
            val base = baseColorFrom(art)
            val clear = base and 0x00FFFFFF
            val bgPaint = Paint().apply {
                shader = LinearGradient(
                    0f, 0f, w.toFloat(), 0f,
                    intArrayOf(clear, base, base, clear),
                    floatArrayOf(0f, 0.30f, 0.70f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
            tc.drawRect(0f, 0f, w.toFloat(), h.toFloat(), bgPaint)

            // Sized by height, so it is never blown up to the card's full width.
            val scale = h * ART_ZOOM / art.height
            val dw = art.width * scale
            val dh = art.height * scale
            val left = (w - dw) / 2f
            val top = (h - dh) / 2f

            val layer = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val lc = Canvas(layer)
            lc.drawBitmap(art, null, RectF(left, top, left + dw, top + dh), Paint(Paint.FILTER_BITMAP_FLAG))

            // Fade the cover's left and right edges out into the background colour.
            val fade = Paint().apply {
                shader = LinearGradient(
                    left, 0f, left + dw, 0f,
                    intArrayOf(0x00000000, 0xFF000000.toInt(), 0xFF000000.toInt(), 0x00000000),
                    floatArrayOf(0f, 0.35f, 0.65f, 1f),
                    Shader.TileMode.CLAMP
                )
                xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
            }
            lc.drawRect(left, 0f, left + dw, h.toFloat(), fade)

            tc.drawBitmap(layer, 0f, 0f, Paint().apply { alpha = 170 }) // 170 = how bright the cover is
            layer.recycle()
        }
        tc.drawColor(0x55000000) // light scrim so the text stays readable

        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = BitmapShader(tmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        }
        Canvas(out).drawRoundRect(RectF(0f, 0f, w.toFloat(), h.toFloat()), radius, radius, p)
        tmp.recycle()

        return out
    }

    // Average colour of the cover, darkened so it works as a card background.
    private fun baseColorFrom(art: Bitmap): Int {
        val small = Bitmap.createScaledBitmap(art, 16, 16, true)
        var r = 0L; var g = 0L; var b = 0L
        for (y in 0 until small.height) for (x in 0 until small.width) {
            val px = small.getPixel(x, y)
            r += Color.red(px); g += Color.green(px); b += Color.blue(px)
        }
        val n = small.width * small.height
        val hsv = FloatArray(3)
        Color.colorToHSV(Color.rgb((r / n).toInt(), (g / n).toInt(), (b / n).toInt()), hsv)
        hsv[1] = hsv[1].coerceAtMost(0.75f)
        hsv[2] = hsv[2].coerceIn(0.24f, 0.46f)
        return Color.HSVToColor(hsv)
    }

    // ---------- thumb ----------

    private fun thumb(fill: Int): Bitmap {
        thumbBmp?.let { if (thumbColor == fill) return it }
        val s = 84
        val b = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = fill
        c.drawCircle(s / 2f, s / 2f, s / 2f, p)
        p.style = Paint.Style.STROKE
        p.strokeWidth = 11f
        p.color = Color.WHITE
        c.drawCircle(s / 2f, s / 2f, s / 2f - 5.5f, p)
        thumbBmp = b
        thumbColor = fill
        return b
    }

    // ---------- wave frames ----------

    private fun frames(theme: WidgetTheme): List<Bitmap> {
        val key = theme.wave.contentHashCode()
        val cached = waveFrames
        if (cached != null && key == waveKey) return cached
        return buildFrames(theme.wave).also { waveFrames = it; waveKey = key }
    }

    private data class Layer(val amp: Float, val freq: Double, val m: Int, val color: Int)

    private fun buildFrames(colors: IntArray): List<Bitmap> {
        val w = 400
        val h = 40
        val layers = listOf(
            Layer(1.00f, 1.6, 1, colors[0]),   // back
            Layer(0.80f, 2.4, -1, colors[1]),  // middle
            Layer(0.62f, 1.9, 2, colors[2]),   // front
        )
        return List(WAVE_FRAMES) { i ->
            val t = 2.0 * PI * i / WAVE_FRAMES
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
            for (l in layers) {
                val path = Path()
                path.moveTo(0f, h.toFloat())
                var px = 0
                while (px <= w) {
                    val x = px.toDouble() / w
                    // hump that rises quickly on the left and dies out at the playhead
                    val env = x.pow(0.55) * (1 - x).pow(1.2) / 0.336
                    // integer multiples of t, so the last frame flows back into the first
                    val osc = 0.5 + 0.5 * sin(2 * PI * l.freq * x + l.m * t)
                    val y = h - (h * 0.95 * l.amp * env * osc).toFloat()
                    path.lineTo(px.toFloat(), y)
                    px += 2
                }
                path.lineTo(w.toFloat(), h.toFloat())
                path.close()
                paint.color = l.color
                c.drawPath(path, paint)
            }
            bmp
        }
    }
}
