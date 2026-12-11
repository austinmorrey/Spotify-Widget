package com.example.musicwidget

import android.util.Log
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

class HttpResult(val code: Int, val body: String, val retryAfterSec: Int)

/** Tiny blocking HTTP helper. Always call it from Dispatchers.IO. code == -1 means "no network". */
object Http {

    fun request(
        method: String,
        url: String,
        headers: Map<String, String> = emptyMap(),
        form: String? = null,
    ): HttpResult {
        val conn = URL(url).openConnection() as HttpURLConnection
        return try {
            conn.requestMethod = method
            conn.connectTimeout = 8_000
            conn.readTimeout = 8_000
            headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
            if (method == "PUT" || method == "POST") {
                // Spotify's PUT/POST player endpoints want a Content-Length even with no body.
                val bytes = (form ?: "").toByteArray()
                if (form != null) conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                conn.doOutput = true
                conn.setFixedLengthStreamingMode(bytes.size)
                conn.outputStream.use { it.write(bytes) }
            }
            val code = conn.responseCode
            val stream = if (code >= 400) conn.errorStream else conn.inputStream
            val body = stream?.bufferedReader()?.use { it.readText() } ?: ""
            HttpResult(code, body, conn.getHeaderField("Retry-After")?.toIntOrNull() ?: 0)
        } catch (e: IOException) {
            Log.w("MW", "$method failed: ${e.message}")
            HttpResult(-1, "", 0)
        } finally {
            conn.disconnect()
        }
    }

    fun bytes(url: String): ByteArray? = try {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 8_000
        conn.readTimeout = 8_000
        try {
            if (conn.responseCode in 200..299) conn.inputStream.use { it.readBytes() } else null
        } finally {
            conn.disconnect()
        }
    } catch (e: IOException) {
        Log.w("MW", "download failed: ${e.message}")
        null
    }
}
