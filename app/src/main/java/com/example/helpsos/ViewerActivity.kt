package com.example.helpsos

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RectF
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.net.HttpURLConnection
import java.net.URL

/**
 * ViewerActivity: the protected screen for looking at a photo a trusted contact received.
 * What each protection ACTUALLY does:
 *  1 FLAG_SECURE   -> screenshots & screen recording come out BLACK; there are no share/save buttons.
 *  3 Timed reveal  -> the photo shows for REVEAL_S seconds then blanks; shrinks the window a camera has.
 *  + Visible watermark (room code + time) tiled over the photo -> any copy is attributable.
 *  + Invisible watermark (very low-alpha full-image layer) -> best-effort hidden tag. A robust
 *    forensic (DWT/DCT) watermark should be baked server-side; this overlay survives a screenshot
 *    but not necessarily a low-quality off-screen re-photo.
 *  + Anti-record flicker (OFF by default) -> a fast brightness modulation that DEGRADES a VIDEO
 *    filmed by ANOTHER camera. It does NOT stop a still photo, FLAG_SECURE already blocks on-device
 *    recording, and fast flashing can affect photosensitive people -> opt-in, with a warning.
 *
 * The photo itself comes from the room backend (BuildConfig.FUNCTION_URL); until that's set up,
 * use "Preview protections (test image)" from the main screen.
 */
class ViewerActivity : Activity() {
    private val h = Handler(Looper.getMainLooper())
    private lateinit var view: ProtectedImageView
    private var countdown: TextView? = null
    private var revealLeft = 0

    companion object { private const val REVEAL_S = 8 }

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        // 1) screenshots / screen recording -> black
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)

        val room = intent.getStringExtra("room") ?: "----"
        val token = intent.getStringExtra("token")
        val test = intent.getBooleanExtra("test", false)

        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        view = ProtectedImageView(this).apply { watermark = "OffTrack  room:$room  ${now()}" }
        root.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        countdown = TextView(this).apply { setTextColor(Color.WHITE); textSize = 14f; setPadding(32, 32, 32, 32) }
        root.addView(countdown, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END))

        val controls = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(24, 16, 24, 40) }
        val again = Button(this).apply {
            text = "Reveal again"; isAllCaps = false
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { reveal() }
        }
        val flick = Button(this).apply {
            text = "Flicker: OFF"; isAllCaps = false
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                if (!view.flicker) confirmFlicker { view.flicker = true; text = "Flicker: ON" }
                else { view.flicker = false; text = "Flicker: OFF" }
            }
        }
        controls.addView(again); controls.addView(flick)
        root.addView(controls, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))

        setContentView(root)

        if (test) { view.setBitmap(testBitmap()); reveal() } else loadPhoto(room, token)
    }

    private fun now() = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US).format(java.util.Date())

    private fun reveal() {
        view.revealed = true; view.invalidate()
        revealLeft = REVEAL_S
        h.removeCallbacksAndMessages(null)
        val tick = object : Runnable {
            override fun run() {
                if (revealLeft <= 0) {
                    view.revealed = false; view.invalidate(); countdown?.text = "Hidden - tap \"Reveal again\""
                } else {
                    countdown?.text = "Visible for ${revealLeft}s"; revealLeft--; h.postDelayed(this, 1000)
                }
            }
        }
        h.post(tick)
    }

    private fun confirmFlicker(onYes: () -> Unit) {
        AlertDialog.Builder(this)
            .setTitle("Turn on anti-record flicker?")
            .setMessage("This rapidly flickers the screen to spoil a VIDEO filmed by another camera. " +
                "It does NOT stop a still photo, and fast flashing can affect people with photosensitive epilepsy. Turn it on?")
            .setPositiveButton("Turn on") { _, _ -> onYes() }
            .setNegativeButton("Cancel", null).show()
    }

    private fun loadPhoto(room: String, token: String?) {
        if (token.isNullOrBlank() || BuildConfig.FUNCTION_URL.isBlank()) {
            Toast.makeText(this, "No photo source yet - the room backend isn't set up. Use the test preview.", Toast.LENGTH_LONG).show()
            return
        }
        Thread {
            var bmp: Bitmap? = null
            try {
                val base = BuildConfig.FUNCTION_URL.trimEnd('/')
                val cx = URL("$base/viewPhoto?room=$room&t=$token").openConnection() as HttpURLConnection
                cx.connectTimeout = 8000; cx.readTimeout = 15000
                if (cx.responseCode in 200..299) bmp = BitmapFactory.decodeStream(cx.inputStream)
                cx.disconnect()
            } catch (_: Exception) {}
            h.post {
                if (bmp == null) Toast.makeText(this, "Couldn't load - the link may have expired or you're offline.", Toast.LENGTH_LONG).show()
                else { view.setBitmap(bmp!!); reveal() }
            }
        }.start()
    }

    private fun testBitmap(): Bitmap {
        val b = Bitmap.createBitmap(900, 1200, Bitmap.Config.ARGB_8888)
        val c = Canvas(b); val p = Paint(Paint.ANTI_ALIAS_FLAG)
        for (y in 0 until 1200) { p.color = Color.rgb(30 + (y / 8) % 200, 90, 170); c.drawRect(0f, y.toFloat(), 900f, (y + 1).toFloat(), p) }
        p.color = Color.WHITE; p.textSize = 72f; p.textAlign = Paint.Align.CENTER
        c.drawText("TEST PHOTO", 450f, 610f, p)
        p.textSize = 34f; c.drawText("try a screenshot - it goes black", 450f, 680f, p)
        return b
    }

    override fun onPause() { super.onPause(); view.revealed = false; view.invalidate() }  // blank when backgrounded
    override fun onDestroy() { h.removeCallbacksAndMessages(null); super.onDestroy() }
}

/** The photo surface: draws the bitmap, the watermarks, and (optionally) the anti-record flicker. */
class ProtectedImageView(ctx: Context) : View(ctx) {
    private var bmp: Bitmap? = null
    var revealed = false
    var watermark = ""
    var flicker = false
        set(v) { field = v; if (v) startFlicker() else { phase = 0; invalidate() } }

    private var phase = 0
    private val h = Handler(Looper.getMainLooper())
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val wmPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(55, 255, 255, 255); textSize = 34f }
    private val invPaint = Paint().apply { color = Color.argb(3, 128, 128, 128); textSize = 22f }  // ~invisible
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(140, 160, 160, 160); textSize = 40f; textAlign = Paint.Align.CENTER }
    private val darken = PorterDuffColorFilter(Color.argb(45, 0, 0, 0), PorterDuff.Mode.DARKEN)

    fun setBitmap(b: Bitmap) { bmp = b; invalidate() }

    private val flickerRunner = object : Runnable {
        override fun run() {
            if (!flicker) return
            phase = if (phase == 0) 1 else 0
            invalidate(); h.postDelayed(this, 16)  // ~60Hz toggle; mild on a 60/120Hz panel
        }
    }
    private fun startFlicker() { h.removeCallbacks(flickerRunner); h.post(flickerRunner) }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(Color.BLACK)
        val b = bmp
        if (b == null || !revealed) {
            canvas.drawText(if (b == null) "Loading..." else "Hidden - tap \"Reveal again\"", width / 2f, height / 2f, hintPaint)
            return
        }
        val scale = minOf(width.toFloat() / b.width, height.toFloat() / b.height)
        val dw = b.width * scale; val dh = b.height * scale
        val left = (width - dw) / 2; val top = (height - dh) / 2
        paint.colorFilter = if (flicker && phase == 1) darken else null
        canvas.drawBitmap(b, null, RectF(left, top, left + dw, top + dh), paint)

        // invisible watermark: faint, full-image, repeated
        var iy = 24f
        while (iy < height) { canvas.drawText(watermark, 12f, iy, invPaint); iy += 44f }

        // visible watermark: diagonal tiled
        canvas.save(); canvas.rotate(-30f, width / 2f, height / 2f)
        var vy = 0f
        while (vy < height * 1.7f) { canvas.drawText(watermark, -width * 0.3f, vy, wmPaint); vy += 130f }
        canvas.restore()
    }

    override fun onDetachedFromWindow() { h.removeCallbacks(flickerRunner); super.onDetachedFromWindow() }
}
