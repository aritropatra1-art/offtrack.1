package com.example.helpsos

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.*
import java.io.File

/**
 * help-ring: make the phone ring loudly even if it is on silent/vibrate, so you can find it
 * nearby or startle a thief. Stops on help-stop, or after RING_MAX_MS.
 */
object Ringer {
    private const val RING_MAX_MS = 180_000L   // 3 min safety cap
    private var player: MediaPlayer? = null
    private var prevVol = -1
    private val h = Handler(Looper.getMainLooper())

    fun start(c: Context, from: String) {
        if (!Features.get(c, "ring")) { smsReply(c, from, "Ring is switched off on this phone."); return }
        stop(c)
        val am = c.getSystemService(AudioManager::class.java)
        try {
            val max = am.getStreamMaxVolume(AudioManager.STREAM_ALARM)
            prevVol = am.getStreamVolume(AudioManager.STREAM_ALARM)
            am.setStreamVolume(AudioManager.STREAM_ALARM, max, 0)
        } catch (_: Exception) {}
        val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
        try {
            player = MediaPlayer().apply {
                setDataSource(c, uri)
                setAudioStreamType(AudioManager.STREAM_ALARM)   // alarm stream rings through silent mode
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
        smsReply(c, from, "Phone is ringing at full volume. Send help-stop to silence it.")
        h.postDelayed({ stop(c) }, RING_MAX_MS)
    }

    fun stop(c: Context) {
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
            val note = if (!canAll) " (only media reached - grant 'All files access' in the app for everything)" else ""
            smsReply(c, from, "Delete finished: $files files removed${if (failed > 0) ", $failed couldn't be removed" else ""}$note. Phone stays locked. For a full factory wipe use help-reset.")
            Status.log(c, "help-delete: removed $files, failed $failed, phone locked")
        }.start()
    }

    private fun deleteTree(f: File, count: (Boolean) -> Unit) {
        if (f.isDirectory) f.listFiles()?.forEach { deleteTree(it, count) }
        if (f.isFile) count(f.delete())
        else if (f.isDirectory) f.delete()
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
