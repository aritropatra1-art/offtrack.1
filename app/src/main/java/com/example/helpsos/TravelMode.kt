package com.example.helpsos

import android.Manifest
import android.app.*
import android.app.admin.DevicePolicyManager
import android.content.*
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.*
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.*

/**
 * Travel Mode: a battery-saving mode that keeps location ON only for a short list of apps you
 * choose (e.g. Find Hub + offtrack) and cuts it for everything else, shown as a pinned toggle.
 *
 * HONEST ABOUT ANDROID LIMITS:
 *  - REAL blocking (deny other apps' location, restore later) needs offtrack to be DEVICE OWNER
 *    (one-time adb/PC setup). Then it uses DevicePolicyManager.setPermissionGrantState.
 *  - WITHOUT device owner, no app can truly restrict another app's location. Travel Mode then runs
 *    in "limited" mode: it lists the location apps, best-effort kills their background processes,
 *    and gives you one-tap shortcuts to each app's location setting. It cannot force them off.
 *  - Android gives no API to watch which app is using location live; "recent access" lives only in
 *    Settings, which Travel Mode can open for you.
 */
object Travel {
    const val CH = "travel"
    const val NOTE_ID = 42
    const val ACT_TOGGLE = "com.example.helpsos.TRAVEL_TOGGLE"
    const val ACT_STOP = "com.example.helpsos.TRAVEL_STOP"

    private fun p(c: Context) = c.getSharedPreferences("travel", 0)
    fun isOn(c: Context) = p(c).getBoolean("on", false)
    private fun setOn(c: Context, v: Boolean) = p(c).edit().putBoolean("on", v).apply()

    /** Packages whose location is KEPT when Travel Mode is on. offtrack is always kept. */
    fun kept(c: Context): MutableSet<String> =
        (p(c).getStringSet("keep", null)?.toMutableSet() ?: mutableSetOf()).also { it.add(c.packageName) }
    fun setKept(c: Context, pkg: String, keep: Boolean) {
        val s = kept(c); if (keep) s.add(pkg) else s.remove(pkg)
        p(c).edit().putStringSet("keep", s).apply()
        if (isOn(c)) applyRestrictions(c)   // re-apply live if already on
    }

    fun isOwner(c: Context) = dpm(c).isDeviceOwnerApp(c.packageName)

    data class LocApp(val pkg: String, val label: String, val system: Boolean)

    /** User-facing apps that request location permission (what Travel Mode can act on). */
    fun locationApps(c: Context): List<LocApp> {
        val pm = c.packageManager
        val out = ArrayList<LocApp>()
        val pkgs = try { pm.getInstalledPackages(PackageManager.GET_PERMISSIONS) } catch (_: Exception) { emptyList() }
        for (pi in pkgs) {
            val perms = pi.requestedPermissions ?: continue
            if (perms.none { it == Manifest.permission.ACCESS_FINE_LOCATION || it == Manifest.permission.ACCESS_COARSE_LOCATION }) continue
            val ai = pi.applicationInfo ?: continue
            if (pi.packageName == c.packageName) continue
            val system = (ai.flags and ApplicationInfo.FLAG_SYSTEM) != 0
            // Hide pure system packages (blocking them can break the phone); keep updated-system + user apps
            val updatedSystem = (ai.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
            if (system && !updatedSystem) continue
            out.add(LocApp(pi.packageName, pm.getApplicationLabel(ai).toString(), system))
        }
        return out.sortedBy { it.label.lowercase() }
    }

    fun enable(c: Context) { setOn(c, true); applyRestrictions(c); Note.show(c); Status.log(c, "Travel mode ON") }
    fun disable(c: Context) { setOn(c, false); restoreAll(c); Note.show(c); Status.log(c, "Travel mode OFF") }

    /** Cut location for every listed app except the kept set. Device owner = real; else best-effort. */
    fun applyRestrictions(c: Context) {
        val keep = kept(c)
        val targets = locationApps(c).map { it.pkg }.filter { it !in keep }
        if (isOwner(c)) {
            val d = dpm(c); val admin = admin(c)
            for (pkg in targets) setGrant(d, admin, pkg, DevicePolicyManager.PERMISSION_GRANT_STATE_DENIED)
            Status.log(c, "Travel: denied location to ${targets.size} apps (device owner)")
        } else {
            killBackground(c, targets)
            Status.log(c, "Travel: limited mode - no device owner, can't truly block ${targets.size} apps")
        }
    }

    fun restoreAll(c: Context) {
        if (!isOwner(c)) return
        val d = dpm(c); val admin = admin(c)
        for (pkg in locationApps(c).map { it.pkg })
            setGrant(d, admin, pkg, DevicePolicyManager.PERMISSION_GRANT_STATE_DEFAULT)
        Status.log(c, "Travel: location restored for all apps")
    }

    private fun setGrant(d: DevicePolicyManager, admin: ComponentName, pkg: String, state: Int) {
        for (perm in listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION,
                "android.permission.ACCESS_BACKGROUND_LOCATION"))
            try { d.setPermissionGrantState(admin, pkg, perm, state) } catch (_: Exception) {}
    }

    /** Best-effort only (no device owner): kill background processes; Android may restart them. */
    private fun killBackground(c: Context, pkgs: List<String>) {
        val am = c.getSystemService(ActivityManager::class.java)
        for (pkg in pkgs) try { am.killBackgroundProcesses(pkg) } catch (_: Exception) {}
    }

    /** Builds and posts the pinned Travel Mode notification. */
    object Note {
        fun show(c: Context) {
            val nm = c.getSystemService(NotificationManager::class.java)
            if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CH) == null)
                nm.createNotificationChannel(NotificationChannel(CH, "Travel Mode", NotificationManager.IMPORTANCE_LOW))
            nm.notify(NOTE_ID, build(c))
        }
        fun build(c: Context): Notification {
            val on = isOn(c)
            val keepN = kept(c).size
            val mode = if (isOwner(c)) "" else "  (limited: no device owner)"
            val toggle = pi(c, ACT_TOGGLE, 1)
            val stop = pi(c, ACT_STOP, 2)
            val open = PendingIntent.getActivity(c, 3, Intent(c, TravelActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val noIcon: android.graphics.drawable.Icon? = null
            val b = Notification.Builder(c, CH)
                .setSmallIcon(R.drawable.ic_stat_offtrack)
                .setContentTitle(if (on) "Travel mode ON" else "Travel mode OFF")
                .setContentText(if (on) "Location kept for $keepN app(s), cut for the rest$mode"
                                else "Tap to choose apps, then turn on to save battery")
                .setContentIntent(open)
                .setOngoing(on)
                .setOnlyAlertOnce(true)
                .addAction(Notification.Action.Builder(noIcon, if (on) "Turn off" else "Turn on", toggle).build())
                .addAction(Notification.Action.Builder(noIcon, "Manage", open).build())
            if (!on) b.addAction(Notification.Action.Builder(noIcon, "Dismiss", stop).build())
            return b.build()
        }
        private fun pi(c: Context, action: String, req: Int) = PendingIntent.getBroadcast(
            c, req, Intent(c, TravelReceiver::class.java).setAction(action),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }
}

/** Handles the notification's toggle / dismiss buttons. */
class TravelReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        when (i.action) {
            Travel.ACT_TOGGLE -> if (Travel.isOn(c)) Travel.disable(c) else Travel.enable(c)
            Travel.ACT_STOP -> {
                Travel.restoreAll(c)
                c.getSystemService(NotificationManager::class.java).cancel(Travel.NOTE_ID)
                c.stopService(Intent(c, TravelService::class.java))
            }
        }
    }
}

/** Keeps the pinned notification alive. Started from the app; stopped by "Dismiss". */
class TravelService : Service() {
    override fun onBind(i: Intent?): IBinder? = null
    override fun onStartCommand(i: Intent?, flags: Int, startId: Int): Int {
        try { startForeground(Travel.NOTE_ID, Travel.Note.build(this)) }
        catch (_: Exception) { Travel.Note.show(this) }
        return START_STICKY
    }
}

/** Travel Mode screen: device-owner status, the big toggle, and the per-app keep list. */
class TravelActivity : Activity() {
    private val density get() = resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).toInt()
    private lateinit var box: LinearLayout

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        title = "Travel Mode"
        val scroll = ScrollView(this).apply { setBackgroundColor(Theme.BG); isFillViewport = true }
        box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(40), dp(16), dp(40)) }
        scroll.addView(box); setContentView(scroll)
    }
    override fun onResume() { super.onResume(); draw() }

    private fun tv(t: String, size: Float, col: Int = Theme.TEXT, bold: Boolean = false) = TextView(this).apply {
        text = t; setTextColor(col); setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
    }
    private fun round(col: Int) = android.graphics.drawable.GradientDrawable().apply { setColor(col); cornerRadius = dp(14).toFloat() }

    private fun draw() {
        box.removeAllViews()
        box.addView(tv("Travel Mode", 24f, Theme.TEXT, true))
        box.addView(tv("Keep location on only for the apps you pick; cut it for the rest to save battery.", 13f, Theme.MUTE)
            .apply { setPadding(0, dp(4), 0, dp(12)) })

        val owner = Travel.isOwner(this)
        box.addView(tv(
            if (owner) "Device owner active — Travel Mode really blocks other apps' location."
            else "No device owner — limited mode. offtrack can list apps and open their settings, but can't truly block them. Run the device-owner adb command from the README to enable real blocking.",
            12.5f, if (owner) Theme.OK else Theme.WARN
        ).apply { background = round(Theme.CARD); setPadding(dp(14), dp(12), dp(14), dp(12))
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(4) } })

        // big toggle
        val on = Travel.isOn(this)
        box.addView(Button(this).apply {
            text = if (on) "● Travel mode is ON — tap to turn OFF" else "○ Turn Travel Mode ON"
            isAllCaps = false; setTextColor(Color.WHITE); setTypeface(typeface, android.graphics.Typeface.BOLD)
            background = round(if (on) Theme.ACCENT else Theme.CARD2)
            setPadding(dp(16), dp(16), dp(16), dp(16))
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(12) }
            setOnClickListener {
                startForegroundService(Intent(this@TravelActivity, TravelService::class.java))
                if (on) Travel.disable(this@TravelActivity) else Travel.enable(this@TravelActivity)
                draw()
            }
        })
        box.addView(Button(this).apply {
            text = "Show the pinned notification"; isAllCaps = false; setTextColor(Theme.TEXT)
            background = round(Theme.CARD2); setPadding(dp(16), dp(12), dp(16), dp(12))
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8) }
            setOnClickListener { startForegroundService(Intent(this@TravelActivity, TravelService::class.java)); Travel.Note.show(this@TravelActivity) }
        })

        box.addView(tv("Keep location ON for these apps", 16f, Theme.TEXT, true).apply { setPadding(0, dp(18), 0, dp(2)) })
        box.addView(tv("Checked = stays on (e.g. Find Hub). Unchecked = cut when Travel Mode is on. offtrack is always kept.", 12f, Theme.MUTE)
            .apply { setPadding(0, 0, 0, dp(6)) })

        val apps = Travel.locationApps(this)
        if (apps.isEmpty()) box.addView(tv("No user apps with location permission found.", 13f, Theme.MUTE))
        val keep = Travel.kept(this)
        for (a in apps) {
            box.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                background = round(Theme.CARD); setPadding(dp(12), dp(6), dp(12), dp(6))
                layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(6) }
                val cb = CheckBox(this@TravelActivity).apply {
                    isChecked = a.pkg in keep
                    setOnCheckedChangeListener { _, v -> Travel.setKept(this@TravelActivity, a.pkg, v) }
                }
                addView(cb)
                addView(LinearLayout(this@TravelActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
                    addView(tv(a.label, 14f, Theme.TEXT))
                    addView(tv(a.pkg + if (a.system) "  · system" else "", 11f, Theme.MUTE))
                })
                addView(TextView(this@TravelActivity).apply {
                    text = "Settings"; setTextColor(Theme.ACCENT); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    setPadding(dp(8), dp(6), dp(4), dp(6)); isClickable = true
                    setOnClickListener {
                        try { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            android.net.Uri.parse("package:${a.pkg}"))) } catch (_: Exception) {}
                    }
                })
            })
        }
    }
}
