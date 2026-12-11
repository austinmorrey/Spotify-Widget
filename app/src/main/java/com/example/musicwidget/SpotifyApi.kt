package com.example.musicwidget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.core.graphics.scale
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** What GET /me/player tells us. */
class PlayerState(
    val trackUri: String,
    val title: String,
    val artist: String,
    val artUrl: String?,
    val isPlaying: Boolean,
    val durationMs: Long,
    val progressMs: Long,
    val deviceName: String,
    val shuffle: Boolean,
    val smartShuffle: Boolean,
)

sealed interface PlayerResult {
    class Active(val state: PlayerState) : PlayerResult
    data object Idle : PlayerResult                                  // 204: nothing is playing anywhere
    class Failure(val code: Int, val retryAfterSec: Int) : PlayerResult
}

object SpotifyApi {

    private const val BASE = "https://api.spotify.com/v1"

    fun ok(code: Int) = code in 200..299

    suspend fun player(c: Context): PlayerResult {
        val r = call(c, "GET", "/me/player?additional_types=episode")
        return when {
            r.code == 204 || (r.code == 200 && r.body.isBlank()) -> PlayerResult.Idle
            r.code == 200 -> try {
                PlayerResult.Active(parse(r.body))
            } catch (e: Exception) {
                Log.e("MW", "couldn't read player response: ${r.body.take(300)}", e)
                PlayerResult.Failure(-2, 0)
            }
            else -> PlayerResult.Failure(r.code, r.retryAfterSec)
        }
    }

    // Each of these returns the HTTP status code. 2xx = worked.
    suspend fun play(c: Context) = call(c, "PUT", "/me/player/play").code
    suspend fun pause(c: Context) = call(c, "PUT", "/me/player/pause").code
    suspend fun next(c: Context) = call(c, "POST", "/me/player/next").code
    suspend fun previous(c: Context) = call(c, "POST", "/me/player/previous").code
    suspend fun seek(c: Context, positionMs: Long) = call(c, "PUT", "/me/player/seek?position_ms=$positionMs").code
    suspend fun setShuffle(c: Context, on: Boolean) = call(c, "PUT", "/me/player/shuffle?state=$on").code

    // Since the February 2026 changes, saving uses the generic /me/library endpoints and URIs.
    suspend fun save(c: Context, uri: String) = call(c, "PUT", "/me/library?uris=${Uri.encode(uri)}").code
    suspend fun unsave(c: Context, uri: String) = call(c, "DELETE", "/me/library?uris=${Uri.encode(uri)}").code

    /** True/false, or null if we couldn't find out right now (so the caller can try again). */
    suspend fun isSaved(c: Context, uri: String): Boolean? {
        val r = call(c, "GET", "/me/library/contains?uris=${Uri.encode(uri)}")
        if (r.code != 200) Log.w("MW", "library/contains failed: ${r.code} ${r.body.take(200)}")
        return when {
            r.code == 200 -> runCatching { JSONArray(r.body).optBoolean(0, false) }.getOrNull()
            r.code == -1 || r.code == 429 || r.code >= 500 -> null
            else -> false        // e.g. local files can't be saved
        }
    }

    suspend fun fetchArt(url: String): Bitmap? = withContext(Dispatchers.IO) {
        val bytes = Http.bytes(url) ?: return@withContext null
        val src = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return@withContext null
        if (src.width > 640) src.scale(640, (src.height * 640f / src.width).toInt()) else src
    }

    // ---------------------------------------------------------------------------------------

    private suspend fun call(c: Context, method: String, path: String): HttpResult {
        var token = SpotifyAuth.accessToken(c) ?: return HttpResult(401, "", 0)
        var r = withContext(Dispatchers.IO) { Http.request(method, BASE + path, mapOf("Authorization" to "Bearer $token")) }
        if (r.code == 401) {   // token rejected: force one refresh and retry once
            token = SpotifyAuth.accessToken(c, forceRefresh = true) ?: return r
            r = withContext(Dispatchers.IO) { Http.request(method, BASE + path, mapOf("Authorization" to "Bearer $token")) }
        }
        return r
    }

    // org.json turns JSON null into the string "null", so go through this instead of optString.
    private fun JSONObject.str(key: String) = if (isNull(key)) "" else optString(key)

    private fun parse(body: String): PlayerState {
        val j = JSONObject(body)
        val item = j.optJSONObject("item")
        val isEpisode = item?.str("type") == "episode"

        var title = if (j.str("currently_playing_type") == "ad") "Advertisement" else "Unknown"
        var artist = ""
        var images: JSONArray? = null
        if (item != null) {
            title = item.str("name").ifBlank { "Unknown" }
            if (isEpisode) {
                artist = item.optJSONObject("show")?.str("name").orEmpty()
                images = item.optJSONArray("images")
            } else {
                val names = item.optJSONArray("artists")
                artist = (0 until (names?.length() ?: 0)).joinToString(", ") { names!!.getJSONObject(it).str("name") }
                images = item.optJSONObject("album")?.optJSONArray("images")
            }
        }
        // Spotify lists images largest first.
        val artUrl = images?.takeIf { it.length() > 0 }?.getJSONObject(0)?.str("url")?.ifBlank { null }

        return PlayerState(
            trackUri = item?.str("uri").orEmpty(),
            title = title,
            artist = artist,
            artUrl = artUrl,
            isPlaying = j.optBoolean("is_playing", false),
            durationMs = item?.optLong("duration_ms") ?: 0L,
            progressMs = if (j.isNull("progress_ms")) 0L else j.optLong("progress_ms"),
            deviceName = j.optJSONObject("device")?.str("name").orEmpty().ifBlank { "Spotify" },
            shuffle = j.optBoolean("shuffle_state", false),
            // Not in Spotify's documentation. We read it if it's there and treat it as off if not.
            smartShuffle = j.optBoolean("smart_shuffle", false),
        )
    }
}
