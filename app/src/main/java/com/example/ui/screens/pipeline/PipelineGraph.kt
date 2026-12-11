package com.example.ui.screens.pipeline

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.model.pipeline.Depth
import com.example.model.pipeline.PipelinePath
import com.example.ui.components.isSystemRemoveAnimationsEnabled
import com.example.ui.theme.ChivoFontFamily
import com.example.ui.theme.ChivoMonoFontFamily
import com.example.ui.theme.RiviaBackground
import com.example.ui.theme.RiviaBorder
import com.example.ui.theme.RiviaModeBlue
import com.example.ui.theme.RiviaModeViolet
import com.example.ui.theme.RiviaModeWhite
import com.example.ui.theme.RiviaOnAccent
import com.example.ui.theme.RiviaSurface1
import com.example.ui.theme.RiviaSurface2
import com.example.ui.theme.RiviaTextPrimary
import com.example.ui.theme.RiviaTextSecondary
import com.example.ui.theme.RiviaTextTertiary
import com.example.ui.theme.RiviaWarningAmber
import kotlin.math.abs
import kotlin.math.hypot
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal const val MIN_ZOOM = 0.35f
internal const val MAX_ZOOM = 1.6f
private const val FUTURE_ALPHA = 0.45f
private val LANE_LABEL_WIDTH = 76.dp

/** Lane dot colour chosen strictly from existing theme tokens (never amber or red). */
internal fun laneDotColor(laneId: String): Color =
  when (laneId) {
    "you" -> RiviaTextPrimary
    "phone" -> RiviaModeBlue
    "cloud" -> RiviaModeViolet
    "tablet" -> RiviaModeWhite
    "output" -> RiviaTextSecondary
    "later" -> RiviaTextTertiary
    else -> RiviaTextSecondary
  }

@Composable
internal fun PipelineGraph(
  path: PipelinePath,
  layout: PipelineGraphLayout,
  currentStep: Int,
  depth: Depth,
  accent: Color,
  onNodeTap: (Int) -> Unit,
  modifier: Modifier = Modifier,
) {
  val context = LocalContext.current
  val density = LocalDensity.current.density
  val scope = rememberCoroutineScope()
  val textMeasurer = rememberTextMeasurer(cacheSize = 96)
  val removeAnimations = remember(context) { isSystemRemoveAnimationsEnabled(context) }

  var panXPx by remember(layout.pathId) { mutableFloatStateOf(0f) }
  var zoomScale by remember(layout.pathId) { mutableFloatStateOf(1f) }
  var viewportWidthPx by remember { mutableFloatStateOf(0f) }
  var animJob by remember { mutableStateOf<Job?>(null) }

  val currentLayout by rememberUpdatedState(layout)
  val currentViewportWidthPx by rememberUpdatedState(viewportWidthPx)
  val currentOnNodeTap by rememberUpdatedState(onNodeTap)
  val currentRemoveAnimations by rememberUpdatedState(removeAnimations)

  val glowPulseState: State<Float>? =
    if (removeAnimations) {
      null
    } else {
      val transition = rememberInfiniteTransition(label = "pipeline_current_glow")
      transition.animateFloat(
        initialValue = 0.25f,
        targetValue = 0.78f,
        animationSpec =
          infiniteRepeatable(
            animation = tween(durationMillis = 1100, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
          ),
        label = "pipeline_current_glow_alpha",
      )
    }

  // Animate horizontal scroll so the active step sits comfortably in view whenever it changes.
  LaunchedEffect(currentStep, layout.pathId, viewportWidthPx) {
    if (viewportWidthPx <= 0f) return@LaunchedEffect
    val pos = layout.positionFor(currentStep) ?: return@LaunchedEffect
    val contentWidthPx = layout.totalWidthDp * density * zoomScale
    val maxPan = (contentWidthPx - viewportWidthPx).coerceAtLeast(0f)
    val nodeCenterPx = pos.centerXDp * density * zoomScale
    val targetPan = (nodeCenterPx - viewportWidthPx / 2f).coerceIn(0f, maxPan)
    animJob?.cancel()
    if (removeAnimations) {
      panXPx = targetPan
    } else {
      val startPan = panXPx
      animJob =
        scope.launch {
          animate(
            initialValue = startPan,
            targetValue = targetPan,
            animationSpec = tween(durationMillis = 320, easing = FastOutSlowInEasing),
          ) { value, _ ->
            panXPx = value
          }
        }
    }
  }

  val activeStepPos = layout.positionFor(currentStep)
  val activeLaneTitle =
    activeStepPos?.let { pos -> layout.laneFor(pos.laneId)?.let { leveledText(it.lane.title, depth) } }
      .orEmpty()
  val activeNodeTitle = activeStepPos?.let { leveledText(it.node.title, depth) }.orEmpty()
  val graphDescription =
    if (activeStepPos != null) {
      graphContentDescription(
        stepNumber = currentStep,
        totalSteps = path.steps.size,
        laneTitle = activeLaneTitle,
        nodeTitle = activeNodeTitle,
      )
    } else {
      "Pipeline graph"
    }

  val graphHeightDp = (layout.totalHeightDp * zoomScale).coerceAtLeast(120f).dp
  val isFallbackPath = path.style == "fallback"

  Surface(
    color = RiviaSurface1,
    shape = RoundedCornerShape(14.dp),
    border = BorderStroke(1.dp, RiviaBorder),
    modifier =
      modifier
        .fillMaxWidth()
        .testTag("pipeline_graph")
        .semantics { contentDescription = graphDescription },
  ) {
    Row(modifier = Modifier.fillMaxWidth().height(graphHeightDp)) {
      // Fixed 76 dp lane label column on the left, synchronized row-for-row with the Canvas.
      Column(
        modifier = Modifier.width(LANE_LABEL_WIDTH).fillMaxHeight().background(RiviaSurface1),
      ) {
        layout.lanes.forEach { laneLayout ->
          val laneHeightDp = (laneLayout.heightDp * zoomScale).dp
          val laneTitle = leveledText(laneLayout.lane.title, depth).uppercase()
          Box(modifier = Modifier.fillMaxWidth().height(laneHeightDp)) {
            if (laneLayout.index > 0) {
              HorizontalDivider(
                color = RiviaBorder,
                thickness = 1.dp,
                modifier = Modifier.align(Alignment.TopCenter),
              )
            }
            Row(
              modifier = Modifier.fillMaxSize().padding(horizontal = 6.dp, vertical = 4.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
              Box(
                modifier =
                  Modifier.size(5.dp)
                    .clip(CircleShape)
                    .background(laneDotColor(laneLayout.lane.id)),
              )
              Text(
                text = laneTitle,
                fontFamily = ChivoMonoFontFamily,
                fontSize = 8.5.sp,
                lineHeight = 10.sp,
                fontWeight = FontWeight.Medium,
                color = RiviaTextTertiary,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
              )
            }
          }
        }
      }

      // 1 dp vertical separator between lane labels and the horizontally pannable graph area.
      Box(modifier = Modifier.width(1.dp).fillMaxHeight().background(RiviaBorder))

      // Pannable and zoomable graph canvas.
      Box(
        modifier =
          Modifier.weight(1f)
            .fillMaxHeight()
            .background(RiviaBackground)
            .clipToBounds()
            .onSizeChanged { viewportWidthPx = it.width.toFloat() },
      ) {
        Canvas(
          modifier =
            Modifier.fillMaxSize()
              .pointerInput(layout.pathId) {
                awaitEachGesture {
                  awaitFirstDown(requireUnconsumed = false)
                  var horizontalDragLocked = false
                  var verticalDragLocked = false
                  var totalDx = 0f
                  var totalDy = 0f
                  val slop = viewConfiguration.touchSlop

                  while (true) {
                    val event = awaitPointerEvent()
                    val pressedCount = event.changes.count { it.pressed }
                    if (pressedCount == 0) break

                    if (pressedCount >= 2) {
                      // Pinch-to-zoom (0.35x..1.6x) anchored around the fingers' centroid.
                      animJob?.cancel()
                      horizontalDragLocked = true
                      val zoomChange = event.calculateZoom()
                      val panChange = event.calculatePan()
                      val centroid = event.calculateCentroid(useCurrent = true)
                      val oldZoom = zoomScale
                      val newZoom = (oldZoom * zoomChange).coerceIn(MIN_ZOOM, MAX_ZOOM)
                      val contentWidthPx = currentLayout.totalWidthDp * density * newZoom
                      val maxPan = (contentWidthPx - currentViewportWidthPx).coerceAtLeast(0f)
                      val zoomRatio = if (oldZoom > 0f) newZoom / oldZoom else 1f
                      val anchoredPan =
                        if (centroid != Offset.Unspecified) {
                          (panXPx + centroid.x) * zoomRatio - centroid.x - panChange.x
                        } else {
                          panXPx - panChange.x
                        }
                      zoomScale = newZoom
                      panXPx = anchoredPan.coerceIn(0f, maxPan)
                      event.changes.forEach { it.consume() }
                    } else if (!verticalDragLocked) {
                      val change = event.changes.first()
                      val delta = change.positionChange()
                      if (!horizontalDragLocked) {
                        totalDx += delta.x
                        totalDy += delta.y
                        if (abs(totalDx) > slop || abs(totalDy) > slop) {
                          if (abs(totalDx) > abs(totalDy)) {
                            horizontalDragLocked = true
                            animJob?.cancel()
                          } else {
                            // Leave vertical drags unconsumed so the parent LazyColumn scrolls smoothly.
                            verticalDragLocked = true
                          }
                        }
                      }
                      if (horizontalDragLocked) {
                        val contentWidthPx = currentLayout.totalWidthDp * density * zoomScale
                        val maxPan = (contentWidthPx - currentViewportWidthPx).coerceAtLeast(0f)
                        panXPx = (panXPx - delta.x).coerceIn(0f, maxPan)
                        change.consume()
                      }
                    }
                  }
                }
              }
              .pointerInput(layout.pathId) {
                detectTapGestures(
                  onTap = { tap ->
                    val scalePxPerDp = density * zoomScale
                    if (scalePxPerDp <= 0f) return@detectTapGestures
                    val xDp = (tap.x + panXPx) / scalePxPerDp
                    val yDp = tap.y / scalePxPerDp
                    val hit = PipelineLayout.findStepAt(currentLayout, xDp, yDp)
                    if (hit != null) {
                      currentOnNodeTap(hit.step.n)
                    }
                  },
                  onDoubleTap = {
                    val vp = currentViewportWidthPx
                    val contentWidthAt1 = currentLayout.totalWidthDp * density
                    if (vp <= 0f || contentWidthAt1 <= 0f) return@detectTapGestures
                    val targetZoom = (vp / contentWidthAt1).coerceIn(MIN_ZOOM, 1.0f)
                    val targetPan = 0f
                    animJob?.cancel()
                    if (currentRemoveAnimations) {
                      zoomScale = targetZoom
                      panXPx = targetPan
                    } else {
                      val startZoom = zoomScale
                      val startPan = panXPx
                      animJob =
                        scope.launch {
                          animate(
                            initialValue = 0f,
                            targetValue = 1f,
                            animationSpec = tween(durationMillis = 280, easing = FastOutSlowInEasing),
                          ) { t, _ ->
                            zoomScale = startZoom + (targetZoom - startZoom) * t
                            panXPx = startPan + (targetPan - startPan) * t
                          }
                        }
                    }
                  },
                )
              },
        ) {
          if (size.width <= 0f || size.height <= 0f) return@Canvas
          val pxPerDp = density * zoomScale
          val stroke2 = 2.dp.toPx()
          val stroke1 = 1.dp.toPx()
          val dashEffect = PathEffect.dashPathEffect(floatArrayOf(8.dp.toPx(), 5.dp.toPx()), 0f)
          val dotEffect = PathEffect.dashPathEffect(floatArrayOf(2.dp.toPx(), 4.dp.toPx()), 0f)

          fun toScreenX(xDp: Float): Float = xDp * pxPerDp - panXPx
          fun toScreenY(yDp: Float): Float = yDp * pxPerDp

          // 1. Horizontal lane dividers matching the fixed left label column.
          layout.lanes.forEach { laneLayout ->
            if (laneLayout.index > 0) {
              val y = toScreenY(laneLayout.topDp)
              drawLine(
                color = RiviaBorder,
                start = Offset(0f, y),
                end = Offset(size.width, y),
                strokeWidth = stroke1,
              )
            }
          }

          // 2. "from" edges (solid or dashed, smooth horizontal cubic Bezier with arrowhead).
          for (dst in layout.steps) {
            val dashed = dst.step.edge == "dashed" || isFallbackPath
            val isReached = dst.step.n <= currentStep
            for (srcStepN in dst.step.fromSteps()) {
              val src = layout.positionFor(srcStepN) ?: continue
              val edgeActive = isReached && src.step.n <= currentStep
              val edgeColor =
                when {
                  dashed && edgeActive -> RiviaWarningAmber
                  dashed -> RiviaWarningAmber.copy(alpha = FUTURE_ALPHA)
                  edgeActive -> accent
                  else -> RiviaTextSecondary.copy(alpha = FUTURE_ALPHA)
                }
              val start = Offset(toScreenX(src.rightDp), toScreenY(src.centerYDp))
              val end = Offset(toScreenX(dst.leftDp), toScreenY(dst.centerYDp))
              val dx = (end.x - start.x).coerceAtLeast(16.dp.toPx())
              val c1 = Offset(start.x + dx * 0.45f, start.y)
              val c2 = Offset(end.x - dx * 0.45f, end.y)

              val edgePath =
                Path().apply {
                  moveTo(start.x, start.y)
                  cubicTo(c1.x, c1.y, c2.x, c2.y, end.x, end.y)
                }
              drawPath(
                path = edgePath,
                color = edgeColor,
                style =
                  Stroke(
                    width = stroke2,
                    cap = StrokeCap.Round,
                    pathEffect = if (dashed) dashEffect else null,
                  ),
              )
              drawArrowhead(
                tip = end,
                control = c2,
                color = edgeColor,
                arrowLength = 6.dp.toPx() * zoomScale.coerceIn(0.75f, 1.3f),
                arrowHalfWidth = 3.5.dp.toPx() * zoomScale.coerceIn(0.75f, 1.3f),
              )
            }
          }

          // 3. "joins" edges (dotted, with a tiny "waits for" label at the curve midpoint).
          val waitLabelFontSp = (8.5f * zoomScale.coerceIn(0.8f, 1.25f)).sp
          val waitLabelStyle =
            TextStyle(
              fontFamily = ChivoMonoFontFamily,
              fontSize = waitLabelFontSp,
              fontWeight = FontWeight.Medium,
              color = RiviaTextSecondary,
            )
          for (dst in layout.steps) {
            if (dst.step.joins.isEmpty()) continue
            val isReached = dst.step.n <= currentStep
            for (joinFromN in dst.step.joins) {
              val src = layout.positionFor(joinFromN) ?: continue
              val joinColor =
                if (isReached) {
                  accent.copy(alpha = 0.85f)
                } else {
                  RiviaTextTertiary.copy(alpha = FUTURE_ALPHA)
                }
              val (start, end, c1, c2) =
                computeJoinCurve(
                  src = src,
                  dst = dst,
                  toScreenX = { toScreenX(it) },
                  toScreenY = { toScreenY(it) },
                  bowPx = 22.dp.toPx() * zoomScale,
                )
              val joinPath =
                Path().apply {
                  moveTo(start.x, start.y)
                  cubicTo(c1.x, c1.y, c2.x, c2.y, end.x, end.y)
                }
              drawPath(
                path = joinPath,
                color = joinColor,
                style =
                  Stroke(
                    width = 1.75.dp.toPx(),
                    cap = StrokeCap.Round,
                    pathEffect = dotEffect,
                  ),
              )
              drawArrowhead(
                tip = end,
                control = c2,
                color = joinColor,
                arrowLength = 5.dp.toPx() * zoomScale.coerceIn(0.75f, 1.25f),
                arrowHalfWidth = 3.dp.toPx() * zoomScale.coerceIn(0.75f, 1.25f),
              )

              // Cubic Bezier midpoint B(0.5) = 0.125*P0 + 0.375*C1 + 0.375*C2 + 0.125*P3.
              val midX = 0.125f * start.x + 0.375f * c1.x + 0.375f * c2.x + 0.125f * end.x
              val midY = 0.125f * start.y + 0.375f * c1.y + 0.375f * c2.y + 0.125f * end.y
              val labelColor =
                if (isReached) RiviaTextPrimary else RiviaTextTertiary.copy(alpha = FUTURE_ALPHA)
              val measuredWait =
                textMeasurer.measure(
                  text = "waits for",
                  style = waitLabelStyle.copy(color = labelColor),
                  maxLines = 1,
                )
              val padH = 3.dp.toPx()
              val padV = 1.5.dp.toPx()
              val pillW = measuredWait.size.width + padH * 2f
              val pillH = measuredWait.size.height + padV * 2f
              if (midX + pillW / 2f >= 0f && midX - pillW / 2f <= size.width) {
                drawRoundRect(
                  color = RiviaBackground.copy(alpha = 0.92f),
                  topLeft = Offset(midX - pillW / 2f, midY - pillH / 2f),
                  size = Size(pillW, pillH),
                  cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx()),
                )
                drawText(
                  textLayoutResult = measuredWait,
                  topLeft = Offset(midX - measuredWait.size.width / 2f, midY - measuredWait.size.height / 2f),
                )
              }
            }
          }

          // 4. Step nodes (rounded rectangles ~112 x 44 dp at zoom 1).
          val cornerPx = 8.dp.toPx() * zoomScale
          val padHPx = 7.dp.toPx() * zoomScale
          val padVPx = 5.dp.toPx() * zoomScale
          val titleFontSp = (if (depth == Depth.DEVELOPER) 9.5f else 10.5f) * zoomScale
          val subFontSp = 8.5f * zoomScale

          for (pos in layout.steps) {
            val left = toScreenX(pos.leftDp)
            val top = toScreenY(pos.topDp)
            val boxW = pos.widthDp * pxPerDp
            val boxH = pos.heightDp * pxPerDp

            // Cull nodes completely outside the horizontal viewport.
            if (left + boxW < -24.dp.toPx() || left > size.width + 24.dp.toPx()) continue

            val isCurrent = pos.step.n == currentStep
            val isPast = pos.step.n < currentStep
            val isFallbackStep = pos.step.edge == "dashed" || isFallbackPath

            if (isCurrent) {
              val glowPulse = glowPulseState?.value ?: 0.45f
              val outerExpand = 7.dp.toPx() * zoomScale
              val innerExpand = 3.5.dp.toPx() * zoomScale
              drawRoundRect(
                color = accent.copy(alpha = 0.16f * glowPulse),
                topLeft = Offset(left - outerExpand, top - outerExpand),
                size = Size(boxW + outerExpand * 2f, boxH + outerExpand * 2f),
                cornerRadius = CornerRadius(cornerPx + outerExpand * 0.6f, cornerPx + outerExpand * 0.6f),
              )
              drawRoundRect(
                color = accent.copy(alpha = 0.30f * glowPulse),
                topLeft = Offset(left - innerExpand, top - innerExpand),
                size = Size(boxW + innerExpand * 2f, boxH + innerExpand * 2f),
                cornerRadius = CornerRadius(cornerPx + innerExpand * 0.6f, cornerPx + innerExpand * 0.6f),
              )
            }

            val fillColor =
              when {
                isCurrent -> accent
                isPast -> RiviaSurface2
                else -> RiviaSurface2.copy(alpha = FUTURE_ALPHA)
              }
            val borderColor =
              when {
                isCurrent -> accent
                isPast && isFallbackStep -> RiviaWarningAmber
                isPast -> accent
                isFallbackStep -> RiviaWarningAmber.copy(alpha = FUTURE_ALPHA)
                else -> RiviaBorder.copy(alpha = FUTURE_ALPHA)
              }
            val borderWidth = if (isCurrent || isPast) 1.5.dp.toPx() else stroke1

            drawRoundRect(
              color = fillColor,
              topLeft = Offset(left, top),
              size = Size(boxW, boxH),
              cornerRadius = CornerRadius(cornerPx, cornerPx),
            )
            drawRoundRect(
              color = borderColor,
              topLeft = Offset(left, top),
              size = Size(boxW, boxH),
              cornerRadius = CornerRadius(cornerPx, cornerPx),
              style = Stroke(width = borderWidth),
            )

            drawNodeText(
              textMeasurer = textMeasurer,
              pos = pos,
              depth = depth,
              isCurrent = isCurrent,
              isPast = isPast,
              left = left,
              top = top,
              boxW = boxW,
              boxH = boxH,
              padH = padHPx,
              padV = padVPx,
              titleFontSp = titleFontSp,
              subFontSp = subFontSp,
            )
          }
        }
      }
    }
  }
}

private data class CubicCurve(
  val start: Offset,
  val end: Offset,
  val c1: Offset,
  val c2: Offset,
)

private fun computeJoinCurve(
  src: StepPosition,
  dst: StepPosition,
  toScreenX: (Float) -> Float,
  toScreenY: (Float) -> Float,
  bowPx: Float,
): CubicCurve {
  return when {
    src.rightDp < dst.leftDp -> {
      val start = Offset(toScreenX(src.rightDp), toScreenY(src.centerYDp))
      val end = Offset(toScreenX(dst.leftDp), toScreenY(dst.centerYDp))
      val dx = end.x - start.x
      val sameRowBow = if (abs(start.y - end.y) < 2f) bowPx else 0f
      CubicCurve(
        start = start,
        end = end,
        c1 = Offset(start.x + dx * 0.45f, start.y - sameRowBow),
        c2 = Offset(end.x - dx * 0.45f, end.y - sameRowBow),
      )
    }
    src.leftDp > dst.rightDp -> {
      val start = Offset(toScreenX(src.leftDp), toScreenY(src.centerYDp))
      val end = Offset(toScreenX(dst.rightDp), toScreenY(dst.centerYDp))
      val dx = end.x - start.x
      val sameRowBow = if (abs(start.y - end.y) < 2f) bowPx else 0f
      CubicCurve(
        start = start,
        end = end,
        c1 = Offset(start.x + dx * 0.45f, start.y + sameRowBow),
        c2 = Offset(end.x - dx * 0.45f, end.y + sameRowBow),
      )
    }
    else -> {
      val downwards = src.centerYDp <= dst.centerYDp
      val start = Offset(toScreenX(src.centerXDp), toScreenY(if (downwards) src.bottomDp else src.topDp))
      val end = Offset(toScreenX(dst.centerXDp), toScreenY(if (downwards) dst.topDp else dst.bottomDp))
      CubicCurve(
        start = start,
        end = end,
        c1 = Offset(start.x + bowPx, start.y + (end.y - start.y) * 0.35f),
        c2 = Offset(end.x + bowPx, start.y + (end.y - start.y) * 0.65f),
      )
    }
  }
}

private fun DrawScope.drawArrowhead(
  tip: Offset,
  control: Offset,
  color: Color,
  arrowLength: Float,
  arrowHalfWidth: Float,
) {
  val vx = tip.x - control.x
  val vy = tip.y - control.y
  val len = hypot(vx, vy)
  if (len < 0.001f) return
  val ux = vx / len
  val uy = vy / len
  val px = -uy
  val py = ux
  val left = Offset(tip.x - ux * arrowLength + px * arrowHalfWidth, tip.y - uy * arrowLength + py * arrowHalfWidth)
  val right = Offset(tip.x - ux * arrowLength - px * arrowHalfWidth, tip.y - uy * arrowLength - py * arrowHalfWidth)
  val head =
    Path().apply {
      moveTo(tip.x, tip.y)
      lineTo(left.x, left.y)
      lineTo(right.x, right.y)
      close()
    }
  drawPath(path = head, color = color, style = Fill)
}

private fun DrawScope.drawNodeText(
  textMeasurer: TextMeasurer,
  pos: StepPosition,
  depth: Depth,
  isCurrent: Boolean,
  isPast: Boolean,
  left: Float,
  top: Float,
  boxW: Float,
  boxH: Float,
  padH: Float,
  padV: Float,
  titleFontSp: Float,
  subFontSp: Float,
) {
  val availW = (boxW - padH * 2f).toInt().coerceAtLeast(1)
  val availH = (boxH - padV * 2f).toInt().coerceAtLeast(1)
  val titleColor =
    when {
      isCurrent -> RiviaOnAccent
      isPast -> RiviaTextPrimary
      else -> RiviaTextPrimary.copy(alpha = FUTURE_ALPHA)
    }
  val titleFont = if (depth == Depth.DEVELOPER) ChivoMonoFontFamily else ChivoFontFamily
  val titleText = leveledText(pos.node.title, depth)
  val devFileName =
    if (depth == Depth.DEVELOPER) pos.node.refs.firstOrNull()?.fileName else null

  if (devFileName != null) {
    val subColor =
      when {
        isCurrent -> RiviaOnAccent.copy(alpha = 0.72f)
        isPast -> RiviaTextTertiary
        else -> RiviaTextTertiary.copy(alpha = FUTURE_ALPHA)
      }
    val titleMeasured =
      textMeasurer.measure(
        text = titleText,
        style =
          TextStyle(
            fontFamily = titleFont,
            fontSize = titleFontSp.sp,
            fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium,
            color = titleColor,
          ),
        overflow = TextOverflow.Ellipsis,
        maxLines = 1,
        constraints = Constraints(maxWidth = availW, maxHeight = availH),
      )
    val gapPx = 2.dp.toPx()
    val remH = (availH - titleMeasured.size.height - gapPx.toInt()).coerceAtLeast(1)
    val subMeasured =
      textMeasurer.measure(
        text = devFileName,
        style =
          TextStyle(
            fontFamily = ChivoMonoFontFamily,
            fontSize = subFontSp.sp,
            fontWeight = FontWeight.Normal,
            color = subColor,
          ),
        overflow = TextOverflow.Ellipsis,
        maxLines = 1,
        constraints = Constraints(maxWidth = availW, maxHeight = remH),
      )
    val totalTextH = titleMeasured.size.height + gapPx + subMeasured.size.height
    val startY = top + ((boxH - totalTextH) / 2f).coerceAtLeast(padV)
    drawText(textLayoutResult = titleMeasured, topLeft = Offset(left + padH, startY))
    if (startY + titleMeasured.size.height + gapPx + subMeasured.size.height <= top + boxH + 1f) {
      drawText(
        textLayoutResult = subMeasured,
        topLeft = Offset(left + padH, startY + titleMeasured.size.height + gapPx),
      )
    }
  } else {
    val titleMeasured =
      textMeasurer.measure(
        text = titleText,
        style =
          TextStyle(
            fontFamily = titleFont,
            fontSize = titleFontSp.sp,
            lineHeight = (titleFontSp * 1.2f).sp,
            fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium,
            color = titleColor,
          ),
        overflow = TextOverflow.Ellipsis,
        maxLines = 2,
        constraints = Constraints(maxWidth = availW, maxHeight = availH),
      )
    val startY = top + ((boxH - titleMeasured.size.height) / 2f).coerceAtLeast(padV)
    drawText(textLayoutResult = titleMeasured, topLeft = Offset(left + padH, startY))
  }
}
