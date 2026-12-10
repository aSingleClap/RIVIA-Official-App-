package com.example.ui.screens.pipeline

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.model.pipeline.Depth
import com.example.model.pipeline.PipelineLane
import com.example.model.pipeline.PipelineMapParser
import com.example.model.pipeline.PipelineNode
import com.example.model.pipeline.PipelineRef
import com.example.model.pipeline.PipelineStep
import com.example.ui.theme.ChivoFontFamily
import com.example.ui.theme.ChivoMonoFontFamily
import com.example.ui.theme.RiviaBackground
import com.example.ui.theme.RiviaBorder
import com.example.ui.theme.RiviaModeBlue
import com.example.ui.theme.RiviaModeViolet
import com.example.ui.theme.RiviaOnAccent
import com.example.ui.theme.RiviaSurface1
import com.example.ui.theme.RiviaSurface2
import com.example.ui.theme.RiviaSurface3
import com.example.ui.theme.RiviaTextPrimary
import com.example.ui.theme.RiviaTextSecondary
import com.example.ui.theme.RiviaTextTertiary
import com.example.ui.theme.RiviaWarningAmber

/**
 * Runs [PipelineMapParser.renderRefs] first so `[[n]]` becomes `File.kt:123`,
 * then styles each rendered reference token in mono accent.
 */
internal fun formatDeveloperRefs(
  rawText: String,
  node: PipelineNode,
  accent: Color,
): AnnotatedString {
  val rendered = PipelineMapParser.renderRefs(rawText, node)
  val tokens =
    node.refs.map { "${it.fileName}:${it.line}" }.distinct().sortedByDescending { it.length }
  if (tokens.isEmpty()) return AnnotatedString(rendered)
  val pattern = Regex(tokens.joinToString("|") { Regex.escape(it) })
  return buildAnnotatedString {
    var cursor = 0
    for (match in pattern.findAll(rendered)) {
      if (match.range.first > cursor) {
        append(rendered.substring(cursor, match.range.first))
      }
      withStyle(
        SpanStyle(
          fontFamily = ChivoMonoFontFamily,
          color = accent,
          fontWeight = FontWeight.Medium,
        )
      ) {
        append(match.value)
      }
      cursor = match.range.last + 1
    }
    if (cursor < rendered.length) {
      append(rendered.substring(cursor))
    }
  }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun PipelineNodeSheet(
  step: PipelineStep,
  node: PipelineNode,
  lane: PipelineLane?,
  initialDepth: Depth,
  accent: Color,
  onDismiss: () -> Unit,
) {
  val context = LocalContext.current
  val clipboardManager = LocalClipboardManager.current
  val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
  var sheetDepth by remember(step.n, node.id, initialDepth) { mutableStateOf(initialDepth) }

  ModalBottomSheet(
    onDismissRequest = onDismiss,
    sheetState = sheetState,
    containerColor = RiviaSurface1,
    contentColor = RiviaTextPrimary,
    modifier = Modifier.testTag("pipeline_sheet"),
  ) {
    Column(
      modifier =
        Modifier.fillMaxWidth()
          .verticalScroll(rememberScrollState())
          .padding(horizontal = 20.dp)
          .padding(bottom = 28.dp),
      verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
      // Title + lane chip + timing.
      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
          text = leveledText(node.title, sheetDepth),
          style = MaterialTheme.typography.titleLarge,
          fontFamily = if (sheetDepth == Depth.DEVELOPER) ChivoMonoFontFamily else ChivoFontFamily,
          color = RiviaTextPrimary,
        )

        FlowRow(
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          Surface(
            color = RiviaSurface2,
            shape = RoundedCornerShape(50),
            border = BorderStroke(1.dp, RiviaBorder),
          ) {
            Row(
              modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
              Box(
                modifier =
                  Modifier.size(7.dp)
                    .clip(CircleShape)
                    .background(laneDotColor(node.lane)),
              )
              Text(
                text = lane?.let { leveledText(it.title, sheetDepth) } ?: node.lane,
                fontFamily = ChivoMonoFontFamily,
                fontSize = 11.sp,
                color = RiviaTextSecondary,
              )
            }
          }

          val timing = node.timing?.trim().orEmpty()
          if (timing.isNotEmpty()) {
            Surface(
              color = RiviaSurface2,
              shape = RoundedCornerShape(50),
              border = BorderStroke(1.dp, RiviaBorder),
            ) {
              Text(
                text = timing,
                fontFamily = ChivoMonoFontFamily,
                fontSize = 11.sp,
                color = RiviaTextTertiary,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
              )
            }
          }
        }
      }

      // Three depth tabs starting on the page's depth.
      SheetDepthTabs(
        selected = sheetDepth,
        accent = accent,
        onSelect = { sheetDepth = it },
      )

      // Node's main explanation text at the chosen tab.
      if (sheetDepth == Depth.DEVELOPER) {
        Text(
          text = formatDeveloperRefs(node.text.developer, node, accent),
          style = MaterialTheme.typography.bodyMedium,
          color = RiviaTextPrimary,
        )
      } else {
        Text(
          text = leveledText(node.text, sheetDepth),
          style = MaterialTheme.typography.bodyMedium,
          color = RiviaTextPrimary,
        )
      }

      // "In this path": the step's note, if any.
      val stepNote = step.note
      if (stepNote != null) {
        Surface(
          color = RiviaSurface2,
          shape = RoundedCornerShape(12.dp),
          border = BorderStroke(1.dp, RiviaBorder),
          modifier = Modifier.fillMaxWidth(),
        ) {
          Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
          ) {
            Text(
              text = "IN THIS PATH",
              fontFamily = ChivoMonoFontFamily,
              fontSize = 11.sp,
              fontWeight = FontWeight.Bold,
              color = RiviaTextTertiary,
            )
            if (sheetDepth == Depth.DEVELOPER) {
              Text(
                text = formatDeveloperRefs(stepNote.developer, node, accent),
                style = MaterialTheme.typography.bodySmall,
                color = RiviaTextPrimary,
              )
            } else {
              Text(
                text = leveledText(stepNote, sheetDepth),
                style = MaterialTheme.typography.bodySmall,
                color = RiviaTextPrimary,
              )
            }
          }
        }
      }

      // Builder and Developer tabs show the Fallback box (dashed 1 dp border, amber title) when present.
      val fallback = node.fallback
      if (fallback != null && (sheetDepth == Depth.BUILDER || sheetDepth == Depth.DEVELOPER)) {
        val cornerRadiusDp = 12.dp
        Box(
          modifier =
            Modifier.fillMaxWidth()
              .clip(RoundedCornerShape(cornerRadiusDp))
              .background(RiviaSurface2)
              .drawBehind {
                val r = cornerRadiusDp.toPx()
                drawRoundRect(
                  color = RiviaWarningAmber,
                  cornerRadius = CornerRadius(r, r),
                  style =
                    Stroke(
                      width = 1.dp.toPx(),
                      pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx()), 0f),
                    ),
                )
              }
              .padding(12.dp),
        ) {
          Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
              text = "Fallback",
              fontFamily = ChivoMonoFontFamily,
              fontSize = 11.sp,
              fontWeight = FontWeight.Bold,
              color = RiviaWarningAmber,
            )
            if (sheetDepth == Depth.DEVELOPER) {
              Text(
                text = formatDeveloperRefs(fallback.developer, node, accent),
                style = MaterialTheme.typography.bodySmall,
                color = RiviaTextPrimary,
              )
            } else {
              Text(
                text = leveledText(fallback, sheetDepth),
                style = MaterialTheme.typography.bodySmall,
                color = RiviaTextPrimary,
              )
            }
          }
        }
      }

      // Developer tab extra technical details: switches, routes, stores, and code refs.
      if (sheetDepth == Depth.DEVELOPER) {
        if (node.switches.isNotEmpty()) {
          TagListSection(title = "SWITCHES", items = node.switches)
        }
        if (node.routes.isNotEmpty()) {
          TagListSection(title = "ROUTES", items = node.routes)
        }
        if (node.stores.isNotEmpty()) {
          TagListSection(title = "STORES", items = node.stores)
        }
        if (node.refs.isNotEmpty()) {
          Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
              text = "REFS",
              fontFamily = ChivoMonoFontFamily,
              fontSize = 11.sp,
              fontWeight = FontWeight.Bold,
              color = RiviaTextTertiary,
            )
            node.refs.forEach { ref ->
              RefRow(
                ref = ref,
                accent = accent,
                onCopy = {
                  val target = "${ref.path}:${ref.line}"
                  clipboardManager.setText(AnnotatedString(target))
                  Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
                },
              )
            }
          }
        }
      }
    }
  }
}

@Composable
private fun SheetDepthTabs(
  selected: Depth,
  accent: Color,
  onSelect: (Depth) -> Unit,
) {
  Surface(
    color = RiviaBackground,
    shape = RoundedCornerShape(10.dp),
    border = BorderStroke(1.dp, RiviaBorder),
    modifier = Modifier.fillMaxWidth(),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth().padding(3.dp),
      horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
      val tabs =
        listOf(
          Depth.SIMPLE to "Simple",
          Depth.BUILDER to "Builder",
          Depth.DEVELOPER to "Developer",
        )
      tabs.forEach { (depthValue, label) ->
        val isSelected = selected == depthValue
        val shape = RoundedCornerShape(8.dp)
        Box(
          modifier =
            Modifier.weight(1f)
              .clip(shape)
              .background(if (isSelected) accent else Color.Transparent)
              .clickable { onSelect(depthValue) }
              .padding(vertical = 7.dp),
          contentAlignment = Alignment.Center,
        ) {
          Text(
            text = label,
            fontFamily = ChivoFontFamily,
            fontSize = 12.sp,
            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
            color = if (isSelected) RiviaOnAccent else RiviaTextSecondary,
          )
        }
      }
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TagListSection(
  title: String,
  items: List<String>,
) {
  Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
    Text(
      text = title,
      fontFamily = ChivoMonoFontFamily,
      fontSize = 11.sp,
      fontWeight = FontWeight.Bold,
      color = RiviaTextTertiary,
    )
    FlowRow(
      horizontalArrangement = Arrangement.spacedBy(6.dp),
      verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      items.forEach { item ->
        Surface(
          color = RiviaSurface2,
          shape = RoundedCornerShape(8.dp),
          border = BorderStroke(1.dp, RiviaBorder),
        ) {
          Text(
            text = item,
            fontFamily = ChivoMonoFontFamily,
            fontSize = 11.sp,
            color = RiviaTextPrimary,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
          )
        }
      }
    }
  }
}

@Composable
private fun RefRow(
  ref: PipelineRef,
  accent: Color,
  onCopy: () -> Unit,
) {
  val repoColor =
    when (ref.repo) {
      "app" -> RiviaModeBlue
      "tablet" -> RiviaModeViolet
      else -> RiviaTextSecondary
    }
  val shape = RoundedCornerShape(10.dp)
  Surface(
    color = RiviaSurface2,
    shape = shape,
    border = BorderStroke(1.dp, RiviaBorder),
    modifier = Modifier.fillMaxWidth().clip(shape).clickable(onClick = onCopy),
  ) {
    Column(
      modifier = Modifier.fillMaxWidth().padding(10.dp),
      verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Surface(
          color = RiviaSurface3,
          shape = RoundedCornerShape(6.dp),
          border = BorderStroke(1.dp, RiviaBorder),
        ) {
          Text(
            text = ref.repo,
            fontFamily = ChivoMonoFontFamily,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            color = repoColor,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
          )
        }

        Text(
          text = "${ref.path}:${ref.line}",
          fontFamily = ChivoMonoFontFamily,
          fontSize = 11.sp,
          fontWeight = FontWeight.Medium,
          color = accent,
          modifier = Modifier.weight(1f),
        )

        Icon(
          imageVector = Icons.Outlined.ContentCopy,
          contentDescription = "Copy reference",
          tint = RiviaTextTertiary,
          modifier = Modifier.size(14.dp),
        )
      }

      if (ref.symbol.isNotBlank()) {
        Surface(
          color = RiviaSurface1,
          shape = RoundedCornerShape(6.dp),
          modifier = Modifier.fillMaxWidth(),
        ) {
          Text(
            text = ref.symbol,
            fontFamily = ChivoMonoFontFamily,
            fontSize = 11.sp,
            color = RiviaTextPrimary,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
          )
        }
      }

      if (ref.what.isNotBlank()) {
        Text(
          text = ref.what,
          style = MaterialTheme.typography.bodySmall,
          color = RiviaTextSecondary,
        )
      }
    }
  }
}
