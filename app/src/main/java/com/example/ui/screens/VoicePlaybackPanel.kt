package com.example.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.audio.SpokenPlayback
import com.example.ui.components.SimpleRectPx
import com.example.ui.theme.RiviaIconActive
import com.example.ui.theme.RiviaIconDefault
import com.example.ui.theme.RiviaTextSecondary
import com.example.ui.theme.RiviaTextTertiary

/** Dec 6: what the playback bar can ask her voice to do (AudioPlayerManager's controls). */
internal class VoiceControls(
  val togglePause: () -> Unit = {},
  val seek: (Long) -> Unit = {},
  val skip: (Int) -> Unit = {},
)

/** 0:07, 1:42, 12:05. */
internal fun clockOf(ms: Long): String {
  val total = (ms.coerceAtLeast(0L) + 500L) / 1000L
  return "%d:%02d".format(total / 60, total % 60)
}

/**
 * Dec 6 (Jordan: "a playback navigation bar button that expands at the top giving the option to skip around spoken
 * playback ... using the same theme and animation as the dictate box with a pause button"): her particles outline this
 * panel first (ParticleSceneMode.PLAYBACK_PANEL), then its dark fill and controls fade in, like the dictation box.
 * The bar shows how far she is (bright), what's ready to jump to (grey), and the rest of the reply still being made
 * (dark); tap or drag anywhere in the ready part. Back and forward go a sentence at a time.
 */
@Composable
internal fun VoicePlaybackPanel(
  playback: SpokenPlayback?,
  controls: VoiceControls,
  contentAlpha: Float,
  /** Nothing loaded yet: Play reads her latest reply (null when there isn't one). */
  onPlayLatest: (() -> Unit)?,
  onBoundsChanged: (SimpleRectPx) -> Unit,
  /** No shared particle canvas (tests): the panel draws its own fill. */
  drawOwnFill: Boolean = false,
  modifier: Modifier = Modifier,
) {
  val density = LocalDensity.current
  val cornerPx = with(density) { 26.dp.toPx() }
  val enabled = contentAlpha > 0.01f
  Box(
    modifier =
      modifier
        .fillMaxWidth()
        .padding(horizontal = 12.dp, vertical = 6.dp)
        .height(122.dp)
        .onGloballyPositioned { c ->
          if (c.size.width > 0 && c.size.height > 0) {
            val p = c.positionInWindow()
            onBoundsChanged(
              SimpleRectPx(left = p.x, top = p.y, width = c.size.width.toFloat(), height = c.size.height.toFloat(), cornerRadius = cornerPx)
            )
          }
        }
        .then(
          if (drawOwnFill) Modifier.clip(RoundedCornerShape(26.dp)).background(Color(0xFF121212).copy(alpha = contentAlpha))
          else Modifier
        )
        .testTag("voice_playback_panel")
  ) {
    Column(
      modifier = Modifier.fillMaxSize().graphicsLayer { alpha = contentAlpha }.padding(horizontal = 18.dp, vertical = 10.dp),
      verticalArrangement = Arrangement.SpaceBetween,
    ) {
      Text(
        text =
          when {
            playback != null -> playback.title.ifBlank { "Her reply" }
            onPlayLatest != null -> "Her latest reply"
            else -> "Nothing to play yet"
          },
        color = RiviaTextSecondary,
        fontSize = 13.sp,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.fillMaxWidth().testTag("voice_playback_title"),
      )
      VoiceScrubber(
        positionMs = playback?.positionMs ?: 0L,
        readyMs = playback?.readyMs ?: 0L,
        totalMs = playback?.totalMs ?: 0L,
        enabled = enabled && playback != null,
        onSeek = controls.seek,
      )
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        Text(
          text = if (playback != null) clockOf(playback.positionMs) else "0:00",
          color = RiviaTextTertiary,
          fontSize = 11.sp,
          modifier = Modifier.width(44.dp).testTag("voice_playback_elapsed"),
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
          IconButton(
            onClick = { controls.skip(-1) },
            enabled = enabled && playback != null,
            modifier = Modifier.size(40.dp).testTag("voice_back_sentence"),
          ) {
            Icon(Icons.Filled.SkipPrevious, contentDescription = "Back a sentence", tint = RiviaIconDefault)
          }
          val playing = playback?.isPlaying == true && !playback.isPaused
          Surface(
            onClick = {
              if (playback == null) onPlayLatest?.invoke() else controls.togglePause()
            },
            enabled = enabled && (playback != null || onPlayLatest != null),
            shape = CircleShape,
            color = RiviaIconActive,
            modifier = Modifier.size(44.dp).testTag("voice_play_pause"),
          ) {
            Box(contentAlignment = Alignment.Center) {
              Icon(
                imageVector = if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                contentDescription = if (playing) "Pause her" else "Play",
                tint = Color(0xFF0A0A0A),
                modifier = Modifier.size(24.dp),
              )
            }
          }
          IconButton(
            onClick = { controls.skip(1) },
            enabled = enabled && playback != null && !playback.finished,
            modifier = Modifier.size(40.dp).testTag("voice_next_sentence"),
          ) {
            Icon(Icons.Filled.SkipNext, contentDescription = "Next sentence", tint = RiviaIconDefault)
          }
        }
        Text(
          text = if (playback != null) clockOf(playback.totalMs) else "0:00",
          color = RiviaTextTertiary,
          fontSize = 11.sp,
          modifier = Modifier.width(44.dp).testTag("voice_playback_total"),
          textAlign = androidx.compose.ui.text.style.TextAlign.End,
        )
      }
    }
  }
}

/** The bar: played (bright), ready to jump to (grey), still being made (dark). Tap or drag in the ready part. */
@Composable
private fun VoiceScrubber(positionMs: Long, readyMs: Long, totalMs: Long, enabled: Boolean, onSeek: (Long) -> Unit) {
  var dragFraction by remember { mutableStateOf<Float?>(null) }
  val total = totalMs.coerceAtLeast(1L)
  val readyFrac = (readyMs.toFloat() / total).coerceIn(0f, 1f)
  val shownFrac = dragFraction ?: (positionMs.toFloat() / total).coerceIn(0f, 1f)
  fun seekTo(f: Float) = onSeek((f.coerceIn(0f, readyFrac) * total).toLong())
  Canvas(
    modifier =
      Modifier.fillMaxWidth()
        .height(26.dp)
        .semantics {
          contentDescription = "Where she is in the reply"
          stateDescription = "${clockOf(positionMs)} of ${clockOf(totalMs)}"
        }
        .testTag("voice_scrubber")
        .then(
          if (!enabled) Modifier
          else
            Modifier.pointerInput(readyFrac, total) {
              detectTapGestures { o -> seekTo(o.x / size.width) }
            }.pointerInput(readyFrac, total) {
              detectHorizontalDragGestures(
                onDragStart = { o -> dragFraction = (o.x / size.width).coerceIn(0f, readyFrac) },
                onDragEnd = {
                  dragFraction?.let { seekTo(it) }
                  dragFraction = null
                },
                onDragCancel = { dragFraction = null },
                onHorizontalDrag = { change, _ ->
                  dragFraction = (change.position.x / size.width).coerceIn(0f, readyFrac)
                },
              )
            }
        )
  ) {
    val y = size.height / 2f
    val h = 4.dp.toPx()
    val r = CornerRadius(h / 2f, h / 2f)
    drawRoundRect(Color(0xFF242424), Offset(0f, y - h / 2f), Size(size.width, h), r)
    drawRoundRect(Color(0xFF4A4A4A), Offset(0f, y - h / 2f), Size(size.width * readyFrac, h), r)
    drawRoundRect(Color(0xFFEDEDED), Offset(0f, y - h / 2f), Size(size.width * shownFrac, h), r)
    if (enabled) drawCircle(Color(0xFFEDEDED), radius = 6.dp.toPx(), center = Offset(size.width * shownFrac, y))
  }
}
