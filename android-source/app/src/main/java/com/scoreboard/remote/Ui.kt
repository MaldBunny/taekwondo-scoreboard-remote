package com.scoreboard.remote

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Dark background with a red glow on the left and a blue glow on the right (works on every Android version). */
class GlowBackground : Drawable() {
    private val base = Paint().apply { color = Color.parseColor("#0D0E13") }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun draw(canvas: Canvas) {
        val b = bounds
        canvas.drawRect(b, base)
        val r = maxOf(b.width(), b.height()) * 0.55f
        glow(canvas, b.left + b.width() * 0.16f, b.top + b.height() * 0.62f, r, 0xE6D63031.toInt())
        glow(canvas, b.left + b.width() * 0.84f, b.top + b.height() * 0.38f, r, 0xE61E78E6.toInt())
        glow(canvas, b.left + b.width() * 0.50f, b.top + b.height() * 1.10f, r * 0.8f, 0x597850DC)
    }

    private fun glow(c: Canvas, x: Float, y: Float, r: Float, color: Int) {
        glowPaint.shader = RadialGradient(x, y, r, color, color and 0x00FFFFFF, Shader.TileMode.CLAMP)
        c.drawCircle(x, y, r, glowPaint)
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.OPAQUE
}

fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

@Suppress("DEPRECATION")
fun Activity.goImmersive() {
    window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        or View.SYSTEM_UI_FLAG_FULLSCREEN
        or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
        or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
        or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN)
}

object Prefs {
    private fun p(c: Context) = c.getSharedPreferences("settings", Context.MODE_PRIVATE)
    fun vibrate(c: Context) = p(c).getBoolean("vibrate", true)
    fun setVibrate(c: Context, on: Boolean) = p(c).edit().putBoolean("vibrate", on).apply()
}

@Suppress("DEPRECATION")
fun Context.tapBuzz() {
    if (!Prefs.vibrate(this)) return
    val v = getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator ?: return
    if (!v.hasVibrator()) return
    try {
        v.vibrate(VibrationEffect.createOneShot(25, VibrationEffect.DEFAULT_AMPLITUDE))
    } catch (_: Exception) {
    }
}

fun Context.glassDialog(layout: Int, widthDp: Int): Dialog {
    val d = Dialog(this, R.style.GlassDialog)
    d.setContentView(layout)
    d.window?.let { w ->
        w.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        val maxW = resources.displayMetrics.widthPixels - dp(32)
        w.setLayout(minOf(dp(widthDp), maxW), ViewGroup.LayoutParams.WRAP_CONTENT)
    }
    return d
}

fun Activity.confirm(title: String, message: String, okText: String, danger: Boolean, onOk: () -> Unit) {
    val d = glassDialog(R.layout.dialog_confirm, 440)
    d.findViewById<TextView>(R.id.title).text = title
    d.findViewById<TextView>(R.id.message).text = message
    d.findViewById<ImageView>(R.id.icon).visibility = if (danger) View.VISIBLE else View.GONE
    if (danger) d.findViewById<View>(R.id.box).setBackgroundResource(R.drawable.dialog_bg_danger)
    val ok = d.findViewById<TextView>(R.id.ok)
    ok.text = okText
    if (danger) {
        ok.setBackgroundResource(R.drawable.danger_button)
        ok.setTextColor(Color.WHITE)
    }
    d.findViewById<View>(R.id.cancel).setOnClickListener { d.dismiss() }
    ok.setOnClickListener { d.dismiss(); onOk() }
    d.show()
}

fun dot(color: Int): GradientDrawable = GradientDrawable().apply {
    shape = GradientDrawable.OVAL
    setColor(color)
}

/** Colour and words for the connection status pill. */
fun statusLook(s: BleServer.Status): Pair<String, Int> = when (s) {
    BleServer.Status.LIVE -> "Connected — scores live" to Color.parseColor("#3DDC84")
    BleServer.Status.CONNECTING -> "Connecting…" to Color.parseColor("#FFC107")
    BleServer.Status.WAITING -> "Waiting for scoreboard…" to Color.parseColor("#FFC107")
    BleServer.Status.OFF -> "Bluetooth is off — tap to turn on" to Color.parseColor("#FF6B6B")
    BleServer.Status.NO_PERMISSION -> "Bluetooth permission needed — tap" to Color.parseColor("#FF6B6B")
    BleServer.Status.UNAVAILABLE -> "Bluetooth not available" to Color.parseColor("#FF6B6B")
    BleServer.Status.FAILED -> "Bluetooth couldn't start — tap to retry" to Color.parseColor("#FF6B6B")
}

fun shortStatus(s: BleServer.Status): String = when (s) {
    BleServer.Status.LIVE -> "Connected"
    BleServer.Status.CONNECTING -> "Connecting"
    BleServer.Status.WAITING -> "Waiting"
    BleServer.Status.OFF -> "Bluetooth off"
    BleServer.Status.NO_PERMISSION -> "No permission"
    BleServer.Status.UNAVAILABLE -> "Not available"
    BleServer.Status.FAILED -> "Couldn't start"
}

fun listDate(t: Long): String = SimpleDateFormat("d MMM yyyy, HH:mm", Locale.ENGLISH).format(Date(t))
fun shortDate(t: Long): String = SimpleDateFormat("d MMM, HH:mm", Locale.ENGLISH).format(Date(t))
fun scoreText(r: Int, b: Int) = "$r – $b"
