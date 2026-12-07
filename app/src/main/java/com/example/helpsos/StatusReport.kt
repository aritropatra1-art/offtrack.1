package com.example.helpsos

import android.bluetooth.BluetoothAdapter
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build

/**
 * Builds the reply for help-status: battery, connection, the Wi-Fi network
 * this phone is on, nearby Wi-Fi networks, and nearby/paired Bluetooth devices.
 *
 * Two real Android limits, not bugs:
 *  - Android throttles background Wi-Fi scans to a few per 2 minutes, so a
 *    "nearby networks" list can come back thin or stale if scanned too often.
 *  - Since Android 8, only a BLUETOOTH_SCAN discovery actually finds devices
 *    nearby; without starting one, only already-paired devices are listed.
 */
object StatusReport {

    private fun battery(c: Context): String {
        val bm = c.getSystemService(BatteryManager::class.java)
        val pct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val charging = bm.isCharging
        return "Battery: $pct%${if (charging) " (charging)" else ""}"
    }

    private fun connection(c: Context): String {
        val cm = c.getSystemService(ConnectivityManager::class.java)
        val caps = cm.getNetworkCapabilities(cm.activeNetwork)
        val wifiName = try {
            val wm = c.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            wm.connectionInfo?.ssid?.trim('"')?.takeIf { it.isNotBlank() && it != "<unknown ssid>" }
        } catch (_: Exception) { null }
        return when {
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true ->
                "Wi-Fi: connected" + (wifiName?.let { " to \"$it\"" } ?: " (name hidden, needs location permission)")
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true -> "Mobile data: connected"
            else -> "Internet: not connected"
        }
    }

    private fun nearbyWifi(c: Context): String {
        if (c.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED)
            return "Nearby Wi-Fi: needs location permission"
        return try {
            val wm = c.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            if (!wm.isWifiEnabled) return "Nearby Wi-Fi: Wi-Fi is off"
            // Uses the last scan Android has cached; triggering a fresh scan from the
            // background is rate-limited by Android and often ignored.
            val names = wm.scanResults.mapNotNull { it.SSID?.takeIf(String::isNotBlank) }.distinct().take(6)
            if (names.isEmpty()) "Nearby Wi-Fi: none found" else "Nearby Wi-Fi: " + names.joinToString(", ")
        } catch (e: Exception) { "Nearby Wi-Fi: unavailable (${e.javaClass.simpleName})" }
    }

    private fun nearbyBluetooth(c: Context): String {
        val granted = Build.VERSION.SDK_INT < 31 ||
            c.checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        if (!granted) return "Bluetooth: needs Bluetooth permission"
        return try {
            val a = BluetoothAdapter.getDefaultAdapter() ?: return "Bluetooth: not supported"
            if (!a.isEnabled) return "Bluetooth: off"
            // Paired/previously-seen devices only; a fresh discovery scan takes ~12s
            // and needs BLUETOOTH_SCAN, which is a bigger ask for a one-shot status text.
            val names = a.bondedDevices?.mapNotNull { it.name }?.distinct()?.take(6) ?: emptyList()
            if (names.isEmpty()) "Bluetooth: no paired devices nearby" else "Bluetooth paired nearby: " + names.joinToString(", ")
        } catch (e: Exception) { "Bluetooth: unavailable (${e.javaClass.simpleName})" }
    }

    fun sendTo(c: Context, to: String) {
        val lines = listOf(
            "Phone status:",
            battery(c),
            connection(c),
            nearbyWifi(c),
            nearbyBluetooth(c),
        )
        smsReply(c, to, lines.joinToString("\n"))
        Status.log(c, "help-status sent")
    }
}
