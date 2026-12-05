package com.example.ui.components

import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.dp
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

// Typed chat motion from the "Rivia — sleek UI" design, board "Chat · reply in progress (particle cloud)"
// (Jordan, Dec 5 2026): a message scrolling into the top or bottom edge zone fades out under a soft mask and breaks
// into a few drifting points of light (upward at the top, downward at the bottom). The design's thinking cloud is
// not built here: Jordan wants the orb beside her reply to come apart into it and re-form instead (later).

/** A point of light: a soft halo (the design's 0 0 5px white box-shadow) under a solid core. */
private fun DrawScope.glowDot(center: Offset, coreRadius: Float, alpha: Float) {
  if (alpha <= 0.003f) return
  val halo = coreRadius * 3.6f
  drawCircle(
    brush =
      Brush.radialGradient(
        colors = listOf(Color.White.copy(alpha = 0.55f * alpha), Color.Transparent),
        center = center,
        radius = halo,
      ),
    radius = halo,
    center = center,
  )
  drawCircle(Color.White.copy(alpha = alpha), radius = coreRadius, center = center)
}

/**
 * Where messages start dissolving, in root (window) pixels: [topPx] just under the top bar, [bottomPx] just above the
 * message bar. NaN until the chat list has been laid out, which leaves every message drawn normally.
 */
@Stable
class ChatEdgeZones {
  var topPx by mutableFloatStateOf(Float.NaN)
  var bottomPx by mutableFloatStateOf(Float.NaN)
}

/** The chat list provides its zones; message bubbles read them. Null (default) turns the effect off. */
val LocalChatEdgeZones = compositionLocalOf<ChatEdgeZones?> { null }

/** One drifting point for a dissolving message: where it sits (0..1 of the message), how big, how far it travels. */
private class DissolveDot(
  val px: Float,
  val py: Float,
  val radiusDp: Float,
  val alpha: Float,
  val dxDp: Float,
  val dyDp: Float,
)

private const val DISSOLVE_DOTS = 34
private const val DISSOLVE_FADE_DP = 36f

/**
 * Fades this message out as it scrolls past the top or bottom edge zone and lets a few points of light drift off it
 * (the design's scroll effect). Only position and drawing change: layout, touch and text selection are untouched.
 * Reads the zones from [LocalChatEdgeZones]; [seed] keeps each message's points the same from frame to frame.
 */
fun Modifier.dissolveAtEdges(seed: Int, enabled: Boolean = true): Modifier =
  if (!enabled) this
  else
    composed {
      val zones = LocalChatEdgeZones.current ?: return@composed this
      val dots =
        remember(seed) {
          val r = Random(seed)
          List(DISSOLVE_DOTS) {
            DissolveDot(
              px = r.nextFloat(),
              py = r.nextFloat(),
              radiusDp = 0.65f + r.nextFloat() * 0.45f,
              alpha = 0.5f + r.nextFloat() * 0.45f,
              dxDp = (r.nextFloat() - 0.45f) * 44f,
              dyDp = 35f + r.nextFloat() * 45f,
            )
          }
        }
      val topInRoot = remember { mutableFloatStateOf(Float.NaN) }
      this.onGloballyPositioned { topInRoot.floatValue = it.positionInRoot().y }
        .drawWithContent {
          val zoneTop = zones.topPx
          val zoneBottom = zones.bottomPx
          val y0 = topInRoot.floatValue
          if (zoneTop.isNaN() || zoneBottom.isNaN() || y0.isNaN()) {
            drawContent()
            return@drawWithContent
          }
          val h = max(1f, size.height)
          val y1 = y0 + h
          val fade = DISSOLVE_FADE_DP.dp.toPx()
          var gone = 0f // how far the message has passed the zone, 0..1
          var dir = -1f // -1 drifts up (top edge), 1 drifts down (bottom edge)
          val mask: Brush? =
            when {
              y0 < zoneTop + fade -> {
                if (y0 < zoneTop) gone = min(1f, (zoneTop - y0) / h)
                val c = zoneTop - y0 // the zone line, in this message's own coordinates
                Brush.verticalGradient(listOf(Color.Transparent, Color.Black), startY = c, endY = c + fade)
              }
              y1 > zoneBottom - fade -> {
                if (y1 > zoneBottom) gone = min(1f, (y1 - zoneBottom) / h)
                dir = 1f
                val c = zoneBottom - y0
                Brush.verticalGradient(listOf(Color.Black, Color.Transparent), startY = c - fade, endY = c)
              }
              else -> null
            }
          if (mask == null) {
            drawContent()
            return@drawWithContent
          }
          val canvas = drawContext.canvas
          canvas.saveLayer(Rect(0f, 0f, size.width, size.height), Paint())
          drawContent()
          drawRect(brush = mask, blendMode = BlendMode.DstIn)
          canvas.restore()
          if (gone <= 0f) return@drawWithContent
          val leavingFromBottom = if (dir > 0f) 1f else 0f
          for (d in dots) {
            // The points nearest the zone go first, as in the design: g = gone - py (top), gone - (1 - py) (bottom)
            val g = gone - d.py + leavingFromBottom * (2f * d.py - 1f)
            val lp = (g * 2.2f).coerceIn(0f, 1f)
            val a = d.alpha * min(lp * 8f, (1f - lp) * 1.5f)
            if (a <= 0f) continue
            val c =
              Offset(
                d.px * size.width + (d.dxDp * lp).dp.toPx(),
                d.py * h + (d.dyDp * dir * lp).dp.toPx(),
              )
            glowDot(c, d.radiusDp.dp.toPx(), a.coerceAtMost(1f))
          }
        }
    }
