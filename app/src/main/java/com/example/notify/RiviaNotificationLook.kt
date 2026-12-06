package com.example.notify

import android.app.Notification
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.drawable.Icon
import androidx.core.app.NotificationCompat
import com.example.R
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Dec 6 (Jordan: "update the notifications to match rivias current ui theme including the orb"): every Rivia
 * notification uses the particle-sphere icon, her near-black, and a picture of her sparkling orb (the same look as the
 * orb beside her replies: white particles on black, brighter in front, a soft glow at the centre).
 */
object RiviaNotificationLook {
  /** Her surface black (RiviaSurface1); colorized notifications (her voice, Live) use it as their background. */
  const val COLOR: Int = 0xFF0E0E0E.toInt()

  @Volatile private var cachedOrb: Bitmap? = null

  /** Her orb, drawn once: a sphere of particles on black, 512 px square. */
  fun orb(context: Context): Bitmap = cachedOrb ?: render(512).also { cachedOrb = it }

  fun orbIcon(context: Context): Icon = Icon.createWithBitmap(orb(context))

  /** Her look on a compat notification: the orb icon, the orb picture, her black. */
  fun applyTo(builder: NotificationCompat.Builder, context: Context): NotificationCompat.Builder =
    builder.setSmallIcon(R.drawable.ic_notification_orb).setLargeIcon(orb(context)).setColor(COLOR)

  /** Her look on a platform notification (media style). */
  fun applyTo(builder: Notification.Builder, context: Context): Notification.Builder =
    builder.setSmallIcon(R.drawable.ic_notification_orb).setLargeIcon(orbIcon(context)).setColor(COLOR)

  /** The orb: [size] px square, 260 particles on a slowly tilted sphere, front ones larger and brighter. */
  fun render(size: Int): Bitmap {
    val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val c = Canvas(bmp)
    val s = size.toFloat()
    val cx = s / 2f
    val cy = s / 2f
    c.drawColor(Color.BLACK)
    val bg = Paint(Paint.ANTI_ALIAS_FLAG)
    bg.shader = RadialGradient(cx, cy, s * 0.62f, intArrayOf(0xFF161616.toInt(), 0xFF0A0A0A.toInt(), Color.BLACK),
      floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
    c.drawRect(0f, 0f, s, s, bg)
    val glow = Paint(Paint.ANTI_ALIAS_FLAG)
    glow.shader = RadialGradient(cx, cy, s * 0.36f, intArrayOf(0x30FFFFFF, 0x0CFFFFFF, 0x00FFFFFF),
      floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
    c.drawCircle(cx, cy, s * 0.36f, glow)

    val radius = s * 0.30f
    val n = 260
    val golden = PI * (3.0 - sqrt(5.0))
    val tilt = 0.42
    val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    // back to front, so nearer particles draw over farther ones
    val pts = (0 until n).map { i ->
      val y = 1.0 - 2.0 * (i + 0.5) / n
      val r = sqrt(1.0 - y * y)
      val th = golden * i
      val x = cos(th) * r
      val z = sin(th) * r
      // tilt toward the viewer a little, like the orb beside her replies
      val y2 = y * cos(tilt) - z * sin(tilt)
      val z2 = y * sin(tilt) + z * cos(tilt)
      Triple(x, y2, z2)
    }.sortedBy { it.third }
    for ((i, p) in pts.withIndex()) {
      val (x, y, z) = p
      val front = ((z + 1.0) / 2.0).toFloat() // 0 back .. 1 front
      val sparkle = if ((i * 7919) % 11 == 0) 1.6f else 1f
      val pr = s * (0.0030f + 0.0050f * front) * sparkle
      val alpha = (0.16f + 0.80f * front * front).coerceIn(0f, 1f)
      val px = cx + (x * radius).toFloat()
      val py = cy + (y * radius).toFloat()
      dot.alpha = (alpha * 38).toInt()
      c.drawCircle(px, py, pr * 1.8f, dot)
      dot.alpha = (alpha * 255).toInt()
      c.drawCircle(px, py, pr, dot)
    }
    return bmp
  }

  /** For tests: how bright the centre is against a corner (the orb shows; the corners stay black). */
  internal fun centreVsCorner(bmp: Bitmap): Pair<Float, Float> {
    fun lum(x: Int, y: Int): Float {
      val p = bmp.getPixel(x, y)
      return (Color.red(p) + Color.green(p) + Color.blue(p)) / 765f
    }
    val w = bmp.width
    var centre = 0f
    val r = (w * 0.30f).toInt()
    var count = 0
    var a = 0.0
    while (a < 2 * PI) {
      for (k in 1..6) {
        centre = maxOf(centre, lum(w / 2 + (cos(a) * r * k / 6).toInt(), w / 2 + (sin(a) * r * k / 6).toInt()))
      }
      a += 0.05
      count++
    }
    return centre to lum(2, 2)
  }

}
