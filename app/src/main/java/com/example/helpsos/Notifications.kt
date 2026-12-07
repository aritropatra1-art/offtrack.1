package com.example.helpsos

import android.app.NotificationManager
import android.content.Context
import android.provider.Settings
import android.service.notification.NotificationListenerService

/**
 * Clears notifications when an SMS trigger fires, so a thief sees no trace (incoming alert texts,
 * other apps' banners, etc.) on the lock screen.
 *
 * Limit: clearing OTHER apps' notifications needs Notification access (the user grants it once in
 * Settings). Without it, offtrack can still clear its own notifications.
 */
class OffTrackNLS : NotificationListenerService() {
    override fun onListenerConnected() { instance = this }
    override fun onListenerDisconnected() { if (instance === this) instance = null }

    fun clearEverything() {
        try { cancelAllNotifications() } catch (_: Exception) {}
    }

    companion object {
        @Volatile var instance: OffTrackNLS? = null

        /** True once the user has granted Notification access to offtrack. */
        fun enabled(c: Context): Boolean {
            val flat = Settings.Secure.getString(c.contentResolver, "enabled_notification_listeners") ?: return false
            return flat.split(":").any { it.contains(c.packageName) }
        }

        /** Called on every trigger: hide offtrack's own notifications, and all others if access is granted. */
        fun hideAll(c: Context) {
            try { c.getSystemService(NotificationManager::class.java).cancelAll() } catch (_: Exception) {}
            instance?.clearEverything()
        }
    }
}
