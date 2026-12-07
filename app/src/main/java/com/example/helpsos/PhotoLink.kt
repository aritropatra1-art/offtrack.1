package com.example.helpsos

import android.content.Context
import android.util.Base64
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom

/**
 * Uploads a captured photo to this phone's private "room" on the OffTrack backend
 * (BuildConfig.FUNCTION_URL) and returns a short, expiring link + room/token the trusted
 * contact can open in the protected viewer. The raw image never travels by SMS, and the
 * server deletes it after the link expires.
 *
 * Each phone generates its own deviceId + secret key once, kept on THIS phone only.
 */
object PhotoLink {
    private fun prefs(c: Context) = c.getSharedPreferences("photolink", 0)

    fun configured() = BuildConfig.FUNCTION_URL.isNotBlank()

    fun deviceId(c: Context): String {
        prefs(c).getString("id", null)?.let { return it }
        val id = "d" + token(9)
        prefs(c).edit().putString("id", id).apply()
        return id
    }

    private fun deviceKey(c: Context): String {
        prefs(c).getString("key", null)?.let { return it }
        val k = token(32)
        prefs(c).edit().putString("key", k).apply()
        return k
    }

    private fun token(bytes: Int): String {
        val b = ByteArray(bytes).also { SecureRandom().nextBytes(it) }
        return Base64.encodeToString(b, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    }

    data class Link(val room: String, val token: String, val url: String)

    /** POST the JPEG; returns the room/token/link, or null on any failure. */
    fun upload(c: Context, jpg: ByteArray): Link? {
        if (!configured()) return null
        return try {
            val base = BuildConfig.FUNCTION_URL.trimEnd('/')
            val cx = URL("$base/uploadPhoto").openConnection() as HttpURLConnection
            cx.requestMethod = "POST"
            cx.doOutput = true
            cx.connectTimeout = 8000
            cx.readTimeout = 20000
            cx.setRequestProperty("Content-Type", "image/jpeg")
            cx.setRequestProperty("x-device-id", deviceId(c))
            cx.setRequestProperty("x-device-key", deviceKey(c))
            cx.outputStream.use { it.write(jpg) }
            val code = cx.responseCode
            if (code !in 200..299) { cx.disconnect(); Status.log(c, "Photo upload HTTP $code"); return null }
            val body = cx.inputStream.bufferedReader().use { it.readText() }
            cx.disconnect()
            val j = JSONObject(body)
            Link(j.optString("room"), j.optString("token"), j.optString("url")).takeIf { it.room.isNotBlank() }
        } catch (e: Exception) {
            Status.log(c, "Photo link upload failed: ${e.javaClass.simpleName}")
            null
        }
    }
}
