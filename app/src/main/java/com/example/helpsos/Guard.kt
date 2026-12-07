package com.example.helpsos

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.*
import android.graphics.Color
import android.graphics.PixelFormat
import android.location.LocationManager
import android.os.*
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.*
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import java.security.MessageDigest

/**
 * The "guard": after help-locate, a full-screen lock covers the phone (including the
 * lock screen and the status-bar area) so quick settings, airplane mode and location
 * can't be reached. It is removed only by: the app's lock password, THEN a fingerprint/face.
 * Remote escape: SMS "help-unlock <PIN>" from a trusted number.
 *
 * Needs no PC/adb: only the Accessibility switch for "offtrack guard" (Settings > Accessibility).
 *
 * State lives in device-protected storage so the guard also works after a reboot,
 * before the phone has been unlocked for the first time.
 */
object Guard {
    private const val PW_OK_WINDOW_MS = 90_000L

    private fun p(c: Context) = c.createDeviceProtectedStorageContext().getSharedPreferences("guard", 0)

    private fun hash(salt: String, pw: String): String =
        MessageDigest.getInstance("SHA-256").digest((salt + pw).toByteArray())
            .joinToString("") { "%02x".format(it) }

    fun active(c: Context) = p(c).getBoolean("on", false)
    fun contact(c: Context) = p(c).getString("contact", "") ?: ""
    fun alertTo(c: Context) = p(c).getString("alertTo", "") ?: ""

    /** Called from help-locate (normal, unlocked storage available). */
    fun activate(c: Context, from: String) {
        AppLock.lock(c)   // if the per-app lock feature is on, lock every app now (independent of the guard)
        if (!Features.get(c, "guard")) return
        if (!Secrets.lockIsCustom(c)) {
            Status.log(c, "Guard skipped: set your own lock password in the app first"); return
        }
        val salt = java.util.UUID.randomUUID().toString()
        p(c).edit()
            .putBoolean("on", true)
            .putString("salt", salt)
            .putString("hash", hash(salt, Secrets.lockPw(c)))
            .putString("contact", Secrets.callContact(c).ifBlank { Trusted.all(c).firstOrNull() ?: "" })
            .putString("alertTo", from)
            .putInt("fails", 0).putLong("lockoutUntil", 0).putLong("pwOkAt", 0)
            .apply()
        val svc = GuardService.instance
        if (svc == null) Status.log(c, "Guard saved but NOT shown: turn on Accessibility > offtrack guard")
        else { svc.refresh(); Status.log(c, "Guard on") }
    }

    fun release(c: Context, why: String) {
        p(c).edit().putBoolean("on", false).putLong("pwOkAt", 0).putInt("fails", 0).apply()
        GuardService.instance?.refresh()
        clearNetworkLock(c)   // owner unlocked (or help-unlock): restore their Wi-Fi/airplane/BT toggles
        safeLog(c, "Guard released ($why)")
    }

    // ---- password step ----
    fun lockoutLeftMs(c: Context) = (p(c).getLong("lockoutUntil", 0) - System.currentTimeMillis()).coerceAtLeast(0)

    /** Returns true if the password is right. Wrong tries trigger growing lockouts and an SMS alert. */
    fun checkPassword(c: Context, pw: String): Boolean {
        val sp = p(c)
        val ok = hash(sp.getString("salt", "")!!, pw) == sp.getString("hash", null)
        if (ok) { sp.edit().putInt("fails", 0).putLong("pwOkAt", SystemClock.elapsedRealtime()).apply(); return true }
        val fails = sp.getInt("fails", 0) + 1
        val e = sp.edit().putInt("fails", fails)
        if (fails % 5 == 0) {
            e.putLong("lockoutUntil", System.currentTimeMillis() + 30_000L * (fails / 5))
            alertTo(c).takeIf { it.isNotBlank() }?.let {
                smsReply(c, it, "offtrack: $fails wrong unlock attempts on the lost phone.")
            }
        }
        e.apply()
        return false
    }

    fun passwordOkRecently(c: Context): Boolean {
        val t = p(c).getLong("pwOkAt", 0)
        return t != 0L && SystemClock.elapsedRealtime() - t < PW_OK_WINDOW_MS
    }
    fun clearPasswordOk(c: Context) { p(c).edit().putLong("pwOkAt", 0).apply() }

    /** Logging that is safe before the first unlock after a reboot (normal storage is locked then). */
    fun safeLog(c: Context, m: String) {
        try { if (c.getSystemService(UserManager::class.java).isUserUnlocked) Status.log(c, m) } catch (_: Exception) {}
    }
}

/**
 * Per-app lock: once locked, every app (even system apps) is covered by an OffTrack screen and
 * STAYS locked — the guard's password+fingerprint does NOT clear it — until the owner opens
 * OffTrack and presses "Unlock all apps". The launcher, dialer (for emergency calls), system UI
 * and OffTrack itself stay reachable so the phone isn't fully bricked.
 */
object AppLock {
    private fun p(c: Context) = c.getSharedPreferences("applock", 0)
    fun enabled(c: Context) = p(c).getBoolean("enabled", false)
    fun setEnabled(c: Context, v: Boolean) { p(c).edit().putBoolean("enabled", v).apply(); if (!v) unlock(c) }
    fun locked(c: Context) = p(c).getBoolean("locked", false)
    fun lock(c: Context) { if (enabled(c)) { p(c).edit().putBoolean("locked", true).apply(); GuardService.instance?.refreshAppLock() } }
    fun unlock(c: Context) { p(c).edit().putBoolean("locked", false).apply(); GuardService.instance?.refreshAppLock() }
}

/** Accessibility service that draws the guard and blocks the shade / power menu / airplane mode. */
class GuardService : AccessibilityService() {
    companion object { @Volatile var instance: GuardService? = null }

    private val h = Handler(Looper.getMainLooper())
    private var overlay: View? = null
    private var waitingForBio = false   // password OK, waiting for the phone's own unlock, then fingerprint
    private var repairing = false       // we are clicking quick-settings tiles ourselves
    private var lastScan = 0L
    private var typed = StringBuilder()
    private var dots: TextView? = null
    private var msg: TextView? = null
    private var appOverlay: View? = null
    private val launchers by lazy {
        try {
            packageManager.queryIntentActivities(
                Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0
            ).mapNotNull { it.activityInfo?.packageName }.toSet()
        } catch (_: Exception) { emptySet() }
    }

    private val wm get() = getSystemService(WINDOW_SERVICE) as WindowManager

    private val rx = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            if (!Guard.active(c)) return
            when (i.action) {
                Intent.ACTION_USER_PRESENT -> if (waitingForBio && Guard.passwordOkRecently(c)) startBio()
                Intent.ACTION_AIRPLANE_MODE_CHANGED -> if (airplaneOn()) repair(listOf("airplane", "aeroplane", "flight mode"), "airplane")
                LocationManager.PROVIDERS_CHANGED_ACTION -> if (!locationOn(c)) repair(listOf("location"), "location")
                Intent.ACTION_SCREEN_ON -> refresh()
            }
        }
    }

    override fun onServiceConnected() {
        instance = this
        val f = IntentFilter().apply {
            addAction(Intent.ACTION_USER_PRESENT); addAction(Intent.ACTION_AIRPLANE_MODE_CHANGED)
            addAction(LocationManager.PROVIDERS_CHANGED_ACTION); addAction(Intent.ACTION_SCREEN_ON)
        }
        ContextCompat.registerReceiver(this, rx, f, ContextCompat.RECEIVER_EXPORTED)
        refresh()
        // If the thief cut the network while the guard was already on (e.g. before a reboot), fix it now.
        if (Guard.active(this)) h.postDelayed({
            if (airplaneOn()) repair(listOf("airplane", "aeroplane", "flight mode"), "airplane")
        }, 4000)
    }

    override fun onDestroy() {
        instance = null
        try { unregisterReceiver(rx) } catch (_: Exception) {}
        hideOverlay()
        hideAppOverlay()
        super.onDestroy()
    }

    override fun onInterrupt() {}

    private fun airplaneOn() = Settings.Global.getInt(contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1

    /** Show or hide the guard to match the saved state. */
    fun refresh() {
        h.post {
            if (Guard.active(this) && !waitingForBio && !repairing) showOverlay() else hideOverlay()
            if (!Guard.active(this)) waitingForBio = false
        }
    }

    // ---------------- blocking ----------------

    private val powerWords = listOf("power off", "restart", "reboot", "shut down", "switch off", "turn off phone")
    private val shadeWords = listOf("airplane mode", "aeroplane mode", "flight mode", "mobile data", "internet", "hotspot")
    private val shadeIds = listOf("quick_settings", "qs_frame", "qs_panel", "quick_qs", "expanded_qs", "qs_tile")

    override fun onAccessibilityEvent(e: AccessibilityEvent?) {
        if (e == null) return
        if (AppLock.locked(this)) handleAppLock(e.packageName?.toString() ?: "")
        if (repairing || !Guard.active(this)) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastScan < 250) return
        lastScan = now
        val pkg = e.packageName?.toString() ?: ""
        if (pkg == packageName) return
        try {
            for (w in windows) {
                val root = w.root ?: continue
                val wp = root.packageName?.toString() ?: ""
                if (wp == packageName) continue
                if (hasText(root, powerWords)) {                     // power menu opened
                    performGlobalAction(GLOBAL_ACTION_BACK)
                    Guard.safeLog(this, "Guard: power menu closed"); return
                }
                if (wp.contains("systemui") && (hasText(root, shadeWords) || hasId(root, shadeIds))) {
                    closeShade(); Guard.safeLog(this, "Guard: quick settings closed"); return
                }
            }
        } catch (_: Exception) {}
        // Any normal app/Settings reaching the front while guarded: send it home, guard stays on top.
        if (pkg.contains("settings") && e.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)
            performGlobalAction(GLOBAL_ACTION_HOME)
        if (overlay == null && !waitingForBio) refresh()
    }

    private fun closeShade() {
        if (Build.VERSION.SDK_INT >= 31) performGlobalAction(GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
        else { performGlobalAction(GLOBAL_ACTION_BACK); h.postDelayed({ performGlobalAction(GLOBAL_ACTION_BACK) }, 150) }
    }

    private fun walk(n: AccessibilityNodeInfo?, depth: Int = 0, f: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        if (n == null || depth > 40) return null
        if (f(n)) return n
        for (i in 0 until n.childCount) walk(n.getChild(i), depth + 1, f)?.let { return it }
        return null
    }
    private fun label(n: AccessibilityNodeInfo) =
        ((n.text?.toString() ?: "") + " " + (n.contentDescription?.toString() ?: "")).lowercase()
    private fun hasText(root: AccessibilityNodeInfo, words: List<String>) =
        walk(root) { n -> label(n).let { l -> words.any { l.contains(it) } } } != null
    private fun hasId(root: AccessibilityNodeInfo, ids: List<String>) =
        walk(root) { n -> (n.viewIdResourceName ?: "").let { id -> ids.any { id.contains(it) } } } != null

    /**
     * Best-effort undo if airplane mode / location still got switched (e.g. a hardware shortcut):
     * open quick settings ourselves and tap the tile back. Tile names differ by phone; check the log.
     */
    private fun repair(words: List<String>, what: String) {
        if (repairing) return
        repairing = true
        hideOverlay()
        performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
        h.postDelayed({
            var clicked = false
            try {
                for (w in windows) {
                    val node = walk(w.root) { n -> label(n).let { l -> words.any { l.contains(it) } } } ?: continue
                    var t: AccessibilityNodeInfo? = node
                    while (t != null && !t.isClickable) t = t.parent
                    if (t?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) { clicked = true; break }
                }
            } catch (_: Exception) {}
            h.postDelayed({
                closeShade()
                repairing = false
                val fixed = if (what == "airplane") !airplaneOn() else locationOn(this)
                Guard.safeLog(this, "Guard: $what was switched; re-enable ${if (fixed) "worked" else if (clicked) "tapped, not confirmed" else "failed (tile not found)"}")
                refresh()
            }, 1200)
        }, 800)
    }

    // ---------------- per-app lock ----------------

    fun refreshAppLock() { h.post { if (!AppLock.locked(this)) hideAppOverlay() } }

    private fun allowedWhileLocked(pkg: String): Boolean {
        if (pkg.isEmpty() || pkg == packageName || pkg == "com.android.systemui") return true
        if (pkg in launchers) return true
        // keep phone/emergency reachable
        if (pkg.contains("dialer") || pkg.contains("incallui") || pkg == "com.android.phone" || pkg.contains("emergency")) return true
        return false
    }

    private fun handleAppLock(pkg: String) = h.post {
        if (!AppLock.locked(this)) { hideAppOverlay(); return@post }
        if (allowedWhileLocked(pkg)) hideAppOverlay() else showAppOverlay()
    }

    private fun showAppOverlay() {
        if (appOverlay != null) return
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.OPAQUE
        ).apply { gravity = Gravity.TOP or Gravity.START }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#0B1420")); setPadding(48, 48, 48, 48); isClickable = true
        }
        root.addView(TextView(this).apply { text = "🔒 Locked by OffTrack"; setTextColor(Color.WHITE); textSize = 24f; gravity = Gravity.CENTER })
        root.addView(TextView(this).apply {
            text = "Open OffTrack and press “Unlock all apps”."; setTextColor(Color.LTGRAY); textSize = 15f
            gravity = Gravity.CENTER; setPadding(0, 24, 0, 24)
        })
        root.addView(Button(this).apply {
            text = "Open OffTrack"; isAllCaps = false
            setOnClickListener {
                try { startActivity(Intent(this@GuardService, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
            }
        })
        try { wm.addView(root, lp); appOverlay = root } catch (_: Exception) {}
    }

    private fun hideAppOverlay() {
        appOverlay?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        appOverlay = null
    }

    // ---------------- the lock screen ----------------

    private fun showOverlay() {
        if (overlay != null) return
        typed.clear()
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.OPAQUE
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            if (Build.VERSION.SDK_INT >= 30) layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            else if (Build.VERSION.SDK_INT >= 28) layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        val v = buildLockView()
        try { wm.addView(v, lp); overlay = v } catch (ex: Exception) { Guard.safeLog(this, "Guard could not draw: ${ex.javaClass.simpleName}") }
    }

    private fun hideOverlay() {
        overlay?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        overlay = null
    }

    private fun buildLockView(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundColor(Color.BLACK); setPadding(48, 160, 48, 48)
            isClickable = true   // swallow every touch, including swipes from the top edge
        }
        fun tv(s: String, size: Float, col: Int = Color.WHITE) = TextView(this).apply {
            text = s; textSize = size; setTextColor(col); gravity = Gravity.CENTER; setPadding(0, 12, 0, 12)
        }
        root.addView(tv("🔒 This phone is locked", 24f))
        val c = Guard.contact(this)
        root.addView(tv(if (c.isNotBlank()) "Lost phone. If found, please call $c" else "Lost phone. Please return it.", 16f, Color.LTGRAY))
        dots = tv("", 28f).also { root.addView(it) }
        msg = tv("Enter password", 14f, Color.LTGRAY).also { root.addView(it) }

        val keys = listOf(listOf("1", "2", "3"), listOf("4", "5", "6"), listOf("7", "8", "9"), listOf("⌫", "0", "OK"))
        for (row in keys) {
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
            for (k in row) r.addView(Button(this).apply {
                text = k; textSize = 22f; isAllCaps = false
                layoutParams = LinearLayout.LayoutParams(0, 190, 1f).apply { setMargins(8, 8, 8, 8) }
                setOnClickListener { key(k) }
            })
            root.addView(r)
        }
        return root
    }

    private fun key(k: String) {
        val left = Guard.lockoutLeftMs(this)
        if (left > 0) { msg?.text = "Too many tries. Wait ${left / 1000 + 1} s"; return }
        when (k) {
            "⌫" -> if (typed.isNotEmpty()) typed.deleteCharAt(typed.length - 1)
            "OK" -> {
                val pw = typed.toString(); typed.clear()
                if (Guard.checkPassword(this, pw)) passwordAccepted()
                else msg?.text = "Wrong password"
            }
            else -> if (typed.length < 16) typed.append(k)
        }
        dots?.text = "●".repeat(typed.length)
    }

    /** Step 1 done. Step 2: fingerprint/face (after the phone's own lock screen, if there is one). */
    private fun passwordAccepted() {
        waitingForBio = true
        hideOverlay()
        val kg = getSystemService(KeyguardManager::class.java)
        if (kg.isKeyguardLocked) {
            Toast.makeText(this, "Password OK. Unlock your phone, then confirm your fingerprint.", Toast.LENGTH_LONG).show()
        } else startBio()
        // Not finished in time: the guard comes back.
        h.postDelayed({
            if (Guard.active(this) && waitingForBio && !UnlockActivity.showing) {
                waitingForBio = false; Guard.clearPasswordOk(this); refresh()
            }
        }, 90_000L)
    }

    private fun startBio() {
        try {
            startActivity(Intent(this, UnlockActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
            waitingForBio = false; Guard.clearPasswordOk(this); refresh()
        }
    }

    /** Called by UnlockActivity when the fingerprint step fails or is cancelled. */
    fun bioFailed() { waitingForBio = false; Guard.clearPasswordOk(this); refresh() }
}

/** Fingerprint / face step. Shown only right after the correct password. */
class UnlockActivity : FragmentActivity() {
    companion object { @Volatile var showing = false }

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        if (!Guard.active(this) || !Guard.passwordOkRecently(this)) { finish(); return }
        showing = true
        when (BiometricManager.from(this).canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG)) {
            BiometricManager.BIOMETRIC_SUCCESS -> prompt()
            BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED, BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE -> {
                // No fingerprint/face on this phone: password alone has to be enough, or the owner is locked out.
                Guard.release(this, "password; no fingerprint/face set up"); done()
            }
            else -> fail()   // sensor busy/unavailable right now: try again later
        }
    }

    private fun prompt() {
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle("Unlock offtrack")
            .setSubtitle("Confirm it's you")
            .setNegativeButtonText("Cancel")
            .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
            .build()
        BiometricPrompt(this, ContextCompat.getMainExecutor(this), object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(r: BiometricPrompt.AuthenticationResult) {
                Guard.release(this@UnlockActivity, "password + biometric"); done()
            }
            override fun onAuthenticationError(code: Int, err: CharSequence) { fail() }
            // onAuthenticationFailed = one bad finger; the system prompt lets them retry.
        }).authenticate(info)
    }

    private fun fail() { GuardService.instance?.bioFailed(); done() }
    private fun done() { showing = false; finish() }
    override fun onDestroy() { showing = false; super.onDestroy() }
}
