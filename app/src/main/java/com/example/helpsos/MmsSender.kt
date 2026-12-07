package com.example.helpsos

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.telephony.SmsManager
import androidx.core.content.FileProvider
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Sends a captured photo as an MMS to a trusted number. This is the ONLY way a photo can travel
 * over the cellular network (SMS is text-only; WhatsApp has no send API). It is best-effort and
 * commonly fails: it needs MMS enabled on the SIM and a configured MMS APN, costs per message,
 * and some carriers/eSIMs don't support programmatic MMS at all. Every outcome is written to the log.
 */
object MmsSender {
    const val SENT_ACTION = "com.example.helpsos.MMS_SENT"

    fun send(c: Context, to: String, jpeg: ByteArray) {
        try {
            val pdu = buildSendReq(to, jpeg)
            val dir = File(c.cacheDir, "mms").apply { mkdirs() }
            val f = File(dir, "m_${System.currentTimeMillis()}.pdu")
            f.writeBytes(pdu)
            val uri = FileProvider.getUriForFile(c, "${c.packageName}.fileprovider", f)
            val sent = PendingIntent.getBroadcast(
                c, (System.currentTimeMillis() and 0xffff).toInt(),
                Intent(SENT_ACTION).setPackage(c.packageName),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val sms = if (Build.VERSION.SDK_INT >= 31) c.getSystemService(SmsManager::class.java)
                      else @Suppress("DEPRECATION") SmsManager.getDefault()
            sms.sendMultimediaMessage(c, uri, null, null, sent)
            Status.log(c, "MMS queued to $to (${jpeg.size / 1024} KB) - delivery depends on carrier")
        } catch (e: Exception) {
            Status.log(c, "MMS failed: ${e.javaClass.simpleName} ${e.message}")
        }
    }

    // ---- minimal M-Send.req (WAP-209 MMS encapsulation), one image/jpeg part ----

    private fun buildSendReq(to: String, jpeg: ByteArray): ByteArray {
        val h = ByteArrayOutputStream()
        h.write(0x8C); h.write(0x80)                                  // message-type = m-send-req
        h.write(0x98); writeTextString(h, "T" + java.lang.Long.toHexString(System.currentTimeMillis())) // transaction-id
        h.write(0x8D); h.write(0x92)                                  // MMS version 1.2
        h.write(0x89); h.write(0x01); h.write(0x81)                   // From = insert-address-token
        h.write(0x97); writeTextString(h, to.filter { it == '+' || it.isDigit() } + "/TYPE=PLMN")       // To
        h.write(0x84); h.write(0xA3)                                  // Content-Type = multipart.mixed

        val body = ByteArrayOutputStream()
        writeUintvar(body, 1)                                         // one part
        val partHeaders = ByteArrayOutputStream()
        partHeaders.write(0x9E)                                       // content-type image/jpeg
        partHeaders.write(0x8E); writeTextString(partHeaders, "offtrack.jpg") // Content-Location
        writeUintvar(body, partHeaders.size())
        writeUintvar(body, jpeg.size)
        body.write(partHeaders.toByteArray())
        body.write(jpeg)

        val out = ByteArrayOutputStream()
        out.write(h.toByteArray())
        out.write(body.toByteArray())
        return out.toByteArray()
    }

    private fun writeTextString(o: ByteArrayOutputStream, s: String) {
        val b = s.toByteArray(Charsets.ISO_8859_1)
        if (b.isNotEmpty() && (b[0].toInt() and 0x80) != 0) o.write(0x7F)
        o.write(b); o.write(0x00)
    }

    private fun writeUintvar(o: ByteArrayOutputStream, value: Int) {
        var v = value
        if (v == 0) { o.write(0); return }
        val bytes = ArrayList<Int>()
        while (v > 0) { bytes.add(0, v and 0x7F); v = v ushr 7 }
        for (i in 0 until bytes.size - 1) o.write(bytes[i] or 0x80)
        o.write(bytes[bytes.size - 1])
    }
}
