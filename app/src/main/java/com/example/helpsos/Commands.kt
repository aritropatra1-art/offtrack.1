package com.example.helpsos

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.net.Uri
import android.os.*
import android.telecom.TelecomManager
import java.io.File

/**
 * help-ring: ring loudly even on silent/vibrate. The alarm volume is re-forced to max several
 * times a second, so a thief pressing volume-down can't quiet it. Uses the bundled tone if present,
 * otherwise the system alarm. Stops on help-stop or after RING_MAX_MS.
 */
object Ringer {
    private const val RING_MAX_MS = 180_000L   // 3 min safety cap
    private var player: MediaPlayer? = null
    private var prevVol = -1
    @Volatile private var ringing = false
    private var app: Context? = null
    private val h = Handler(Looper.getMainLooper())

    private val holdVolume = object : Runnable {
        override fun run() {
            if (!ringing) return
            app?.let { c -> try {
                val am = c.getSystemService(AudioManager::class.java)
                am.setStreamVolume(AudioManager.STREAM_ALARM, am.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0)
            } catch (_: Exception) {} }
            h.postDelayed(this, 600)   // keep forcing max so it can't be silenced
        }
    }

    fun start(c: Context, from: String) {
        if (!Features.get(c, "ring")) { smsReply(c, from, "Ring is switched off on this phone."); return }
        stop(c)
        app = c.applicationContext
        ringing = true
        val am = c.getSystemService(AudioManager::class.java)
        try {
            prevVol = am.getStreamVolume(AudioManager.STREAM_ALARM)
            am.setStreamVolume(AudioManager.STREAM_ALARM, am.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0)
        } catch (_: Exception) {}
        // Prefer the bundled ringtone (res/raw/alarm); fall back to the system alarm.
        val uri = presetUri(c) ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
        try {
            player = MediaPlayer().apply {
                setDataSource(c, uri)
                setAudioStreamType(AudioManager.STREAM_ALARM)
                isLooping = true
                setOnPreparedListener { start() }
                prepareAsync()
            }
        } catch (e: Exception) { smsReply(c, from, "Ring failed: ${e.javaClass.simpleName}"); return }
        try {
            val v = c.getSystemService(Vibrator::class.java)
            val pattern = longArrayOf(0, 600, 400)
            if (Build.VERSION.SDK_INT >= 26) v.vibrate(VibrationEffect.createWaveform(pattern, 0))
            else @Suppress("DEPRECATION") v.vibrate(pattern, 0)
        } catch (_: Exception) {}
        h.postDelayed(holdVolume, 600)
        smsReply(c, from, "Phone is ringing at full volume (can't be turned down). Send help-stop to silence it.")
        h.postDelayed({ stop(c) }, RING_MAX_MS)
    }

    private fun presetUri(c: Context): Uri? = try {
        val id = c.resources.getIdentifier("alarm", "raw", c.packageName)
        if (id != 0) Uri.parse("android.resource://${c.packageName}/$id") else null
    } catch (_: Exception) { null }

    fun stop(c: Context) {
        ringing = false
        h.removeCallbacksAndMessages(null)
        player?.let { try { it.stop(); it.release() } catch (_: Exception) {} }
        player = null
        try { c.getSystemService(Vibrator::class.java).cancel() } catch (_: Exception) {}
        if (prevVol >= 0) {
            try { c.getSystemService(AudioManager::class.java).setStreamVolume(AudioManager.STREAM_ALARM, prevVol, 0) } catch (_: Exception) {}
            prevVol = -1
        }
    }
}

/** help-flash: turn the camera flashlight (torch) on. help-stop turns it off. */
object Flashlight {
    fun on(c: Context, from: String) {
        try {
            val cm = c.getSystemService(CameraManager::class.java)
            val id = cm.cameraIdList.firstOrNull {
                cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            } ?: run { smsReply(c, from, "No flashlight on this phone."); return }
            cm.setTorchMode(id, true)
            smsReply(c, from, "Flashlight ON. Send help-stop to turn it off.")
        } catch (e: Exception) { smsReply(c, from, "Flashlight failed: ${e.javaClass.simpleName}") }
    }
    fun off(c: Context) {
        try {
            val cm = c.getSystemService(CameraManager::class.java)
            for (id in cm.cameraIdList) try { cm.setTorchMode(id, false) } catch (_: Exception) {}
        } catch (_: Exception) {}
    }
}

/** help-call: place a call to the trusted number that sent the command. help-stop ends it. */
object CallBack {
    fun call(c: Context, from: String) {
        if (!Features.get(c, "callback")) { smsReply(c, from, "Call-back is switched off on this phone."); return }
        if (c.checkSelfPermission(android.Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
            smsReply(c, from, "Call-back needs the Call permission (grant it in the app)."); return
        }
        try {
            c.startActivity(Intent(Intent.ACTION_CALL, Uri.parse("tel:$from")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            smsReply(c, from, "Calling you now. Send help-stop to end the call.")
        } catch (e: Exception) { smsReply(c, from, "Call failed: ${e.javaClass.simpleName}") }
    }
    fun endCall(c: Context) {
        try {
            if (Build.VERSION.SDK_INT >= 28 &&
                c.checkSelfPermission(android.Manifest.permission.ANSWER_PHONE_CALLS) == PackageManager.PERMISSION_GRANTED)
                c.getSystemService(TelecomManager::class.java).endCall()
        } catch (_: Exception) {}
    }
}

/**
 * help-delete: best-effort remote wipe of the OWNER'S DATA, keeping offtrack and the saved
 * trusted numbers. IMPORTANT, read the README "What help-delete really does":
 *  - A normal app CANNOT uninstall other apps, remove Google/email accounts, or wipe another
 *    app's data. Android forbids it at every permission level short of a full factory reset.
 *  - What this DOES do: delete the files offtrack can reach in shared storage - photos (DCIM,
 *    Pictures), Downloads, Documents, Movies, Music, WhatsApp media, etc. With "All files access"
 *    granted it reaches all of shared storage; without it, only media.
 *  - For a true "wipe the whole phone" use help-reset (factory reset). That erases everything,
 *    offtrack included, and is the only way Android lets an app clear accounts and other apps.
 */
object Wipe {
    private val topDirs = listOf(
        "DCIM", "Pictures", "Download", "Documents", "Movies", "Music",
        "WhatsApp", "Telegram", "Snapchat", "Screenshots", "Recordings"
    )

    fun run(c: Context, from: String) {
        if (!Features.get(c, "delete")) { smsReply(c, from, "Remote delete is switched off on this phone."); return }
        // Lock the whole phone FIRST, so a thief can't use anything while the wipe runs.
        lockDevice(c)
        Guard.activate(c, from)
        smsReply(c, from, "Phone locked down. Deleting your files (photos, downloads, documents). offtrack + saved numbers stay. Everything that can't be deleted is now locked behind your password + fingerprint.")
        Thread {
            var files = 0; var failed = 0
            val ext = Environment.getExternalStorageDirectory()
            for (name in topDirs) {
                val d = File(ext, name)
                if (d.exists()) deleteTree(d) { ok -> if (ok) files++ else failed++ }
            }
            // Clear the app's own captured photos too, so nothing is left behind
            File(c.filesDir, "photos").let { if (it.exists()) deleteTree(it) { } }
            val canAll = if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager() else true
            // Without "All files access" (Android 11+), the raw File deletes above are blocked by
            // scoped storage and return 0. Fall back to MediaStore to remove what we're allowed to.
            val viaMedia = if (!canAll) mediaStoreWipe(c) else 0
            val total = files + viaMedia
            val note = if (!canAll)
                " (no 'All files access' - removed app-reachable media only; grant it in the app, or use help-reset, for a full wipe)"
            else ""
            smsReply(c, from, "Delete finished: $total files removed${if (failed > 0) ", $failed couldn't be removed" else ""}$note. Phone stays locked. For a full factory wipe use help-reset.")
            Status.log(c, "help-delete: removed $total (file=$files media=$viaMedia), failed $failed")
        }.start()
    }

    private fun deleteTree(f: File, count: (Boolean) -> Unit) {
        if (f.isDirectory) f.listFiles()?.forEach { deleteTree(it, count) }
        if (f.isFile) count(f.delete())
        else if (f.isDirectory) f.delete()
    }

    /**
     * Best-effort delete via MediaStore when "All files access" isn't granted. Removes media this
     * app is allowed to delete (its own, and on Android < 11 anything). On Android 11+ media created
     * by other apps needs user consent to delete, so those are skipped (counted as not removed).
     */
    private fun mediaStoreWipe(c: Context): Int {
        var n = 0
        val uris = buildList {
            add(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI)
            add(android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
            add(android.provider.MediaStore.Audio.Media.EXTERNAL_CONTENT_URI)
            if (Build.VERSION.SDK_INT >= 29) add(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI)
        }
        for (u in uris) {
            try {
                c.contentResolver.query(u, arrayOf(android.provider.MediaStore.MediaColumns._ID), null, null, null)?.use { cur ->
                    val idCol = cur.getColumnIndexOrThrow(android.provider.MediaStore.MediaColumns._ID)
                    while (cur.moveToNext()) {
                        val item = android.content.ContentUris.withAppendedId(u, cur.getLong(idCol))
                        try { if (c.contentResolver.delete(item, null, null) > 0) n++ } catch (_: Exception) {}
                    }
                }
            } catch (_: Exception) {}
        }
        return n
    }
}

/**
 * help-hideapp / help-unhideapp: DISGUISE offtrack as a calculator. The home-screen icon and
 * name become "Calculator" and tapping it opens a real, working calculator. SMS commands and the
 * guard keep working. To get the real app back: open the calculator, type your command code and
 * press "=", or dial *#*#6338725#*#*, or send help-unhideapp.
 *
 * How: two launcher aliases share one app. LauncherAlias = offtrack icon/name (normally on).
 * CalcAlias = Calculator icon/name (normally off). Disguising swaps which one is enabled.
 *
 * Limit: on a few OEM launchers the icon may take a moment to swap or need a home-screen refresh;
 * SMS control is unaffected.
 */
object AppVisibility {
    private fun offtrack(c: Context) = ComponentName(c, "com.example.helpsos.LauncherAlias")
    private fun calc(c: Context) = ComponentName(c, "com.example.helpsos.CalcAlias")

    private fun enable(c: Context, cn: ComponentName, on: Boolean) =
        c.packageManager.setComponentEnabledSetting(cn,
            if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.DONT_KILL_APP)

    fun hide(c: Context, from: String) {
        try {
            enable(c, calc(c), true)
            enable(c, offtrack(c), false)
            smsReply(c, from, "Disguised as Calculator. Get back in: open Calculator, type your code, press = (or dial *#*#6338725#*#*, or send help-unhideapp).")
            Status.log(c, "help-hideapp: disguised as Calculator")
        } catch (e: Exception) { smsReply(c, from, "Disguise failed: ${e.javaClass.simpleName}") }
    }

    fun show(c: Context, from: String) {
        try {
            enable(c, offtrack(c), true)
            enable(c, calc(c), false)
            smsReply(c, from, "offtrack icon is back to normal.")
            Status.log(c, "help-unhideapp done")
        } catch (e: Exception) { smsReply(c, from, "Unhide failed: ${e.javaClass.simpleName}") }
    }

    fun isDisguised(c: Context) =
        c.packageManager.getComponentEnabledSetting(calc(c)) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
}

/** Opens offtrack when *#*#6338725#*#* is dialled - a way back in while disguised. */
class SecretCodeReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        try {
            c.startActivity(Intent(c, MainActivity::class.java)
                .putExtra("unlocked", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {}
    }
}
