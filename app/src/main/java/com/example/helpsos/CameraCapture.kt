package com.example.helpsos

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.hardware.camera2.*
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.util.Base64
import java.io.File

/**
 * Takes one silent photo (no viewfinder, no shutter UI) from the back camera
 * when help-cam arrives. A few real limits:
 *  - Needs the CAMERA permission granted in the app beforehand; Android gives
 *    no way to grant it silently after the fact.
 *  - Since Android 12, a green status-bar dot appears whenever the camera is
 *    used. No app, including a device owner, can hide or suppress it - this
 *    is intentional on Google's part, so help-cam can never be fully silent
 *    on a recent phone.
 *  - A plain SMS cannot carry an image. The photo is saved on the phone and,
 *    only if the (currently-off) database connector is switched on, uploaded
 *    so a link can be viewed; otherwise help-cam just confirms "saved".
 */
object CameraCapture {
    fun run(c: Context, to: String) {
        if (c.checkSelfPermission(android.Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            smsReply(c, to, "Photo failed: camera permission not granted on this phone.")
            Status.log(c, "help-cam failed: no CAMERA permission")
            return
        }
        val mgr = c.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val camId = try {
            mgr.cameraIdList.firstOrNull {
                mgr.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
            } ?: mgr.cameraIdList.firstOrNull()
        } catch (e: Exception) { null }
        if (camId == null) { smsReply(c, to, "Photo failed: no camera found."); return }

        val thread = HandlerThread("cam").apply { start() }
        val handler = Handler(thread.looper)
        val reader = ImageReader.newInstance(1280, 960, ImageFormat.JPEG, 1)

        reader.setOnImageAvailableListener({ r ->
            try {
                val img = r.acquireLatestImage() ?: return@setOnImageAvailableListener
                val buf = img.planes[0].buffer
                val bytes = ByteArray(buf.remaining()).also { buf.get(it) }
                img.close()
                // 1) Preferred: upload to this phone's private room and text a short, EXPIRING link.
                //    Nothing is stored on the phone; the raw image never travels by SMS.
                val link = if (PhotoLink.configured() && isOnline(c)) PhotoLink.upload(c, bytes) else null
                if (link != null) {
                    smsReply(c, to, "Photo captured. Open OffTrack > \"View a received photo\".\n" +
                        "Room: ${link.room}\nCode: ${link.token}\n" +
                        "Link (expires ~10 min): ${link.url}")
                    Status.log(c, "help-cam: expiring room link sent")
                } else {
                    // 2) Fallback when offline or the backend isn't set up: MMS + email.
                    MmsSender.send(c, to, bytes)
                    EmailSender.sendPhoto(c, bytes)
                    smsReply(c, to, "Photo captured. Sending by MMS" +
                        (if (Secrets.emailFrom(c).isNotBlank()) " and email." else " (set up email/backend in the app for a reliable copy)."))
                    Status.log(c, "help-cam: sent by MMS/email")
                }
            } catch (e: Exception) {
                Status.log(c, "Photo save failed: ${e.javaClass.simpleName}")
            } finally {
                thread.quitSafely()
            }
        }, handler)

        try {
            mgr.openCamera(camId, object : CameraDevice.StateCallback() {
                override fun onOpened(dev: CameraDevice) {
                    val req = dev.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                        addTarget(reader.surface)
                    }
                    dev.createCaptureSession(listOf(reader.surface), object : CameraCaptureSession.StateCallback() {
                        override fun onConfigured(s: CameraCaptureSession) { s.capture(req.build(), null, handler) }
                        override fun onConfigureFailed(s: CameraCaptureSession) {
                            smsReply(c, to, "Photo failed: camera busy or blocked.")
                        }
                    }, handler)
                }
                override fun onDisconnected(dev: CameraDevice) { dev.close() }
                override fun onError(dev: CameraDevice, err: Int) {
                    smsReply(c, to, "Photo failed: camera error $err.")
                    dev.close()
                }
            }, handler)
        } catch (e: Exception) {
            smsReply(c, to, "Photo failed: ${e.javaClass.simpleName}")
        }
    }

    private fun uploadPhoto(c: Context, jpg: ByteArray) {
        try {
            val b64 = Base64.encodeToString(jpg, Base64.NO_WRAP)
            val cx = java.net.URL("${Config.DB_URL}/photo/${Config.DB_KEY}.json")
                .openConnection() as java.net.HttpURLConnection
            cx.requestMethod = "PUT"; cx.doOutput = true; cx.connectTimeout = 8000
            cx.outputStream.use { it.write("""{"jpg_b64":"$b64","t":${System.currentTimeMillis()}}""".toByteArray()) }
            cx.responseCode; cx.disconnect()
        } catch (e: Exception) { Status.log(c, "Photo upload failed: ${e.javaClass.simpleName}") }
    }
}
