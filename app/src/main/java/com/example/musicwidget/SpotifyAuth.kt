package com.example.musicwidget

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Spotify login using the Authorization Code flow with PKCE. There is no client secret, so
 * nothing sensitive lives in the app. The tokens are kept in this app's private storage.
 *
 * One-off setup: create an app at https://developer.spotify.com/dashboard, add the redirect
 * URI below to it, tick "Web API", then paste its Client ID into this app's main screen.
 * The Client ID is kept on the phone, not in the code.
 */
object SpotifyAuth {

    const val REDIRECT_URI = "com.example.musicwidget://callback"

    // The generic /me/library endpoints accept albums, artists, playlists etc., so they may want
    // the follow and playlist scopes as well as the library ones. Asking for all of them is harmless.
    private const val SCOPES =
        "user-read-playback-state user-modify-playback-state user-library-read user-library-modify " +
            "user-follow-read user-follow-modify playlist-read-private playlist-modify-public"
    private const val AUTH_URL = "https://accounts.spotify.com/authorize"
    private const val TOKEN_URL = "https://accounts.spotify.com/api/token"
    private const val PREFS = "mw_spotify_auth"
    private const val CONFIG_PREFS = "mw_spotify_config"   // separate, so signing out doesn't erase the Client ID

    private val lock = Mutex()

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
    private fun b64(b: ByteArray) = Base64.encodeToString(b, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)

    fun clientId(c: Context): String = c.getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE).getString("client_id", "") ?: ""
    fun setClientId(c: Context, id: String) =
        c.getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE).edit().putString("client_id", id.trim()).apply()
    fun isConfigured(c: Context) = clientId(c).isNotBlank()
    // Tokens from an older version of the app (different scopes) count as signed out, so you get
    // asked to connect again and the new permissions are granted.
    fun isSignedIn(c: Context) =
        prefs(c).let { it.getString("refresh", null) != null && it.getString("scopes", null) == SCOPES }

    fun signOut(c: Context) = prefs(c).edit().clear().apply()

    /** Opens Spotify's login page in the browser. The result comes back to MainActivity. */
    fun beginLogin(activity: Activity) {
        val rnd = SecureRandom()
        val verifier = b64(ByteArray(48).also { rnd.nextBytes(it) })
        val challenge = b64(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))
        val state = b64(ByteArray(16).also { rnd.nextBytes(it) })
        prefs(activity).edit().putString("verifier", verifier).putString("state", state).apply()

        val uri = Uri.parse(AUTH_URL).buildUpon()
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("client_id", clientId(activity))
            .appendQueryParameter("scope", SCOPES)
            .appendQueryParameter("redirect_uri", REDIRECT_URI)
            .appendQueryParameter("code_challenge_method", "S256")
            .appendQueryParameter("code_challenge", challenge)
            .appendQueryParameter("state", state)
            .build()
        activity.startActivity(Intent(Intent.ACTION_VIEW, uri))
    }

    /** Called with the redirect Uri (com.example.musicwidget://callback?code=...). */
    suspend fun finishLogin(c: Context, data: Uri): Boolean {
        val p = prefs(c)
        val verifier = p.getString("verifier", null)
        val expected = p.getString("state", null)
        p.edit().remove("verifier").remove("state").apply()

        val code = data.getQueryParameter("code") ?: return false
        if (verifier == null || data.getQueryParameter("state") != expected) return false

        val r = withContext(Dispatchers.IO) {
            Http.request(
                "POST", TOKEN_URL,
                form = "grant_type=authorization_code&code=${enc(code)}&redirect_uri=${enc(REDIRECT_URI)}" +
                    "&client_id=${enc(clientId(c))}&code_verifier=${enc(verifier)}"
            )
        }
        if (r.code != 200) return false
        save(c, JSONObject(r.body), null)
        return true
    }

    /** A valid access token, refreshing it first if it is about to expire. Null = not signed in. */
    suspend fun accessToken(c: Context, forceRefresh: Boolean = false): String? = lock.withLock {
        val p = prefs(c)
        val token = p.getString("access", null)
        if (!forceRefresh && token != null && System.currentTimeMillis() < p.getLong("expires", 0) - 60_000) {
            return@withLock token
        }
        val refresh = p.getString("refresh", null) ?: return@withLock null
        val r = withContext(Dispatchers.IO) {
            Http.request(
                "POST", TOKEN_URL,
                form = "grant_type=refresh_token&refresh_token=${enc(refresh)}&client_id=${enc(clientId(c))}"
            )
        }
        when {
            r.code == 200 -> JSONObject(r.body).also { save(c, it, refresh) }.getString("access_token")
            r.code == 400 || r.code == 401 -> { signOut(c); null }   // refresh token revoked
            else -> null                                              // offline etc: try again later
        }
    }

    private fun save(c: Context, j: JSONObject, oldRefresh: String?) {
        val refresh = j.optString("refresh_token").ifBlank { oldRefresh ?: "" }
        val e = prefs(c).edit()
        if (oldRefresh == null) e.putString("scopes", SCOPES)   // a fresh login, not a refresh
        e.putString("access", j.getString("access_token"))
            .putLong("expires", System.currentTimeMillis() + j.optLong("expires_in", 3600) * 1000)
            .putString("refresh", refresh)
            .apply()
    }
}
