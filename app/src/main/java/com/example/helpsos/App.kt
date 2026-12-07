package com.example.helpsos

import android.Manifest
import android.app.*
import android.app.admin.*
import android.content.*
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.Uri
import android.os.*
import android.provider.ContactsContract
import android.provider.Settings
import android.telecom.TelecomManager
import android.telephony.SmsManager
import android.telephony.TelephonyManager
import android.text.InputType
import android.util.Base64
import android.util.TypedValue
import android.provider.Telephony
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.*
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.google.android.gms.location.*

object Config {
    // Values come from secrets.properties (never committed). See README.
    val TRUSTED: Set<String> = BuildConfig.TRUSTED.split(",").map { it.trim() }.filter { it.isNotEmpty() }.toSet()
    val PIN: String = BuildConfig.PIN
    val LOCK_PASSWORD: String = BuildConfig.LOCK_PASSWORD
    val DB_URL: String = BuildConfig.DB_URL.trimEnd('/')
    val DB_KEY: String = BuildConfig.DB_KEY
    const val SMS_EVERY_MS = 5_000L         // SMS rate (offline fallback)
    const val DB_EVERY_MS = 3_000L          // internet live-map rate (when online)
    const val CALL_SECONDS = 30             // how long each alert call rings before the next number
}

/** The full list of commands. All use the same code: "<command> <your PIN>". */
val COMMANDS = setOf(
    "help-locate", "help-locatefast", "help-tracklive", "help-lock", "help-ring",
    "help-flash", "help-call", "help-status", "help-nearby", "help-cam", "help-stop", "help-unlock",
    "help-delete", "help-hideapp", "help-unhideapp", "help-reset"
)

class AdminReceiver : DeviceAdminReceiver()

fun dpm(c: Context) = c.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
fun admin(c: Context) = ComponentName(c, AdminReceiver::class.java)

/** Small on-device log so you can see WHY a text was or wasn't acted on (PIN is never logged). */
object Status {
    fun log(c: Context, m: String) {
        val p = c.getSharedPreferences("log", 0)
        val old = p.getString("l", "")!!.lines().filter { it.isNotBlank() }.takeLast(7)
        val t = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date())
        p.edit().putString("l", (old + "$t $m").joinToString("\n")).apply()
    }
    fun read(c: Context) = c.getSharedPreferences("log", 0).getString("l", "")!!.ifBlank { "(no texts seen yet)" }
}

/** Numbers allowed to send commands: built-in (secrets.properties) + ones added in the app. */
object Trusted {
    private fun prefs(c: Context) = c.getSharedPreferences("trusted", 0)
    private fun digits(n: String) = n.filter { it.isDigit() }
    fun added(c: Context): Set<String> = prefs(c).getStringSet("n", emptySet())!!.toSet()
    fun all(c: Context): Set<String> = Config.TRUSTED + added(c)
    fun add(c: Context, raw: String): Boolean {
        val n = raw.filter { it.isDigit() || it == '+' }
        if (digits(n).length < 7) return false
        prefs(c).edit().putStringSet("n", added(c) + n).apply()
        return true
    }
    fun remove(c: Context, n: String) { prefs(c).edit().putStringSet("n", added(c) - n).apply() }
    fun key(n: String) = digits(n).takeLast(10)
    fun matches(c: Context, from: String): Boolean {
        val f = digits(from)
        return f.length >= 7 && all(c).any { f.takeLast(10) == digits(it).takeLast(10) }
    }
}

/** Your own PIN and lock password, saved on this phone only (never in git). Fall back to build placeholders. */
object Secrets {
    private fun prefs(c: Context) = c.getSharedPreferences("secrets", 0)
    fun pin(c: Context): String = prefs(c).getString("pin", null) ?: Config.PIN
    fun lockPw(c: Context): String = prefs(c).getString("lock", null) ?: Config.LOCK_PASSWORD
    fun imei(c: Context): String = prefs(c).getString("imei", "")!!
    fun setImei(c: Context, v: String): Boolean {
        if (v.length !in 14..17 || !v.all { it.isDigit() }) return false
        prefs(c).edit().putString("imei", v).apply(); return true
    }
    // Email (Gmail SMTP) for mailing captured photos.
    fun emailFrom(c: Context) = prefs(c).getString("emfrom", "") ?: ""
    fun emailPw(c: Context) = prefs(c).getString("empw", "") ?: ""
    fun emailTo(c: Context) = prefs(c).getString("emto", "") ?: ""
    fun setEmail(c: Context, from: String, pw: String, to: String) {
        prefs(c).edit().putString("emfrom", from.trim()).putString("empw", pw.trim()).putString("emto", to.trim()).apply()
    }
    // Custom number shown on the lock screen for a finder to call (defaults to the first trusted number).
    fun callContact(c: Context): String = prefs(c).getString("callc", null) ?: ""
    fun setCallContact(c: Context, v: String): Boolean {
        val t = v.trim()
        if (t.isNotEmpty() && t.filter { it.isDigit() }.length < 7) return false
        prefs(c).edit().putString("callc", t).apply(); return true
    }
    fun pinIsCustom(c: Context) = prefs(c).contains("pin")
    fun lockIsCustom(c: Context) = prefs(c).contains("lock")
    fun setPin(c: Context, v: String): Boolean {
        if (v.length !in 4..12 || !v.all { it.isDigit() }) return false
        prefs(c).edit().putString("pin", v).apply(); return true
    }
    fun setLock(c: Context, v: String): Boolean {
        if (v.length !in 4..16 || !v.all { it.isDigit() }) return false
        prefs(c).edit().putString("lock", v).apply(); return true
    }
    // Opening the offtrack app itself can require this password (separate from the command code).
    fun appPw(c: Context): String? = prefs(c).getString("apppw", null)
    fun appLockOn(c: Context) = prefs(c).contains("apppw")
    fun setAppPw(c: Context, v: String): Boolean {
        if (v.length !in 4..16 || !v.all { it.isDigit() }) return false
        prefs(c).edit().putString("apppw", v).apply(); return true
    }
    fun clearAppPw(c: Context) { prefs(c).edit().remove("apppw").apply() }
}

/** Which functions are switched on. All default to ON; change them in the app. */
object Features {
    private fun p(c: Context) = c.getSharedPreferences("features", 0)
    fun get(c: Context, k: String) = p(c).getBoolean(k, true)
    fun set(c: Context, k: String, v: Boolean) { p(c).edit().putBoolean(k, v).apply() }
}

/** Options for help-reset. Stored on the phone. */
object ResetOpts {
    private fun p(c: Context) = c.getSharedPreferences("reset", 0)
    fun enabled(c: Context) = p(c).getBoolean("on", true)
    fun sd(c: Context) = p(c).getBoolean("sd", false)
    fun esim(c: Context) = p(c).getBoolean("esim", false)
    fun set(c: Context, key: String, v: Boolean) { p(c).edit().putBoolean(key, v).apply() }
    fun flags(c: Context): Int {
        var f = 0
        if (sd(c)) f = f or DevicePolicyManager.WIPE_EXTERNAL_STORAGE
        if (esim(c) && Build.VERSION.SDK_INT >= 28) f = f or DevicePolicyManager.WIPE_EUICC
        return f
    }
}

fun smsReply(c: Context, to: String, msg: String) {
    try {
        val sm = c.getSystemService(SmsManager::class.java) ?: SmsManager.getDefault()
        sm.sendMultipartTextMessage(to, null, sm.divideMessage(msg), null, null)
    } catch (_: Exception) {}
}

object AlertOpts {
    private fun p(c: Context) = c.getSharedPreferences("alerts", 0)
    fun calls(c: Context) = p(c).getBoolean("calls", true)
    fun texts(c: Context) = p(c).getBoolean("texts", true)
    fun set(c: Context, k: String, v: Boolean) { p(c).edit().putBoolean(k, v).apply() }
}

/** IMEI you saved in the app; otherwise tries to read it (only works as device owner on Android 10+). */
fun deviceImei(c: Context): String {
    val saved = Secrets.imei(c)
    if (saved.isNotBlank()) return saved
    return try {
        if (c.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED)
            c.getSystemService(TelephonyManager::class.java).imei ?: "not available"
        else "not available"
    } catch (e: Exception) { "not available" }
}

/** On help-locate: text every trusted number, then ring them one by one. */
object Alerts {
    private val h = Handler(Looper.getMainLooper())

    fun textAll(c: Context, from: String) {
        if (!AlertOpts.texts(c)) return
        val msg = "LOST PHONE - please help. Phone: ${Build.MANUFACTURER} ${Build.MODEL}. IMEI: ${deviceImei(c)}. Its location will be texted to you."
        for (n in (Trusted.all(c) + from).distinctBy { Trusted.key(it) }) smsReply(c, n, msg)
        Status.log(c, "Alert texts sent")
    }

    fun callAll(c: Context, sender: String, done: () -> Unit = {}) {
        if (!AlertOpts.calls(c) || c.checkSelfPermission(Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
            Status.log(c, "Alert calls skipped (switched off or no call permission)"); done(); return
        }
        val list = Trusted.all(c).filter { Trusted.key(it) != Trusted.key(sender) }.distinctBy { Trusted.key(it) }
        step(c, list, 0, done)
    }

    private fun step(c: Context, list: List<String>, i: Int, done: () -> Unit) {
        if (i >= list.size) { done(); return }
        val tm = c.getSystemService(TelecomManager::class.java)
        try {
            tm.placeCall(Uri.fromParts("tel", list[i], null), Bundle())
            Status.log(c, "Calling ${list[i]}")
        } catch (e: Exception) { Status.log(c, "Call failed: ${e.javaClass.simpleName}") }
        h.postDelayed({
            try {
                if (Build.VERSION.SDK_INT >= 28 &&
                    c.checkSelfPermission(Manifest.permission.ANSWER_PHONE_CALLS) == PackageManager.PERMISSION_GRANTED) tm.endCall()
            } catch (_: Exception) {}
            h.postDelayed({ step(c, list, i + 1, done) }, 3000)
        }, Config.CALL_SECONDS * 1000L)
    }
}

fun locationOn(c: Context): Boolean {
    val lm = c.getSystemService(LocationManager::class.java)
    return if (Build.VERSION.SDK_INT >= 28) lm.isLocationEnabled
    else Settings.Secure.getInt(c.contentResolver, Settings.Secure.LOCATION_MODE, 0) != 0
}

/** Can the app switch location on without the user? Needs device owner (Android 11+) OR the adb-granted WRITE_SECURE_SETTINGS. */
fun canAutoEnableLocation(c: Context): Boolean =
    (Build.VERSION.SDK_INT >= 30 && dpm(c).isDeviceOwnerApp(c.packageName)) ||
        c.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

/** Turns location on if it is off. Android does not allow this for normal apps, hence the two special routes. */
fun enableLocation(c: Context) {
    if (locationOn(c)) return
    try {
        if (Build.VERSION.SDK_INT >= 30 && dpm(c).isDeviceOwnerApp(c.packageName)) {
            dpm(c).setLocationEnabled(admin(c), true)
        } else if (c.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED) {
            Settings.Secure.putInt(c.contentResolver, Settings.Secure.LOCATION_MODE, Settings.Secure.LOCATION_MODE_HIGH_ACCURACY)
        }
    } catch (e: Exception) { Status.log(c, "Could not enable location: ${e.javaClass.simpleName}") }
    Status.log(c, if (locationOn(c)) "Location turned on" else "Location is still OFF (see setup: auto-enable)")
}

fun lockDevice(c: Context) {
    val d = dpm(c)
    if (!d.isAdminActive(admin(c))) { Status.log(c, "Lock skipped: device admin is not enabled"); return }
    if (Features.get(c, "net") && d.isDeviceOwnerApp(c.packageName)) {
        val a = admin(c)
        // Device owner is exempt from the Android 10+ Wi-Fi toggle ban
        try { (c.applicationContext.getSystemService(Context.WIFI_SERVICE) as android.net.wifi.WifiManager).isWifiEnabled = true } catch (_: Exception) {}
        try { @Suppress("DEPRECATION") android.bluetooth.BluetoothAdapter.getDefaultAdapter()?.enable() } catch (_: Exception) {}
        // Stop the thief from cutting the network, location or bluetooth
        for (r in listOf(UserManager.DISALLOW_AIRPLANE_MODE, UserManager.DISALLOW_CONFIG_WIFI,
                         UserManager.DISALLOW_CONFIG_MOBILE_NETWORKS, UserManager.DISALLOW_CONFIG_LOCATION,
                         UserManager.DISALLOW_CONFIG_BLUETOOTH, UserManager.DISALLOW_SAFE_BOOT)) {
            try { d.addUserRestriction(a, r) } catch (_: Exception) {}
        }
    }
    // Setting a new password needs the reset token (set in MainActivity) and
    // only works on Android 8+ when the app is device/profile owner.
    if (Features.get(c, "password")) {
        try {
            val token = c.getSharedPreferences("p", 0).getString("tok", null)?.let { Base64.decode(it, Base64.NO_WRAP) }
            if (token != null) d.resetPasswordWithToken(admin(c), Secrets.lockPw(c), token, 0)
        } catch (_: Exception) {}
    }
    if (Features.get(c, "lock")) d.lockNow()
}

/** Lift the network / airplane / location / bluetooth lockdown (device owner only). Called on help-stop and owner unlock, so the owner is never left locked out of their own toggles. */
fun clearNetworkLock(c: Context) {
    val d = dpm(c)
    if (!d.isDeviceOwnerApp(c.packageName)) return
    val a = admin(c)
    for (r in listOf(UserManager.DISALLOW_AIRPLANE_MODE, UserManager.DISALLOW_CONFIG_WIFI,
                     UserManager.DISALLOW_CONFIG_MOBILE_NETWORKS, UserManager.DISALLOW_CONFIG_LOCATION,
                     UserManager.DISALLOW_CONFIG_BLUETOOTH, UserManager.DISALLOW_SAFE_BOOT)) {
        try { d.clearUserRestriction(a, r) } catch (_: Exception) {}
    }
    Status.log(c, "Network lock lifted")
}

/** Location rate for help-locate: slows down as the battery drops (see README). help-locatefast ignores battery. */
object AdaptiveRate {
    fun intervalMs(c: Context, fast: Boolean): Long {
        if (fast) return 30_000L
        val b = try { c.getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) } catch (_: Exception) { 100 }
        return when {
            b <= 5 -> 300_000L
            b <= 10 -> 180_000L
            b <= 15 -> 120_000L
            b <= 20 -> 60_000L
            else -> 30_000L
        }
    }
}

fun runCommand(c: Context, cmd: String, from: String) {
    try {
        OffTrackNLS.hideAll(c)   // a trigger fired: clear notifications so no trace shows
        when (cmd) {
            "help-locate", "help-locatefast", "help-tracklive" -> {
                if (Features.get(c, "locon")) enableLocation(c)
                lockDevice(c)
                Guard.activate(c, from)     // full-screen guard: blocks quick settings / airplane mode / power menu
                try {
                    ContextCompat.startForegroundService(c,
                        Intent(c, TrackerService::class.java).putExtra("to", from)
                            .putExtra("fast", cmd == "help-locatefast")
                            .putExtra("live", cmd == "help-tracklive"))
                } catch (e: Exception) { Status.log(c, "Tracking failed to start: ${e.javaClass.simpleName}") }
                Alerts.textAll(c, from)
                if (cmd == "help-tracklive")
                    smsReply(c, from, "Live tracking on. Open the viewer page to watch it move" + if (!dbConfigured()) " (DB not set up yet - add DB_URL/DB_KEY)." else ".")
                Status.log(c, "$cmd done (admin=${dpm(c).isAdminActive(admin(c))})")
            }
            "help-lock" -> {
                lockDevice(c)
                Guard.activate(c, from)
                smsReply(c, from, "Phone locked.")
                Status.log(c, "help-lock done")
            }
            "help-ring" -> { Ringer.start(c, from); Status.log(c, "help-ring started") }
            "help-flash" -> { Flashlight.on(c, from); Status.log(c, "help-flash on") }
            "help-call" -> { CallBack.call(c, from); Status.log(c, "help-call") }
            "help-status" -> StatusReport.sendTo(c, from)
            "help-nearby" -> NearbyScan.run(c, from)
            "help-cam" -> CameraCapture.run(c, from)
            "help-delete" -> Wipe.run(c, from)
            "help-hideapp" -> AppVisibility.hide(c, from)
            "help-unhideapp" -> AppVisibility.show(c, from)
            "help-unlock" -> {
                Guard.release(c, "help-unlock SMS")
                smsReply(c, from, "offtrack guard removed.")
            }
            "help-stop" -> {
                Ringer.stop(c)
                Flashlight.off(c)
                CallBack.endCall(c)
                c.stopService(Intent(c, TrackerService::class.java))
                clearNetworkLock(c)   // let the owner change Wi-Fi/airplane/BT again
                smsReply(c, from, "Stopped tracking / ringing / flashlight / call. Network lock lifted.")
                Status.log(c, "help-stop done")
            }
            "help-reset" -> when {
                !ResetOpts.enabled(c) -> {
                    Status.log(c, "help-reset ignored: remote reset is turned off in the app")
                    smsReply(c, from, "Remote reset is turned off on this phone.")
                }
                !dpm(c).isAdminActive(admin(c)) -> {
                    Status.log(c, "help-reset failed: device admin not enabled")
                    smsReply(c, from, "Reset failed: device admin is not enabled on this phone.")
                }
                // Android 11+ only lets a DEVICE OWNER factory-reset. A plain device admin throws
                // "IllegalStateException: User 0 ... cannot be removed". Catch that up front with a clear message.
                Build.VERSION.SDK_INT >= 30 && !dpm(c).isDeviceOwnerApp(c.packageName) -> {
                    Status.log(c, "help-reset blocked: not Device Owner (Android 11+ needs it)")
                    smsReply(c, from, "Reset needs Device Owner, which isn't set on this phone. On Android 11+ a plain device admin can't factory-reset. Run the one-time adb 'set-device-owner' command (see README), then try again.")
                }
                else -> {
                    smsReply(c, from, "Factory reset starting...")
                    Thread.sleep(1500)   // let the confirmation SMS leave first
                    try {
                        dpm(c).wipeData(ResetOpts.flags(c))
                    } catch (e: Exception) {
                        // Optional flags (eSIM/SD) can need device owner; retry a plain wipe.
                        try { dpm(c).wipeData(0) }
                        catch (e2: Exception) {
                            Status.log(c, "help-reset failed: ${e2.javaClass.simpleName} ${e2.message}")
                            smsReply(c, from, "Reset FAILED. This Android version only lets a 'device owner' factory-reset, not a device admin. It needs the one-time PC (adb) setup. (${e2.javaClass.simpleName})")
                        }
                    }
                }
            }
        }
    } catch (e: Exception) { Status.log(c, "Error: ${e.javaClass.simpleName} ${e.message}") }
}

class SmsTriggerReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        val m = Telephony.Sms.Intents.getMessagesFromIntent(i)
        val from = m.firstOrNull()?.originatingAddress ?: return
        val body = m.joinToString("") { it.messageBody }.trim().lowercase()
        if (!Trusted.matches(c, from)) {
            Status.log(c, "SMS from $from ignored: not in trusted list (${Trusted.all(c).size} saved)"); return
        }
        if (!Secrets.pinIsCustom(c)) {
            Status.log(c, "SMS ignored: set your own command PIN in the app first"); return
        }
        val parts = body.split(Regex("\\s+"))
        if (parts.size != 2 || parts[1] != Secrets.pin(c) || parts[0] !in COMMANDS) {
            Status.log(c, "SMS from $from ignored: wrong command or PIN"); return
        }
        runCommand(c, parts[0], from)
    }
}

/**
 * After a reboot/restart, if the phone is still in the lost state, resume location tracking.
 * (The guard itself is direct-boot aware and returns on its own; this brings tracking back too,
 * so a thief restarting the phone doesn't shake off the lost-phone response.)
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.action != Intent.ACTION_BOOT_COMPLETED) return
        if (!Guard.active(c)) return
        val to = Guard.alertTo(c).ifBlank { Trusted.all(c).firstOrNull() ?: "" }
        if (to.isBlank()) return
        try {
            ContextCompat.startForegroundService(c, Intent(c, TrackerService::class.java).putExtra("to", to))
            Status.log(c, "Boot: resumed tracking after restart")
        } catch (e: Exception) { Guard.safeLog(c, "Boot resume failed: ${e.javaClass.simpleName}") }
    }
}

class TrackerService : Service() {
    private lateinit var client: FusedLocationProviderClient
    private var cb: LocationCallback? = null

    override fun onBind(i: Intent?) = null

    override fun onStartCommand(i: Intent?, f: Int, id: Int): Int {
        val sp = getSharedPreferences("p", 0)
        // A restart by the system has no intent: resume sending to the saved number
        val to = i?.getStringExtra("to")?.also { sp.edit().putString("to", it).apply() }
            ?: sp.getString("to", null)
            ?: run { stopSelf(); return START_NOT_STICKY }
        val fast = i?.getBooleanExtra("fast", false)?.also { sp.edit().putBoolean("fast", it).apply() }
            ?: sp.getBoolean("fast", false)
        val live = i?.getBooleanExtra("live", false)?.also { sp.edit().putBoolean("live", it).apply() }
            ?: sp.getBoolean("live", false)
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("t", "Tracking", NotificationManager.IMPORTANCE_LOW))
        try {
            startForeground(1, NotificationCompat.Builder(this, "t")
                .setSmallIcon(R.drawable.ic_stat_offtrack)
                .setContentTitle("offtrack active").build())
        } catch (e: Exception) {
            Status.log(this, "Tracking blocked: ${e.javaClass.simpleName}. Set location to 'Allow all the time'")
            stopSelf(); return START_NOT_STICKY
        }
        Status.log(this, "Tracking started")
        if (i?.getStringExtra("to") != null) {      // fresh trigger, not a system restart
            SmsSink.announce = true                 // first location goes to every trusted number
            Alerts.callAll(this, to) { if (!live && !Features.get(this, "track")) stopSelf() }
        }

        client = LocationServices.getFusedLocationProviderClient(this)
        var curMs = AdaptiveRate.intervalMs(this, fast)
        var sentGood = false
        fun restart() {
            cb?.let { client.removeLocationUpdates(it) }
            val req = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, curMs)
                .setMinUpdateIntervalMillis(curMs / 2)
                .setWaitForAccurateLocation(true)   // hold out briefly for a GPS-grade fix
                .setGranularity(com.google.android.gms.location.Granularity.GRANULARITY_FINE)
                .build()
            cb = object : LocationCallback() {
                override fun onLocationResult(r: LocationResult) {
                    val l = r.lastLocation ?: return
                    // Skip clearly-bad fixes (cell-tower only) once we've already sent a good one,
                    // so the map/texts don't jump to a vague location.
                    if (l.accuracy > 200f && sentGood) return
                    if (l.accuracy <= 50f) sentGood = true
                    // Internet (live map) + SMS fallback are handled by the connector (see Sinks.kt)
                    Sinks.pick(this@TrackerService, live).send(this@TrackerService, l, to)
                    // Battery can drop while tracking runs; slow down automatically unless in fast mode
                    val next = AdaptiveRate.intervalMs(this@TrackerService, fast || live)
                    if (next != curMs) { curMs = next; restart() }
                }
            }
            // Live mode always tracks; plain locate respects the "location texts" switch.
            if (live || Features.get(this@TrackerService, "track"))
                try { client.requestLocationUpdates(req, cb!!, Looper.getMainLooper()) } catch (_: SecurityException) {}
        }
        restart()
        return START_STICKY
    }

    override fun onDestroy() {
        cb?.let { client.removeLocationUpdates(it) }
        getSharedPreferences("p", 0).edit().remove("to").apply()
    }
}

/** offtrack colour theme. */
object Theme {
    val BG = Color.parseColor("#0B1420")
    val CARD = Color.parseColor("#152538")
    val CARD2 = Color.parseColor("#1C3047")
    val ACCENT = Color.parseColor("#FF6B35")
    val OK = Color.parseColor("#39D98A")
    val WARN = Color.parseColor("#FFB020")
    val TEXT = Color.parseColor("#F2F6FB")
    val MUTE = Color.parseColor("#9FB2C8")
    val LINE = Color.parseColor("#263B54")
}

class MainActivity : Activity() {
    private lateinit var box: LinearLayout
    private var unlocked = false
    private val density get() = resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).toInt()

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        if (intent?.getBooleanExtra("unlocked", false) == true) unlocked = true
        val scroll = ScrollView(this).apply { setBackgroundColor(Theme.BG); isFillViewport = true }
        box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(40), dp(16), dp(40))
        }
        scroll.addView(box)
        setContentView(scroll)
    }

    override fun onResume() {
        super.onResume()
        if (Secrets.appLockOn(this) && !unlocked) appGate() else refresh()
    }

    /** Password screen shown before the app opens, when an app-open password is set. */
    private fun appGate() {
        box.removeAllViews()
        box.addView(tv("📍", 34f).apply { gravity = Gravity.CENTER_HORIZONTAL; setPadding(0, dp(60), 0, dp(8)) ; layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)})
        box.addView(tv("offtrack is locked", 20f, Theme.TEXT, true).apply { gravity = Gravity.CENTER; layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT) })
        card().apply {
            val pw = editField("App password", numeric = true, password = true)
            pillButton("Unlock", filled = true) {
                if (pw.text.toString() == Secrets.appPw(this@MainActivity)) { unlocked = true; refresh() }
                else Toast.makeText(this@MainActivity, "Wrong password", Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        super.onActivityResult(req, res, data)
        val uri = data?.data ?: return
        if (req == 10 && res == RESULT_OK) {
            contentResolver.query(uri, arrayOf(ContactsContract.CommonDataKinds.Phone.NUMBER), null, null, null)
                ?.use { cur -> if (cur.moveToFirst()) { Trusted.add(this, cur.getString(0)) }; Unit }
            refresh()
        }
    }
    override fun onRequestPermissionsResult(r: Int, p: Array<out String>, g: IntArray) { refresh() }

    private fun has(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
    private fun settings() = startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        Uri.parse("package:$packageName")))

    // ---------------- styled building blocks ----------------

    private fun tv(text: String, size: Float, color: Int = Theme.TEXT, bold: Boolean = false) = TextView(this).apply {
        this.text = text; setTextColor(color)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(radius).toFloat()
    }

    private fun card(): LinearLayout {
        val c = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(Theme.CARD, 18)
            setPadding(dp(16), dp(16), dp(16), dp(16))
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(12) }
        }
        box.addView(c)
        return c
    }

    private fun LinearLayout.header(title: String, sub: String? = null) {
        addView(tv(title, 17f, Theme.TEXT, true))
        if (sub != null) addView(tv(sub, 12.5f, Theme.MUTE).apply { setPadding(0, dp(2), 0, dp(6)) })
        else addView(View(this@MainActivity).apply { layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, dp(6)) })
    }

    /** A status line with a coloured dot; tapping it runs [onClick]. */
    private fun LinearLayout.statusRow(label: String, ok: Boolean, optional: Boolean = false, onClick: (() -> Unit)? = null) {
        val row = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(9), 0, dp(9))
            onClick?.let { h -> isClickable = true; setOnClickListener { h() } }
        }
        val dotColor = if (ok) Theme.OK else if (optional) Theme.WARN else Theme.ACCENT
        row.addView(View(this@MainActivity).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(dotColor) }
            layoutParams = LinearLayout.LayoutParams(dp(10), dp(10)).apply { rightMargin = dp(12) }
        })
        row.addView(tv(label, 14f, if (ok) Theme.TEXT else Theme.MUTE).apply {
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
        })
        row.addView(tv(if (ok) "Ready" else if (optional) "Optional" else "Fix", 12f,
            if (ok) Theme.OK else if (optional) Theme.WARN else Theme.ACCENT, true))
        addView(row)
        addView(View(this@MainActivity).apply {
            setBackgroundColor(Theme.LINE)
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, Math.max(1, dp(1) / 2))
        })
    }

    private fun LinearLayout.pillButton(label: String, filled: Boolean = false, onClick: () -> Unit) {
        addView(Button(this@MainActivity).apply {
            text = label; isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(if (filled) Color.WHITE else Theme.TEXT)
            setTypeface(typeface, if (filled) Typeface.BOLD else Typeface.NORMAL)
            background = rounded(if (filled) Theme.ACCENT else Theme.CARD2, 12)
            stateListAnimator = null
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8) }
            setPadding(dp(16), dp(14), dp(16), dp(14))
            setOnClickListener { onClick() }
        })
    }

    private fun LinearLayout.toggleChip(label: String, on: Boolean, onToggle: (Boolean) -> Unit) {
        val chip = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            background = rounded(Theme.CARD2, 12)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8) }
            isClickable = true; setOnClickListener { onToggle(!on) }
        }
        chip.addView(tv(label, 13.5f, Theme.TEXT).apply {
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
        })
        chip.addView(tv(if (on) "ON" else "OFF", 12f, if (on) Theme.OK else Theme.MUTE, true).apply {
            background = rounded(if (on) Color.parseColor("#14362A") else Theme.BG, 20)
            setPadding(dp(12), dp(5), dp(12), dp(5))
        })
        addView(chip)
    }

    private fun LinearLayout.editField(hintText: String, numeric: Boolean, password: Boolean = false): EditText {
        val e = EditText(this@MainActivity).apply {
            hint = hintText; setHintTextColor(Theme.MUTE); setTextColor(Theme.TEXT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            background = rounded(Theme.CARD2, 12)
            setPadding(dp(14), dp(14), dp(14), dp(14))
            inputType = when {
                password -> InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
                numeric -> InputType.TYPE_CLASS_NUMBER
                else -> InputType.TYPE_CLASS_PHONE
            }
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8) }
        }
        addView(e)
        return e
    }

    private fun LinearLayout.cmdRow(cmd: String, what: String) {
        val row = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(7), 0, dp(7))
        }
        row.addView(tv(cmd, 13f, Theme.ACCENT, true).apply {
            setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(dp(132), WRAP_CONTENT)
        })
        row.addView(tv(what, 12.5f, Theme.MUTE).apply {
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
        })
        addView(row)
    }

    // ---------------- the screen ----------------

    private fun refresh() {
        box.removeAllViews()

        // essentials readiness
        val sms = has(Manifest.permission.RECEIVE_SMS) && has(Manifest.permission.SEND_SMS)
        val loc = has(Manifest.permission.ACCESS_FINE_LOCATION)
        val bg = Build.VERSION.SDK_INT < 29 || has(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        val admin = dpm(this).isAdminActive(admin(this))
        val pinSet = Secrets.pinIsCustom(this)
        val hasNum = Trusted.all(this).isNotEmpty()
        val essentials = listOf(sms, loc, bg, admin, pinSet, hasNum)
        val ready = essentials.count { it }

        // ---- header ----
        box.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(tv("📍", 30f).apply { layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { rightMargin = dp(8) } })
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(tv("OffTrack", 26f, Theme.TEXT, true))
                addView(tv("Lost-phone control over SMS", 13f, Theme.MUTE))
            })
        })
        box.addView(tv(
            if (ready == essentials.size) "All essentials ready — you're protected"
            else "$ready of ${essentials.size} essentials ready — tap the orange rows",
            13f, if (ready == essentials.size) Theme.OK else Theme.WARN, true
        ).apply {
            background = rounded(Theme.CARD, 14); setPadding(dp(14), dp(12), dp(14), dp(12))
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(14) }
        })

        // ---- essentials card ----
        card().apply {
            header("Essentials", "Everything here works with no PC. Tap a row to fix it.")
            statusRow("SMS send + receive", sms) {
                requestPermissions(arrayOf(Manifest.permission.RECEIVE_SMS, Manifest.permission.SEND_SMS), 1)
                Toast.makeText(this@MainActivity, "Nothing appeared? App info > ⋮ > Allow restricted settings, then retry", Toast.LENGTH_LONG).show()
            }
            statusRow("Location access", loc) { requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION), 2) }
            statusRow("Location: allow all the time", bg) {
                if (Build.VERSION.SDK_INT >= 30) { settings(); Toast.makeText(this@MainActivity, "Permissions > Location > Allow all the time", Toast.LENGTH_LONG).show() }
                else requestPermissions(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION), 3)
            }
            statusRow("Device admin (lock + reset)", admin) {
                startActivity(Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
                    .putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, admin(this@MainActivity)))
            }
            statusRow("Your own command code set", pinSet) {
                Toast.makeText(this@MainActivity, "Set it in 'Your code & lock' below", Toast.LENGTH_SHORT).show()
            }
            statusRow("At least one trusted number (${Trusted.all(this@MainActivity).size})", hasNum) {
                Toast.makeText(this@MainActivity, "Add one in 'Trusted numbers' below", Toast.LENGTH_SHORT).show()
            }
            statusRow("Battery: unrestricted", getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)) {
                startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
            }
            pillButton("Grant all permissions", filled = true) {
                val want = ArrayList<String>()
                fun need(p: String, min: Int = 1) { if (Build.VERSION.SDK_INT >= min && !has(p)) want.add(p) }
                need(Manifest.permission.RECEIVE_SMS); need(Manifest.permission.SEND_SMS)
                need(Manifest.permission.ACCESS_FINE_LOCATION); need(Manifest.permission.ACCESS_COARSE_LOCATION)
                need(Manifest.permission.CAMERA)
                need(Manifest.permission.CALL_PHONE); need(Manifest.permission.READ_PHONE_STATE)
                need(Manifest.permission.ANSWER_PHONE_CALLS, 28)
                need(Manifest.permission.BLUETOOTH_CONNECT, 31); need(Manifest.permission.BLUETOOTH_SCAN, 31)
                need(Manifest.permission.NEARBY_WIFI_DEVICES, 33)
                need(Manifest.permission.POST_NOTIFICATIONS, 33)
                need(Manifest.permission.READ_MEDIA_IMAGES, 33); need(Manifest.permission.READ_MEDIA_VIDEO, 33)
                if (Build.VERSION.SDK_INT < 33) need(Manifest.permission.READ_EXTERNAL_STORAGE)
                if (want.isNotEmpty()) requestPermissions(want.toTypedArray(), 20)
                Toast.makeText(this@MainActivity, "Approve each pop-up. Then set Location to 'Allow all the time'.", Toast.LENGTH_LONG).show()
            }
            val allFiles = Build.VERSION.SDK_INT < 30 || android.os.Environment.isExternalStorageManager()
            statusRow("All files access (so help-delete can erase everything)", allFiles, optional = true) {
                try {
                    if (Build.VERSION.SDK_INT >= 30)
                        startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
                } catch (_: Exception) {
                    try { startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) } catch (_: Exception) {}
                }
                Toast.makeText(this@MainActivity, "Turn on 'Allow access to manage all files' for OffTrack", Toast.LENGTH_LONG).show()
            }
        }

        // ---- guard card ----
        card().apply {
            header("Guard screen", "After a lock, covers the phone until your password, then fingerprint.")
            statusRow("Accessibility: offtrack guard", GuardService.instance != null) {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                Toast.makeText(this@MainActivity, "Installed apps > offtrack guard > On. Greyed out? App info > ⋮ > Allow restricted settings", Toast.LENGTH_LONG).show()
            }
            statusRow("Lock password set (1st unlock step)", Secrets.lockIsCustom(this@MainActivity)) {
                Toast.makeText(this@MainActivity, "Set it in 'Your code & lock' below", Toast.LENGTH_SHORT).show()
            }
            statusRow("Fingerprint / face enrolled (2nd step)",
                androidx.biometric.BiometricManager.from(this@MainActivity).canAuthenticate(
                    androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG) == androidx.biometric.BiometricManager.BIOMETRIC_SUCCESS) {
                startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS))
            }
            statusRow("Notification access (clears notifications on a trigger)", OffTrackNLS.enabled(this@MainActivity), optional = true) {
                startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                Toast.makeText(this@MainActivity, "Turn on OffTrack so notifications are cleared when a command arrives", Toast.LENGTH_LONG).show()
            }
        }

        // ---- app lock ----
        card().apply {
            header("App lock", "Lock every app behind OffTrack. It stays locked past the fingerprint until you press Unlock here.")
            toggleChip("Lock all apps on a trigger", AppLock.enabled(this@MainActivity)) { AppLock.setEnabled(this@MainActivity, it); refresh() }
            addView(tv("Status: " + if (AppLock.locked(this@MainActivity)) "APPS LOCKED" else "not locked",
                13f, if (AppLock.locked(this@MainActivity)) Theme.ACCENT else Theme.MUTE, true).apply { setPadding(0, dp(10), 0, dp(4)) })
            if (AppLock.locked(this@MainActivity)) pillButton("🔓  Unlock all apps", filled = true) {
                AppLock.unlock(this@MainActivity); Toast.makeText(this@MainActivity, "Apps unlocked.", Toast.LENGTH_SHORT).show(); refresh()
            } else pillButton("🔒  Lock all apps now") {
                if (!AppLock.enabled(this@MainActivity)) AppLock.setEnabled(this@MainActivity, true)
                AppLock.lock(this@MainActivity); Toast.makeText(this@MainActivity, "All apps locked.", Toast.LENGTH_SHORT).show(); refresh()
            }
            if (GuardService.instance == null)
                addView(tv("Needs the offtrack guard Accessibility service ON (Guard card above).", 12f, Theme.WARN).apply { setPadding(0, dp(8), 0, 0) })
        }

        // ---- internet / live map ----
        card().apply {
            header("Internet live tracking", "When the phone has internet, fixes also go to your live map.")
            statusRow("Online database set up (DB_URL / DB_KEY)", dbConfigured(), optional = true) {
                Toast.makeText(this@MainActivity, "Add DB_URL and DB_KEY in secrets.properties, then open viewer/index.html", Toast.LENGTH_LONG).show()
            }
            statusRow("Phone is online right now", isOnline(this@MainActivity), optional = true, onClick = null)
            addView(tv("Send help-tracklive to prefer the live map; help-locate uses SMS and adds the map when online.", 12f, Theme.MUTE)
                .apply { setPadding(0, dp(8), 0, 0) })
        }

        // ---- travel mode ----
        card().apply {
            header("Travel Mode", "Keep location on only for apps you pick; cut it for the rest to save battery.")
            statusRow("Travel mode is " + if (Travel.isOn(this@MainActivity)) "ON" else "off",
                Travel.isOn(this@MainActivity), optional = true) {
                startForegroundService(Intent(this@MainActivity, TravelService::class.java))
                startActivity(Intent(this@MainActivity, TravelActivity::class.java))
            }
            pillButton("Open Travel Mode", filled = true) {
                startForegroundService(Intent(this@MainActivity, TravelService::class.java))
                startActivity(Intent(this@MainActivity, TravelActivity::class.java))
            }
        }

        // ---- view a received photo ----
        card().apply {
            header("View a received photo", "Protected viewer: no screenshots/recording, auto-hides, watermarked. Room code arrives by SMS.")
            val roomIn = editField("Room code (from the SMS)", numeric = false)
            val tokIn = editField("Photo code (from the SMS)", numeric = false)
            pillButton("Open protected viewer", filled = true) {
                val room = roomIn.text.toString().trim()
                if (room.isBlank()) Toast.makeText(this@MainActivity, "Enter the room code from the SMS", Toast.LENGTH_SHORT).show()
                else startActivity(Intent(this@MainActivity, ViewerActivity::class.java)
                    .putExtra("room", room).putExtra("token", tokIn.text.toString().trim()))
            }
            pillButton("Preview protections (test image)") {
                startActivity(Intent(this@MainActivity, ViewerActivity::class.java).putExtra("test", true))
            }
            addView(tv("Try a screenshot in the viewer — it comes out black.", 12f, Theme.MUTE).apply { setPadding(0, dp(8), 0, 0) })
        }

        // ---- commands reference ----
        card().apply {
            header("Commands", "Text any of these from a trusted number as:  command  <your code>")
            cmdRow("help-locate", "Lock + guard, then location by SMS (slows as battery drops)")
            cmdRow("help-locatefast", "Same, always the fast 30 s rate")
            cmdRow("help-tracklive", "Live location over internet to your map (SMS if offline)")
            cmdRow("help-lock", "Just lock the phone and raise the guard")
            cmdRow("help-ring", "Ring loudly at full volume, even on silent")
            cmdRow("help-flash", "Turn the flashlight on (help-stop turns it off)")
            cmdRow("help-call", "Call back the number that texted")
            cmdRow("help-status", "Battery %, connection, nearby Wi-Fi + Bluetooth")
            cmdRow("help-nearby", "Nearby Wi-Fi + Bluetooth radar with signal strength (find it up close)")
            cmdRow("help-cam", "Silent photo from the camera")
            cmdRow("help-hideapp", "Disguise as a Calculator (code + = to get back in)")
            cmdRow("help-unhideapp", "Restore the normal icon")
            cmdRow("help-delete", "Lock the whole phone, then wipe your files/photos")
            cmdRow("help-unlock", "Remove the guard remotely")
            cmdRow("help-stop", "Stop tracking / ringing")
            cmdRow("help-reset", "Full factory reset (irreversible)")
        }

        // ---- your code & lock ----
        card().apply {
            header("Your code & lock",
                "Code: " + (if (Secrets.pinIsCustom(this@MainActivity)) "set ✓" else "not set") +
                "   •   Lock password: " + (if (Secrets.lockIsCustom(this@MainActivity)) "set ✓" else "not set"))
            val pinIn = editField("Command code — follows every command (4–12 digits)", numeric = true, password = true)
            pillButton("Save command code", filled = true) {
                if (Secrets.setPin(this@MainActivity, pinIn.text.toString())) {
                    Toast.makeText(this@MainActivity, "Code saved", Toast.LENGTH_SHORT).show(); refresh()
                } else Toast.makeText(this@MainActivity, "Use 4–12 digits", Toast.LENGTH_SHORT).show()
            }
            val lockIn = editField("Lock password — unlocks the guard (4–16 digits)", numeric = true, password = true)
            pillButton("Save lock password") {
                if (Secrets.setLock(this@MainActivity, lockIn.text.toString())) {
                    Toast.makeText(this@MainActivity, "Lock password saved", Toast.LENGTH_SHORT).show(); refresh()
                } else Toast.makeText(this@MainActivity, "Use 4–16 digits", Toast.LENGTH_SHORT).show()
            }
            addView(tv("App-open password " + (if (Secrets.appLockOn(this@MainActivity)) "— set ✓, required to open offtrack" else "— off (anyone who opens the app can change settings)"),
                12f, if (Secrets.appLockOn(this@MainActivity)) Theme.OK else Theme.MUTE).apply { setPadding(0, dp(14), 0, 0) })
            val appIn = editField("App-open password (4–16 digits)", numeric = true, password = true)
            pillButton(if (Secrets.appLockOn(this@MainActivity)) "Change app-open password" else "Set app-open password") {
                if (Secrets.setAppPw(this@MainActivity, appIn.text.toString())) {
                    Toast.makeText(this@MainActivity, "App-open password set", Toast.LENGTH_SHORT).show(); refresh()
                } else Toast.makeText(this@MainActivity, "Use 4–16 digits", Toast.LENGTH_SHORT).show()
            }
            if (Secrets.appLockOn(this@MainActivity)) pillButton("Turn off app-open password") {
                Secrets.clearAppPw(this@MainActivity); Toast.makeText(this@MainActivity, "App-open password removed", Toast.LENGTH_SHORT).show(); refresh()
            }
        }

        // ---- trusted numbers ----
        card().apply {
            header("Trusted numbers", "Only these numbers can send commands.")
            val input = editField("+91 98765 43210", numeric = false)
            pillButton("Add this number", filled = true) {
                if (Trusted.add(this@MainActivity, input.text.toString())) refresh()
                else Toast.makeText(this@MainActivity, "Enter the full number with country code", Toast.LENGTH_SHORT).show()
            }
            pillButton("Pick from contacts") {
                startActivityForResult(Intent(Intent.ACTION_PICK, ContactsContract.CommonDataKinds.Phone.CONTENT_URI), 10)
            }
            if (Trusted.all(this@MainActivity).isEmpty())
                addView(tv("No numbers yet.", 13f, Theme.MUTE).apply { setPadding(0, dp(10), 0, 0) })
            for (n in Trusted.all(this@MainActivity)) {
                addView(LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                    background = rounded(Theme.CARD2, 12); setPadding(dp(14), dp(12), dp(14), dp(12))
                    layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8) }
                    addView(tv(n, 14f, Theme.TEXT).apply {
                        layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
                    })
                    addView(tv("🗑", 16f, Theme.MUTE))
                    isClickable = true
                    setOnClickListener {
                        AlertDialog.Builder(this@MainActivity).setMessage("Remove $n?")
                            .setPositiveButton("Remove") { _, _ -> Trusted.remove(this@MainActivity, n); refresh() }
                            .setNegativeButton("Cancel", null).show()
                    }
                })
            }
            addView(tv("Contact shown on the lock screen (for a finder to call)", 12f, Theme.MUTE).apply { setPadding(0, dp(14), 0, 0) })
            val callIn = editField(if (Secrets.callContact(this@MainActivity).isBlank()) "+91 98765 43210" else "Shown: ${Secrets.callContact(this@MainActivity)}", numeric = false)
            pillButton(if (Secrets.callContact(this@MainActivity).isBlank()) "Set call contact" else "Change call contact") {
                if (Secrets.setCallContact(this@MainActivity, callIn.text.toString())) {
                    Toast.makeText(this@MainActivity, "Call contact saved", Toast.LENGTH_SHORT).show(); refresh()
                } else Toast.makeText(this@MainActivity, "Enter a valid number", Toast.LENGTH_SHORT).show()
            }
        }

        // ---- what runs ----
        card().apply {
            header("What runs", "Turn individual actions on or off.")
            toggleChip("Lock the screen", Features.get(this@MainActivity, "lock")) { Features.set(this@MainActivity, "lock", it); refresh() }
            toggleChip("Guard screen (password + fingerprint)", Features.get(this@MainActivity, "guard")) { Features.set(this@MainActivity, "guard", it); refresh() }
            toggleChip("Location texts on help-locate", Features.get(this@MainActivity, "track")) { Features.set(this@MainActivity, "track", it); refresh() }
            toggleChip("Ring (help-ring)", Features.get(this@MainActivity, "ring")) { Features.set(this@MainActivity, "ring", it); refresh() }
            toggleChip("Call back (help-call)", Features.get(this@MainActivity, "callback")) { Features.set(this@MainActivity, "callback", it); refresh() }
            toggleChip("Remote delete (help-delete)", Features.get(this@MainActivity, "delete")) { Features.set(this@MainActivity, "delete", it); refresh() }
            toggleChip("Text trusted numbers (lost + IMEI + location)", AlertOpts.texts(this@MainActivity)) { AlertOpts.set(this@MainActivity, "texts", it); refresh() }
            toggleChip("Call trusted numbers one by one", AlertOpts.calls(this@MainActivity)) { AlertOpts.set(this@MainActivity, "calls", it); refresh() }
            toggleChip("Turn location on if off (needs setup)", Features.get(this@MainActivity, "locon")) { Features.set(this@MainActivity, "locon", it); refresh() }
            toggleChip("New lock password + force Wi-Fi (device owner)", Features.get(this@MainActivity, "net")) { Features.set(this@MainActivity, "net", it); refresh() }
            toggleChip("Allow remote factory reset (help-reset)", ResetOpts.enabled(this@MainActivity)) { ResetOpts.set(this@MainActivity, "on", it); refresh() }
        }

        // ---- factory reset options ----
        card().apply {
            header("Factory reset options", "help-reset needs only Device admin — no PC.")
            toggleChip("Also erase SD card", ResetOpts.sd(this@MainActivity)) { ResetOpts.set(this@MainActivity, "sd", it); refresh() }
            toggleChip("Also erase eSIM (you'd lose that line!)", ResetOpts.esim(this@MainActivity)) { ResetOpts.set(this@MainActivity, "esim", it); refresh() }
        }

        // ---- IMEI ----
        card().apply {
            header("IMEI", "Included in the alert texts. Dial *#06# to see yours.")
            val imeiIn = editField(if (Secrets.imei(this@MainActivity).isBlank()) "Your IMEI (14–17 digits)" else "Saved: ${Secrets.imei(this@MainActivity)}", numeric = true)
            pillButton("Save IMEI") {
                if (Secrets.setImei(this@MainActivity, imeiIn.text.toString())) {
                    Toast.makeText(this@MainActivity, "IMEI saved", Toast.LENGTH_SHORT).show(); refresh()
                } else Toast.makeText(this@MainActivity, "IMEI is 14–17 digits", Toast.LENGTH_SHORT).show()
            }
        }

        // ---- email photos ----
        card().apply {
            header("Email photos (help-cam)", "Mails the photo to you. Use a Gmail APP PASSWORD (not your normal password) — needs 2-Step Verification on.")
            val emFrom = editField(if (Secrets.emailFrom(this@MainActivity).isBlank()) "From Gmail (youraddress@gmail.com)" else "From: ${Secrets.emailFrom(this@MainActivity)}", numeric = false)
            val emPw = editField(if (Secrets.emailPw(this@MainActivity).isBlank()) "Gmail app password (16 chars)" else "App password saved ✓", numeric = false, password = true)
            val emTo = editField(if (Secrets.emailTo(this@MainActivity).isBlank()) "Send photos to (email) — blank = same Gmail" else "To: ${Secrets.emailTo(this@MainActivity)}", numeric = false)
            pillButton("Save email", filled = true) {
                Secrets.setEmail(this@MainActivity,
                    emFrom.text.toString().ifBlank { Secrets.emailFrom(this@MainActivity) },
                    emPw.text.toString().ifBlank { Secrets.emailPw(this@MainActivity) },
                    emTo.text.toString().ifBlank { Secrets.emailTo(this@MainActivity) })
                Toast.makeText(this@MainActivity, "Email settings saved", Toast.LENGTH_SHORT).show(); refresh()
            }
            addView(tv("Status: " + if (Secrets.emailFrom(this@MainActivity).isNotBlank() && Secrets.emailPw(this@MainActivity).isNotBlank()) "set ✓" else "not set",
                12f, if (Secrets.emailFrom(this@MainActivity).isNotBlank()) Theme.OK else Theme.MUTE).apply { setPadding(0, dp(8), 0, 0) })
        }

        // ---- test + advanced ----
        card().apply {
            header("Test & advanced")
            pillButton("▶  Test help-locate here (locks + guard)", filled = true) {
                val n = Trusted.all(this@MainActivity).firstOrNull()
                if (n == null) Toast.makeText(this@MainActivity, "Add a trusted number first", Toast.LENGTH_SHORT).show()
                else { runCommand(this@MainActivity, "help-locate", n); refresh() }
            }
            pillButton("🔊  Test ring") { Ringer.start(this@MainActivity, Trusted.all(this@MainActivity).firstOrNull() ?: "") }
            pillButton("⏹  Stop ring / tracking") { Ringer.stop(this@MainActivity); stopService(Intent(this@MainActivity, TrackerService::class.java)) }
            pillButton(if (AppVisibility.isDisguised(this@MainActivity)) "🧮  Currently disguised — restore OffTrack icon" else "🧮  Disguise as Calculator") {
                val n = Trusted.all(this@MainActivity).firstOrNull() ?: ""
                if (AppVisibility.isDisguised(this@MainActivity)) {
                    // Restoring the normal icon happens only here, and only after you confirm.
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("Restore OffTrack icon?")
                        .setMessage("The Calculator disguise will be removed and the OffTrack icon returns to the home screen.")
                        .setPositiveButton("Restore") { _, _ ->
                            AppVisibility.show(this@MainActivity, n)
                            Toast.makeText(this@MainActivity, "Done — OffTrack icon restored.", Toast.LENGTH_LONG).show()
                            refresh()
                        }
                        .setNegativeButton("Keep disguised", null).show()
                } else {
                    AppVisibility.hide(this@MainActivity, n)
                    Toast.makeText(this@MainActivity, "Now a Calculator. Reopen: type your code, press =", Toast.LENGTH_LONG).show()
                    refresh()
                }
            }
            statusRow("Can turn location on by itself (adb)", canAutoEnableLocation(this@MainActivity), optional = true) {
                Toast.makeText(this@MainActivity, "Run the WRITE_SECURE_SETTINGS adb command from the README", Toast.LENGTH_LONG).show()
            }
            statusRow("Device owner (new password, force Wi-Fi)", dpm(this@MainActivity).isDeviceOwnerApp(packageName), optional = true) {
                Toast.makeText(this@MainActivity, "Needs the adb command from the README", Toast.LENGTH_LONG).show()
            }
        }

        // ---- log ----
        card().apply {
            header("Activity log")
            addView(tv(Status.read(this@MainActivity), 12f, Theme.MUTE).apply { setTypeface(Typeface.MONOSPACE) })
        }

        // Reset-password token (used to set the new lock password). Created once, kept across launches.
        val sp = getSharedPreferences("p", 0)
        if (Build.VERSION.SDK_INT >= 26 && dpm(this).isAdminActive(admin(this)) && sp.getString("tok", null) == null) {
            try {
                val tok = ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }
                if (dpm(this).setResetPasswordToken(admin(this), tok))
                    sp.edit().putString("tok", Base64.encodeToString(tok, Base64.NO_WRAP)).apply()
            } catch (_: Exception) {}
        }
    }
}
