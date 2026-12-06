package com.example.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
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

// ---------------------------------------------------------------------------------------------------------------------
// Her orb as particles (Jordan, Dec 5: "The orb thats currently there needs to be replaced by an orb made out of
// particles that are sparkling"; and earlier: "They come apart and from the wavy "thinking" particles and when she is
// done thinking they will return to the small orb next to her chat").
//   - Idle: a small sphere of white points, slowly turning, each one twinkling on its own beat with an occasional sparkle.
//   - Thinking (her reply has no words yet): the points peel off one after another and fly into a wave of glowing dots
//     where her text will appear (the design's "reply in progress" cloud), bobbing out of step, tallest in the middle.
//   - Done thinking (words arrive): they fly back and the sphere closes up again.
//   - Speaking (read aloud): the sphere breathes and sparkles a little brighter.
// With system animations off it's a still sphere and never comes apart.

/**
 * Her temperament for the particles, [t] -1 loose (light, casual) .. +1 tight (serious, analytical), from the style the
 * tablet chose for her latest reply (Dec 5, Rivia's idea: "It communicates temperament through how the sphere holds
 * itself together rather than treating it like an indicator light"). 0 leaves every particle as it was.
 */
@androidx.compose.runtime.Immutable
data class RiviaMood(val t: Float = 0f)

/** Provided at the app root (MoodLine.temperament); her reply orbs read it. */
val LocalRiviaMood = compositionLocalOf { RiviaMood() }

/** One point of the orb: its place on the sphere, its own twinkle, and its place in the thinking wave. */
private class OrbPoint(
  val x: Float,
  val y: Float,
  val z: Float,
  val twinkleSpeed: Float,
  val twinklePhase: Float,
  val sparkleSpeed: Float,
  val sparklePhase: Float,
  val waveX: Float,
  val waveAmp: Float,
  val waveDur: Float,
  val waveDelay: Float,
  val waveAlpha: Float,
  val order: Float,
)

private const val ORB_POINTS = 56
private const val WAVE_W = 148f // dp, the design's 150 dp cloud less one dot
private const val WAVE_CENTER_Y = 17f // dp from the top of the 34 dp cloud
private const val ORB_TURN_S = 14f // one full turn of the sphere

private fun orbPoints(): List<OrbPoint> {
  val rnd = Random(11)
  val golden = (PI * (3.0 - sqrt(5.0))).toFloat()
  return List(ORB_POINTS) { i ->
    // Fibonacci sphere: evenly spread points
    val y = 1f - 2f * (i + 0.5f) / ORB_POINTS
    val r = sqrt(1f - y * y)
    val t = golden * i
    val env = sin(PI * i / (ORB_POINTS - 1)).toFloat()
    OrbPoint(
      x = cos(t) * r,
      y = y,
      z = sin(t) * r,
      twinkleSpeed = 0.35f + rnd.nextFloat() * 0.6f,
      twinklePhase = rnd.nextFloat(),
      sparkleSpeed = 0.12f + rnd.nextFloat() * 0.2f,
      sparklePhase = rnd.nextFloat(),
      waveX = i * (WAVE_W / (ORB_POINTS - 1)),
      waveAmp = 1.5f + env * 10f * (0.6f + rnd.nextFloat() * 0.4f),
      waveDur = 0.9f + rnd.nextFloat() * 0.3f,
      waveDelay = -i * 0.045f,
      waveAlpha = 0.45f + env * 0.55f,
      order = i / (ORB_POINTS - 1f),
    )
  }
}

/**
 * Rivia's orb beside her reply, made of sparkling particles.
 * [thinking]: her reply has no words yet, so the points fly into the wave; they return when it turns false.
 * [waveOffset]: where the wave's 150 x 34 dp box starts, relative to this orb's top-left, in px (the reply bubble
 * measures the free space where her text will appear). Null keeps the points in the sphere.
 * [speaking]: she's reading this reply aloud.
 */
@Composable
fun RiviaParticleOrb(
  thinking: Boolean,
  speaking: Boolean,
  waveOffset: Offset?,
  modifier: Modifier = Modifier,
  size: Dp = 28.dp,
  removeAnimations: Boolean = false,
  /** Dec 5: true once every point is back at rest in the sphere (false while any is out in the wave or flying). */
  onResting: (Boolean) -> Unit = {},
) {
  val points = remember { orbPoints() }
  // Dec 5: her temperament sets how the orb holds itself: tight draws it in, steady, barely twinkling, breathing less;
  // loose relaxes it, each point floating and drifting, the spin turning irregular. No brightness or speed changes.
  val mood = LocalRiviaMood.current
  val temper by animateFloatAsState(mood.t.coerceIn(-1f, 1f), tween(if (removeAnimations) 0 else 1500), label = "temperament")
  val seconds by
    produceState(0f, removeAnimations) {
      if (removeAnimations) return@produceState
      // an endless animation: test screens pause these (InfiniteAnimationPolicy) instead of waiting forever
      val start = withInfiniteAnimationFrameNanos { it }
      while (true) withInfiniteAnimationFrameNanos { value = (it - start) / 1_000_000_000f }
    }
  val tight = temper.coerceAtLeast(0f)
  val loose = (-temper).coerceAtLeast(0f)
  // Remember the last place the wave had, so the points can fly back from there after the space is gone
  val lastWave = remember { mutableStateOf<Offset?>(null) }
  if (waveOffset != null) lastWave.value = waveOffset
  val apart by
    animateFloatAsState(
      targetValue = if (thinking && waveOffset != null && !removeAnimations) 1f else 0f,
      animationSpec =
        tween(
          durationMillis = if (removeAnimations) 0 else 900,
          easing = LinearEasing,
        ),
      label = "orb apart",
    )
  val resting by remember { androidx.compose.runtime.derivedStateOf { apart <= 0.001f } }
  androidx.compose.runtime.LaunchedEffect(resting) { onResting(resting) }
  val label = if (thinking) "Rivia is working on a reply" else "Rivia"
  Canvas(
    modifier.size(size).semantics {
      contentDescription = label
      if (thinking) liveRegion = LiveRegionMode.Polite
    }
  ) {
    val cx = this.size.width / 2f
    val cy = this.size.height / 2f
    val breathe =
      if (speaking && !removeAnimations) 1f + 0.08f * (1f - 0.6f * tight) * sin(2f * PI.toFloat() * seconds * 1.6f) else 1f
    val radius = this.size.minDimension * 0.40f * breathe * (1f - 0.08f * tight + 0.05f * loose)
    // loose: irregular spin (the angle wanders ahead and back on two slow, unrelated waves); tight: steady
    val wander = if (removeAnimations) 0f else loose * 0.9f * sin(seconds * 0.41f) * sin(seconds * 0.17f + 1.3f)
    val turn = if (removeAnimations) 0.6f else 2f * PI.toFloat() * seconds / ORB_TURN_S + wander
    val cosT = cos(turn)
    val sinT = sin(turn)
    val tilt = 0.38f
    val cosX = cos(tilt)
    val sinX = sin(tilt)
    val wave = lastWave.value
    for (p in points) {
      // on the sphere: turn around the vertical axis, tilt toward the viewer, project
      val rx = p.x * cosT + p.z * sinT
      val rz0 = -p.x * sinT + p.z * cosT
      val ry = p.y * cosX - rz0 * sinX
      val rz = p.y * sinX + rz0 * cosX
      val front = (rz + 1f) / 2f // 0 back .. 1 front
      // loose: each point floats in and out and drifts a little, on its own slow beat
      val beat = 0.22f + (p.order * 7.3f % 1f) * 0.33f
      val float = if (loose > 0.01f && !removeAnimations) 1f + loose * 0.12f * sin(seconds * beat + p.order * 97f) else 1f
      val drift = if (loose > 0.01f && !removeAnimations) loose * radius * 0.10f else 0f
      val sx = cx + rx * radius * float + drift * sin(seconds * beat * 0.8f + p.order * 41f)
      val sy = cy + ry * radius * float + drift * cos(seconds * beat * 0.7f + p.order * 53f)
      val twinkle =
        if (removeAnimations) 0.8f
        else 0.55f + 0.45f * (1f - 0.6f * tight) * sin(2f * PI.toFloat() * (seconds * p.twinkleSpeed + p.twinklePhase))
      val sparkle =
        if (removeAnimations) 0f
        else {
          val s = sin(2f * PI.toFloat() * (seconds * p.sparkleSpeed + p.sparklePhase)).coerceAtLeast(0f)
          s * s * s * s * s * s * s * s * s * s * s * s // a short, sharp flash now and then
        }
      val glowBoost = if (speaking) 1.15f else 1f
      val sphereAlpha = ((0.30f + 0.70f * front) * twinkle * glowBoost + sparkle * 0.6f * (1f - 0.6f * tight)).coerceIn(0f, 1f)
      val sphereCore = (0.55f + 0.45f * front) * (1f + sparkle * 0.9f) * 0.75f
      // each point leaves in turn: the first ones go as soon as she starts, the last a little later
      val mine = ((apart * 1.6f) - p.order * 0.6f).coerceIn(0f, 1f)
      val eased = mine * mine * (3f - 2f * mine)
      if (wave == null || eased <= 0f) {
        glowDot(Offset(sx, sy), sphereCore.dp.toPx(), sphereAlpha)
        continue
      }
      val bob = if (removeAnimations) 0f else -p.waveAmp * cos(2.0 * PI * ((seconds - p.waveDelay) / p.waveDur)).toFloat()
      val wx = wave.x + (p.waveX + 1f).dp.toPx()
      val wy = wave.y + (WAVE_CENTER_Y + bob).dp.toPx()
      // a gentle arc on the way, so they look thrown rather than slid
      val arc = sin(PI.toFloat() * eased) * (-6f).dp.toPx()
      val px = sx + (wx - sx) * eased
      val py = sy + (wy - sy) * eased + arc
      val alpha = sphereAlpha + (p.waveAlpha * (0.8f + 0.2f * twinkle) - sphereAlpha) * eased
      val core = sphereCore + (1f - sphereCore) * eased
      glowDot(Offset(px, py), core.dp.toPx(), alpha.coerceIn(0f, 1f))
    }
  }
}

/**
 * Dec 5 (Jordan: "Id also like for text to appear by fading in from top to bottom when the particles reach the resting
 * point on the sphere"): shows its content from the top down as [progress] goes 0 to 1, under a soft 48 dp edge.
 * At 0 nothing shows; at 1 it draws normally (no extra layer).
 */
fun Modifier.revealTopToBottom(progress: () -> Float): Modifier =
  this.drawWithContent {
    val p = progress()
    if (p >= 1f) {
      drawContent()
      return@drawWithContent
    }
    val band = 48.dp.toPx()
    val edge = p.coerceIn(0f, 1f) * (size.height + band)
    val canvas = drawContext.canvas
    canvas.saveLayer(Rect(0f, 0f, size.width, size.height), Paint())
    drawContent()
    drawRect(
      brush = Brush.verticalGradient(listOf(Color.Black, Color.Transparent), startY = edge - band, endY = edge),
      blendMode = BlendMode.DstIn,
    )
    canvas.restore()
  }
