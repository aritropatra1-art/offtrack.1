package com.example.helpsos

import android.content.Context
import java.util.Properties
import javax.activation.DataHandler
import javax.mail.Authenticator
import javax.mail.Message
import javax.mail.PasswordAuthentication
import javax.mail.Session
import javax.mail.Transport
import javax.mail.internet.InternetAddress
import javax.mail.internet.MimeBodyPart
import javax.mail.internet.MimeMessage
import javax.mail.internet.MimeMultipart
import javax.mail.util.ByteArrayDataSource

/**
 * Emails a captured photo to the owner's address over the internet (reliable, unlike MMS).
 * Owner sets in the app: a sender Gmail + a Gmail APP PASSWORD (16 chars, needs 2-Step Verification),
 * and a recipient (blank = the same Gmail). A normal password won't work. Needs internet.
 */
object EmailSender {
    fun sendPhoto(c: Context, jpeg: ByteArray) {
        val from = Secrets.emailFrom(c); val pw = Secrets.emailPw(c); val to = Secrets.emailTo(c).ifBlank { from }
        if (from.isBlank() || pw.isBlank()) { Status.log(c, "Email not set up (no sender/app-password)"); return }
        if (!isOnline(c)) { Status.log(c, "Email skipped: phone is offline"); return }
        Thread {
            try {
                val props = Properties().apply {
                    put("mail.smtp.auth", "true")
                    put("mail.smtp.starttls.enable", "true")
                    put("mail.smtp.host", "smtp.gmail.com")
                    put("mail.smtp.port", "587")
                    put("mail.smtp.connectiontimeout", "15000")
                    put("mail.smtp.timeout", "15000")
                }
                val session = Session.getInstance(props, object : Authenticator() {
                    override fun getPasswordAuthentication() = PasswordAuthentication(from, pw.replace(" ", ""))
                })
                val msg = MimeMessage(session).apply {
                    setFrom(InternetAddress(from))
                    addRecipient(Message.RecipientType.TO, InternetAddress(to))
                    subject = "OffTrack photo"
                }
                val text = MimeBodyPart().apply { setText("Photo captured by OffTrack on the lost phone.") }
                val img = MimeBodyPart().apply {
                    dataHandler = DataHandler(ByteArrayDataSource(jpeg, "image/jpeg"))
                    fileName = "offtrack.jpg"
                }
                msg.setContent(MimeMultipart().apply { addBodyPart(text); addBodyPart(img) })
                Transport.send(msg)
                Status.log(c, "Photo emailed to $to")
            } catch (e: Exception) {
                Status.log(c, "Email failed: ${e.javaClass.simpleName} ${e.message}")
            }
        }.start()
    }
}
