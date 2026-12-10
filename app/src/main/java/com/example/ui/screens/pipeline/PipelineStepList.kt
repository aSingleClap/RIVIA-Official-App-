package com.example.ui.screens.pipeline

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.model.pipeline.Depth
import com.example.model.pipeline.PipelineMap
import com.example.model.pipeline.PipelineNode
import com.example.model.pipeline.PipelinePath
import com.example.model.pipeline.PipelineStep
import com.example.ui.theme.ChivoFontFamily
import com.example.ui.theme.ChivoMonoFontFamily
import com.example.ui.theme.RiviaBorder
import com.example.ui.theme.RiviaSurface1
import com.example.ui.theme.RiviaSurface2
import com.example.ui.theme.RiviaSurface3
import com.example.ui.theme.RiviaTextPrimary
import com.example.ui.theme.RiviaTextSecondary
import com.example.ui.theme.RiviaTextTertiary
import com.example.ui.theme.RiviaWarningAmber

/** Emits the Pipeline step stream rows directly into the screen's single LazyColumn. */
internal fun LazyListScope.pipelineStepList(
  map: PipelineMap,
  path: PipelinePath,
  currentStep: Int,
  depth: Depth,
  accent: Color,
  onSelectStep: (Int) -> Unit,
  onOpenDetails: (Int) -> Unit,
) {
  item(key = "steps_header_${path.id}") {
    Text(
      text = "STEPS",
      fontFamily = ChivoMonoFontFamily,
      fontSize = 11.sp,
      fontWeight = FontWeight.Bold,
      color = RiviaTextTertiary,
      modifier = Modifier.padding(top = 4.dp),
    )
  }

  items(
    items = path.steps,
    key = { step -> "step_${path.id}_${step.n}" },
  ) { step ->
    val node = map.node(step.node)
    if (node != null) {
      PipelineStepRow(
        step = step,
        node = node,
        isCurrent = step.n == currentStep,
        isFuture = step.n > currentStep,
        isFallback = step.edge == "dashed" || path.style == "fallback",
        depth = depth,
        accent = accent,
        onSelect = { onSelectStep(step.n) },
        onOpenDetails = { onOpenDetails(step.n) },
      )
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PipelineStepRow(
  step: PipelineStep,
  node: PipelineNode,
  isCurrent: Boolean,
  isFuture: Boolean,
  isFallback: Boolean,
  depth: Depth,
  accent: Color,
  onSelect: () -> Unit,
  onOpenDetails: () -> Unit,
) {
  val containerColor = if (isCurrent) RiviaSurface3 else RiviaSurface1
  val borderColor = if (isCurrent) RiviaBorder else RiviaBorder.copy(alpha = 0.7f)
  val titleColor = if (isFuture && !isCurrent) RiviaTextSecondary else RiviaTextPrimary
  val shape = RoundedCornerShape(12.dp)

  Surface(
    color = containerColor,
    shape = shape,
    border = BorderStroke(1.dp, borderColor),
    modifier =
      Modifier.fillMaxWidth()
        .clip(shape)
        .clickable(onClick = onSelect)
        .testTag("pipeline_step_${step.n}"),
  ) {
    Column(
      modifier =
        Modifier.fillMaxWidth()
          .drawBehind {
            if (isCurrent) {
              drawRect(
                color = accent,
                topLeft = Offset.Zero,
                size = Size(3.dp.toPx(), size.height),
              )
            }
          }
          .padding(start = 14.dp, end = 12.dp, top = 10.dp, bottom = if (isCurrent) 6.dp else 10.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Text(
          text = step.n.toString().padStart(2, '0'),
          fontFamily = ChivoMonoFontFamily,
          fontSize = 11.sp,
          fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal,
          color = if (isCurrent) accent else RiviaTextTertiary,
          modifier = Modifier.widthIn(min = 20.dp),
        )

        Box(
          modifier =
            Modifier.size(7.dp)
              .clip(CircleShape)
              .background(laneDotColor(node.lane)),
        )

        Column(
          modifier = Modifier.weight(1f),
          verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
          Text(
            text = leveledText(node.title, depth),
            fontFamily = if (depth == Depth.DEVELOPER) ChivoMonoFontFamily else ChivoFontFamily,
            fontSize = if (depth == Depth.DEVELOPER) 13.sp else 14.sp,
            fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Medium,
            color = titleColor,
          )

          if (step.wait.isNotBlank() || isFallback) {
            FlowRow(
              horizontalArrangement = Arrangement.spacedBy(6.dp),
              verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
              if (step.wait.isNotBlank()) {
                Surface(
                  color = RiviaSurface2,
                  shape = RoundedCornerShape(6.dp),
                  border = BorderStroke(1.dp, RiviaBorder),
                ) {
                  Text(
                    text = step.wait,
                    fontFamily = ChivoMonoFontFamily,
                    fontSize = 10.sp,
                    color = RiviaTextSecondary,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                  )
                }
              }

              if (isFallback) {
                DashedFallbackChip()
              }
            }
          }
        }
      }

      if (isCurrent) {
        val rawSummary = stepSummaryText(step, node.text, depth)
        if (depth == Depth.DEVELOPER) {
          Text(
            text = formatDeveloperRefs(rawSummary, node, accent),
            style = MaterialTheme.typography.bodySmall,
            color = RiviaTextSecondary,
          )
        } else {
          Text(
            text = rawSummary,
            style = MaterialTheme.typography.bodySmall,
            color = RiviaTextSecondary,
          )
        }

        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.End,
        ) {
          TextButton(
            onClick = onOpenDetails,
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            modifier = Modifier.testTag("pipeline_details_${step.n}"),
          ) {
            Text(
              text = "Details",
              fontFamily = ChivoMonoFontFamily,
              fontSize = 12.sp,
              fontWeight = FontWeight.Medium,
              color = accent,
            )
          }
        }
      }
    }
  }
}

@Composable
private fun DashedFallbackChip() {
  Box(
    modifier =
      Modifier.drawBehind {
          val radius = 6.dp.toPx()
          drawRoundRect(
            color = RiviaWarningAmber,
            cornerRadius = CornerRadius(radius, radius),
            style =
              Stroke(
                width = 1.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 3.dp.toPx()), 0f),
              ),
          )
        }
        .padding(horizontal = 6.dp, vertical = 2.dp),
  ) {
    Text(
      text = "fallback",
      fontFamily = ChivoMonoFontFamily,
      fontSize = 10.sp,
      fontWeight = FontWeight.Medium,
      color = RiviaWarningAmber,
    )
  }
}
