package com.example.helpsos

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper

/**
 * help-nearby: an active "radar" of nearby Wi-Fi access points and Bluetooth devices
 * WITH signal strength (RSSI), to find the phone at close range where GPS is useless
 * (indoors, a mall, a specific room). It scans for [SCAN_MS], then texts a list sorted
 * by signal: stronger = closer. Walk around and watch the dBm climb — a hot/cold finder.
 *
 * Difference from help-status: that one reads cached Wi-Fi + already-paired BT quickly;
 * this triggers a FRESH Wi-Fi scan and a Bluetooth classic discovery + BLE scan and reports RSSI.
 *
 * Real Android limits (not bugs):
 *  - Wi-Fi scans are throttled (~4 per 2 min); a fresh scan may fall back to the cached one.
 *  - BT discovery needs BLUETOOTH_SCAN; reading a device NAME needs BLUETOOTH_CONNECT.
 *  - Both Wi-Fi scan results and BT discovery only return data when Location is ON (Android 10+).
 *  - RSSI -> distance is rough (walls/body/orientation swing it), so it's good for
 *    "closer/farther", not exact metres.
 */
object NearbyScan {
    private const val SCAN_MS = 12_000L
    private val h = Handler(Looper.getMainLooper())

    private fun hasLoc(c: Context) =
        c.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun hasBtScan(c: Context) =
        Build.VERSION.SDK_INT < 31 ||
            c.checkSelfPermission(android.Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    fun run(c: Context, to: String) {
        if (!hasLoc(c)) { smsReply(c, to, "Nearby radar needs Location permission (grant it in the app)."); return }
        // Scans return nothing with Location services off; try to switch it on (works with the adb/device-owner setup).
        if (!locationOn(c)) enableLocation(c)
        val locOff = !locationOn(c)

        val app = c.applicationContext
        val wifi = HashMap<String, Pair<String, Int>>()   // key -> (label, rssi dBm)
        val bt = HashMap<String, Pair<String, Int>>()      // addr -> (label, rssi dBm; -127 = unknown)

        // ---------- Wi-Fi ----------
        val wm = app.getSystemService(Context.WIFI_SERVICE) as WifiManager
        // Best effort: switch the radios on so the scan has something to see.
        // Silent only as Device Owner (Wi-Fi), or pre-Android-13 / Device Owner (Bluetooth); otherwise ignored.
        try { @Suppress("DEPRECATION") if (!wm.isWifiEnabled) wm.isWifiEnabled = true } catch (_: Exception) {}
        try { @Suppress("DEPRECATION") BluetoothAdapter.getDefaultAdapter()?.let { if (!it.isEnabled) it.enable() } } catch (_: Exception) {}
        fun harvestWifi() {
            try {
                for (r in wm.scanResults) {
                    val name = r.SSID?.takeIf { it.isNotBlank() } ?: "(hidden)"
                    wifi[r.BSSID ?: name] = name to r.level
                }
            } catch (_: Exception) {}
        }
        val wifiRx = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, i: Intent) { harvestWifi() }
        }
        try { app.registerReceiver(wifiRx, IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION)) } catch (_: Exception) {}
        try { @Suppress("DEPRECATION") wm.startScan() } catch (_: Exception) {}
        harvestWifi()   // seed from whatever is already cached

        // ---------- Bluetooth: classic discovery + BLE ----------
        val adapter = try { BluetoothAdapter.getDefaultAdapter() } catch (_: Exception) { null }
        var btRx: BroadcastReceiver? = null
        var leCb: ScanCallback? = null
        var leScanning = false
        if (adapter != null && adapter.isEnabled && hasBtScan(c)) {
            btRx = object : BroadcastReceiver() {
                override fun onReceive(ctx: Context, i: Intent) {
                    if (i.action != BluetoothDevice.ACTION_FOUND) return
                    val d: BluetoothDevice? =
                        if (Build.VERSION.SDK_INT >= 33)
                            i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                        else @Suppress("DEPRECATION") i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                    val addr = d?.address ?: return
                    val rssi = i.getShortExtra(BluetoothDevice.EXTRA_RSSI, Short.MIN_VALUE).toInt()
                    val name = try { d.name } catch (_: Exception) { null } ?: "(unnamed)"
                    if (rssi != Short.MIN_VALUE.toInt()) bt[addr] = name to rssi
                    else if (addr !in bt) bt[addr] = name to -127
                }
            }
            try { app.registerReceiver(btRx, IntentFilter(BluetoothDevice.ACTION_FOUND)) } catch (_: Exception) {}
            try { adapter.startDiscovery() } catch (_: Exception) {}
            try {
                val scanner = adapter.bluetoothLeScanner
                leCb = object : ScanCallback() {
                    override fun onScanResult(type: Int, r: ScanResult) {
                        val addr = r.device?.address ?: return
                        val name = (try { r.device?.name } catch (_: Exception) { null })
                            ?: r.scanRecord?.deviceName ?: "(BLE)"
                        bt[addr] = name to r.rssi
                    }
                }
                scanner?.startScan(leCb); leScanning = true
            } catch (_: Exception) {}
        }

        Status.log(c, "help-nearby: scanning ${SCAN_MS / 1000}s")
        h.postDelayed({
            try { app.unregisterReceiver(wifiRx) } catch (_: Exception) {}
            harvestWifi()
            if (btRx != null) try { app.unregisterReceiver(btRx) } catch (_: Exception) {}
            if (adapter != null && hasBtScan(c)) {
                try { adapter.cancelDiscovery() } catch (_: Exception) {}
                if (leScanning) try { adapter.bluetoothLeScanner?.stopScan(leCb) } catch (_: Exception) {}
            }
            sendReport(c, to, wifi, bt, adapter, locOff)
        }, SCAN_MS)
    }

    /** Rough signal -> proximity words; dBm is higher (closer to 0) when nearer. */
    private fun bars(rssi: Int): String = when {
        rssi >= -55 -> "very close"
        rssi >= -67 -> "near"
        rssi >= -78 -> "mid"
        rssi >= -88 -> "far"
        else -> "faint"
    }

    private fun sendReport(
        c: Context, to: String,
        wifi: Map<String, Pair<String, Int>>,
        bt: Map<String, Pair<String, Int>>,
        adapter: BluetoothAdapter?, locOff: Boolean
    ) {
        val sb = StringBuilder("Nearby radar (stronger signal = closer):\n")
        val w = wifi.values.sortedByDescending { it.second }.take(6)
        if (w.isEmpty()) sb.append("Wi-Fi: none found\n")
        else { sb.append("Wi-Fi:\n"); for ((n, r) in w) sb.append("  $n  ${r}dBm (${bars(r)})\n") }

        val b = bt.values.sortedByDescending { it.second }.take(6)
        when {
            adapter == null -> sb.append("BT: not supported\n")
            !adapter.isEnabled -> sb.append("BT: off\n")
            b.isEmpty() -> sb.append("BT: none found\n")
            else -> {
                sb.append("BT:\n")
                for ((n, r) in b) sb.append("  $n  ${if (r <= -127) "signal ?" else "${r}dBm (${bars(r)})"}\n")
            }
        }
        if (locOff) sb.append("(Location was OFF - results may be empty; needs Location ON.)")
        smsReply(c, to, sb.toString().trimEnd())
        Status.log(c, "help-nearby sent: ${w.size} wifi, ${b.size} bt")
    }
}
