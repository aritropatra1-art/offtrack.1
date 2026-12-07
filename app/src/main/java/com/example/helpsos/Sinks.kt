package com.example.helpsos

import android.content.Context
import android.location.Location
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

/**
 * A "connector": one way of delivering the phone's location.
 * To add another (Telegram, your own server, ...), implement this
 * interface and return it from [Sinks.pick].
 */
interface LocationSink {
    fun send(ctx: Context, l: Location, replyTo: String)
}

/** Is there internet right now? */
fun isOnline(ctx: Context): Boolean {
    val cm = ctx.getSystemService(ConnectivityManager::class.java)
    return cm.getNetworkCapabilities(cm.activeNetwork)
        ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
}

fun dbConfigured() = Config.DB_URL.isNotEmpty() && Config.DB_KEY.isNotEmpty()

/** Online connector: appends a point to Firebase so the viewer shows a live, moving trail. */
object FirebaseSink : LocationSink {
    private var lastDb = 0L
    override fun send(ctx: Context, l: Location, replyTo: String) {
        val now = System.currentTimeMillis()
        if (now - lastDb < Config.DB_EVERY_MS - 500) return
        lastDb = now
        Thread {
            try {
                // latest = the current dot; trail/<time> = the breadcrumb path
                val payload = """{"lat":${l.latitude},"lon":${l.longitude},"acc":${l.accuracy},"spd":${l.speed},"t":$now}"""
                for (path in listOf("loc/${Config.DB_KEY}/latest", "loc/${Config.DB_KEY}/trail/$now")) {
                    val cx = java.net.URL("${Config.DB_URL}/$path.json")
                        .openConnection() as java.net.HttpURLConnection
                    cx.requestMethod = "PUT"; cx.doOutput = true; cx.connectTimeout = 5000
                    cx.outputStream.use { it.write(payload.toByteArray()) }
                    cx.responseCode; cx.disconnect()
                }
            } catch (_: Exception) {}
        }.start()
    }
}

/** Offline connector: SMS back to the sender, throttled to stay under Android's SMS limit. */
object SmsSink : LocationSink {
    private var last = 0L
    @Volatile var announce = true   // true = next fix is sent to every trusted number
    override fun send(ctx: Context, l: Location, replyTo: String) {
        val now = System.currentTimeMillis()
        if (now - last < Config.SMS_EVERY_MS - 500) return
        last = now
        val txt = "offtrack location: https://maps.google.com/?q=${l.latitude},${l.longitude} (+-${l.accuracy.toInt()}m)\n${l.latitude},${l.longitude}"
        val targets = if (announce) { announce = false; (Trusted.all(ctx) + replyTo).distinctBy { Trusted.key(it) } }
                      else listOf(replyTo)
        for (t in targets) smsReply(ctx, t, txt)
    }
}

/**
 * Sends each fix to both channels at once:
 *  - internet (live map) whenever there is internet and the database is set up
 *  - SMS as the always-works fallback (skipped in live-only mode to save the owner money)
 */
class DualSink(private val liveOnly: Boolean) : LocationSink {
    override fun send(ctx: Context, l: Location, replyTo: String) {
        val online = dbConfigured() && isOnline(ctx)
        if (online) FirebaseSink.send(ctx, l, replyTo)
        // In live-only mode (help-tracklive) we only text if the internet is down, so you still get fixes.
        if (!liveOnly || !online) SmsSink.send(ctx, l, replyTo)
    }
}

object Sinks {
    /** liveOnly = started by help-tracklive (prefer internet, text only when offline). */
    fun pick(ctx: Context, liveOnly: Boolean = false): LocationSink = DualSink(liveOnly)
}
