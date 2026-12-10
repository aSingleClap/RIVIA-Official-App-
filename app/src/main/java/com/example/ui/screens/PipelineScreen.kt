package com.example.ui.screens

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.BuildConfig
import com.example.model.pipeline.Depth
import com.example.model.pipeline.PipelineMap
import com.example.model.pipeline.PipelineMapParser
import com.example.network.PingInfo
import com.example.ui.screens.pipeline.PIPELINE_PLAY_INTERVAL_MS
import com.example.ui.screens.pipeline.PipelineFreshness
import com.example.ui.screens.pipeline.PipelineGraph
import com.example.ui.screens.pipeline.PipelineLayout
import com.example.ui.screens.pipeline.PipelineNodeSheet
import com.example.ui.screens.pipeline.PipelinePlayerState
import com.example.ui.screens.pipeline.depthFromPrefValue
import com.example.ui.screens.pipeline.depthToPrefValue
import com.example.ui.screens.pipeline.freshness
import com.example.ui.screens.pipeline.freshnessMessage
import com.example.ui.screens.pipeline.leveledText
import com.example.ui.screens.pipeline.pipelineStepList
import com.example.ui.theme.AppUiMode
import com.example.ui.theme.ChivoFontFamily
import com.example.ui.theme.ChivoMonoFontFamily
import com.example.ui.theme.RiviaBackground
import com.example.ui.theme.RiviaBorder
import com.example.ui.theme.RiviaOnAccent
import com.example.ui.theme.RiviaSurface1
import com.example.ui.theme.RiviaSurface2
import com.example.ui.theme.RiviaTextPrimary
import com.example.ui.theme.RiviaTextSecondary
import com.example.ui.theme.RiviaTextTertiary
import com.example.ui.theme.RiviaWarningAmber
import com.example.ui.theme.accentColorForMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private const val PIPELINE_PREFS_NAME = "pipeline_prefs"
private const val PIPELINE_DEPTH_KEY = "depth"

@Composable
fun PipelineScreen(
  appUiMode: AppUiMode,
  ping: PingInfo?,
  onBack: () -> Unit,
  initialMap: PipelineMap? = null,
) {
  BackHandler { onBack() }

  val context = LocalContext.current
  val accent = accentColorForMode(appUiMode)

  var isLoading by remember { mutableStateOf(initialMap == null) }
  var loadedMap by remember { mutableStateOf(initialMap) }

  LaunchedEffect(context, initialMap) {
    if (initialMap != null) {
      loadedMap = initialMap
      isLoading = false
      return@LaunchedEffect
    }
    isLoading = true
    val parsed = withContext(Dispatchers.IO) { PipelineMapParser.load(context) }
    loadedMap = parsed
    isLoading = false
  }

  Column(
    modifier =
      Modifier.fillMaxSize()
        .background(RiviaBackground)
        .statusBarsPadding()
        .navigationBarsPadding(),
  ) {
    PipelineTopBar(appUiMode = appUiMode, onBack = onBack)

    val currentMap = loadedMap
    when {
      isLoading -> {
        LinearProgressIndicator(
          color = accent,
          trackColor = RiviaSurface2,
          modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        )
      }
      currentMap == null || currentMap.paths.isEmpty() -> {
        PipelineLoadErrorCard(accent = accent, onBack = onBack)
      }
      else -> {
        PipelineLoadedContent(
          map = currentMap,
          ping = ping,
          accent = accent,
          context = context,
        )
      }
    }
  }
}

@Composable
private fun PipelineTopBar(
  appUiMode: AppUiMode,
  onBack: () -> Unit,
) {
  Surface(color = RiviaBackground, modifier = Modifier.fillMaxWidth()) {
    Row(
      modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween,
    ) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(
          onClick = onBack,
          modifier = Modifier.minimumInteractiveComponentSize().testTag("pipeline_back"),
        ) {
          Icon(
            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
            contentDescription = "Back to chat",
            tint = RiviaTextPrimary,
          )
        }
        Text(
          text = "Pipeline",
          style = MaterialTheme.typography.titleLarge,
          color = RiviaTextPrimary,
          fontWeight = FontWeight.SemiBold,
        )
      }

      Surface(
        shape = RoundedCornerShape(50),
        color = RiviaSurface2,
        border = BorderStroke(1.dp, RiviaBorder),
        modifier = Modifier.padding(end = 12.dp),
      ) {
        Text(
          text = appUiMode.displayName.uppercase(),
          color = RiviaTextSecondary,
          fontFamily = ChivoMonoFontFamily,
          fontSize = 11.sp,
          fontWeight = FontWeight.Bold,
          modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
        )
      }
    }
  }
}

@Composable
private fun PipelineLoadErrorCard(
  accent: Color,
  onBack: () -> Unit,
) {
  Box(
    modifier = Modifier.fillMaxSize().padding(24.dp),
    contentAlignment = Alignment.Center,
  ) {
    Surface(
      shape = RoundedCornerShape(20.dp),
      color = RiviaSurface2,
      border = BorderStroke(1.dp, RiviaBorder),
      modifier = Modifier.widthIn(max = 420.dp).fillMaxWidth(),
    ) {
      Column(
        modifier = Modifier.padding(horizontal = 24.dp, vertical = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
      ) {
        Text(
          text = "The pipeline map couldn't be loaded.",
          style = MaterialTheme.typography.bodyLarge,
          color = RiviaTextPrimary,
          textAlign = TextAlign.Center,
        )
        Button(
          onClick = onBack,
          colors =
            ButtonDefaults.buttonColors(
              containerColor = accent,
              contentColor = RiviaOnAccent,
            ),
          shape = RoundedCornerShape(12.dp),
          modifier = Modifier.fillMaxWidth().minimumInteractiveComponentSize(),
        ) {
          Text(text = "Back to Chat", fontWeight = FontWeight.SemiBold)
        }
      }
    }
  }
}

@Composable
private fun PipelineLoadedContent(
  map: PipelineMap,
  ping: PingInfo?,
  accent: Color,
  context: Context,
) {
  var depth by remember {
    mutableStateOf(readSavedDepth(context))
  }

  val selectDepth: (Depth) -> Unit = { chosen ->
    depth = chosen
    saveDepth(context, chosen)
  }

  var playerState by remember(map) {
    val first = map.paths.first()
    mutableStateOf(
      PipelinePlayerState(
        pathId = first.id,
        stepCount = first.steps.size,
        currentStep = 1,
        isPlaying = false,
      )
    )
  }

  var sheetStepNumber by remember(map) { mutableStateOf<Int?>(null) }

  val currentPath = remember(map, playerState.pathId) {
    map.path(playerState.pathId) ?: map.paths.first()
  }

  val graphLayout = remember(map, currentPath.id) {
    PipelineLayout.compute(map, currentPath)
  }

  val freshnessState = remember(map.meta.tabletCommit, ping) {
    freshness(map.meta.tabletCommit, ping)
  }

  // Advance one step every 1.8 s while playing; stops automatically on the last step.
  LaunchedEffect(playerState.isPlaying, playerState.pathId) {
    if (!playerState.isPlaying) return@LaunchedEffect
    while (playerState.isPlaying) {
      delay(PIPELINE_PLAY_INTERVAL_MS)
      playerState = playerState.onPlayTick()
    }
  }

  val pathChipRowState = rememberLazyListState()
  LaunchedEffect(currentPath.id) {
    val idx = map.paths.indexOfFirst { it.id == currentPath.id }
    if (idx >= 0) {
      pathChipRowState.animateScrollToItem(idx)
    }
  }

  val nextTargetPath =
    remember(map, currentPath.nextPath) {
      currentPath.nextPath?.let { map.path(it) }
    }

  LazyColumn(
    modifier = Modifier.fillMaxSize(),
    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
    verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    // 1. Depth segmented control (Simple / Builder / Developer).
    item(key = "depth_switch") {
      DepthSegmentedControl(
        selected = depth,
        accent = accent,
        onSelect = selectDepth,
      )
    }

    // 2. Freshness line + app version in mono tertiary.
    item(key = "freshness_line") {
      FreshnessLine(
        state = freshnessState,
        mapCommit = map.meta.tabletCommit,
        tabletCommit = ping?.server,
        depth = depth,
        accent = accent,
      )
    }

    // 3. Path chips + selected path summary at the active depth.
    item(key = "path_selector") {
      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        LazyRow(
          state = pathChipRowState,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          modifier = Modifier.fillMaxWidth(),
        ) {
          items(items = map.paths, key = { it.id }) { path ->
            val selected = path.id == currentPath.id
            val shape = RoundedCornerShape(50)
            Surface(
              color = if (selected) accent else RiviaSurface2,
              shape = shape,
              border = if (selected) null else BorderStroke(1.dp, RiviaBorder),
              modifier =
                Modifier.clip(shape)
                  .clickable {
                    playerState = playerState.switchPath(path.id, path.steps.size)
                    sheetStepNumber = null
                  }
                  .testTag("pipeline_path_${path.id}"),
            ) {
              Text(
                text = leveledText(path.title, depth),
                fontFamily = if (depth == Depth.DEVELOPER) ChivoMonoFontFamily else ChivoFontFamily,
                fontSize = 12.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color = if (selected) RiviaOnAccent else RiviaTextSecondary,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
              )
            }
          }
        }

        Text(
          text = leveledText(currentPath.summary, depth),
          style = MaterialTheme.typography.bodySmall,
          color = RiviaTextSecondary,
        )
      }
    }

    // 4. Interactive line graph (single LazyColumn item).
    item(key = "pipeline_graph") {
      PipelineGraph(
        path = currentPath,
        layout = graphLayout,
        currentStep = playerState.currentStep,
        depth = depth,
        accent = accent,
        onNodeTap = { stepN ->
          playerState = playerState.selectStep(stepN)
          sheetStepNumber = stepN
        },
      )
    }

    // 5. Playback controls (one row) + optional "Continue in <next path>" on the last step.
    item(key = "playback_controls") {
      Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        PlaybackControlsRow(
          playerState = playerState,
          accent = accent,
          onBack = { playerState = playerState.back() },
          onTogglePlay = { playerState = playerState.togglePlay() },
          onNext = { playerState = playerState.next() },
        )

        if (nextTargetPath != null && playerState.isAtEnd) {
          Button(
            onClick = {
              playerState = playerState.switchPath(nextTargetPath.id, nextTargetPath.steps.size)
              sheetStepNumber = null
            },
            colors =
              ButtonDefaults.buttonColors(
                containerColor = accent,
                contentColor = RiviaOnAccent,
              ),
            shape = RoundedCornerShape(12.dp),
            modifier =
              Modifier.fillMaxWidth()
                .minimumInteractiveComponentSize()
                .testTag("pipeline_next_path"),
          ) {
            Text(
              text = "Continue in ${leveledText(nextTargetPath.title, depth)}",
              fontWeight = FontWeight.SemiBold,
            )
            Spacer(modifier = Modifier.width(6.dp))
            Icon(
              imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
              contentDescription = null,
              modifier = Modifier.size(18.dp),
            )
          }
        }
      }
    }

    // 6. Step list (the "event stream").
    pipelineStepList(
      map = map,
      path = currentPath,
      currentStep = playerState.currentStep,
      depth = depth,
      accent = accent,
      onSelectStep = { stepN -> playerState = playerState.selectStep(stepN) },
      onOpenDetails = { stepN ->
        playerState = playerState.selectStep(stepN)
        sheetStepNumber = stepN
      },
    )

    item(key = "bottom_spacer") {
      Spacer(modifier = Modifier.height(16.dp))
    }
  }

  // Detail bottom sheet when a node or "Details" button is tapped.
  val openStepNum = sheetStepNumber
  if (openStepNum != null) {
    val step = currentPath.steps.firstOrNull { it.n == openStepNum }
    val node = step?.let { map.node(it.node) }
    if (step != null && node != null) {
      PipelineNodeSheet(
        step = step,
        node = node,
        lane = map.lane(node.lane),
        initialDepth = depth,
        accent = accent,
        onDismiss = { sheetStepNumber = null },
      )
    }
  }
}

@Composable
private fun DepthSegmentedControl(
  selected: Depth,
  accent: Color,
  onSelect: (Depth) -> Unit,
) {
  Surface(
    color = RiviaSurface1,
    shape = RoundedCornerShape(12.dp),
    border = BorderStroke(1.dp, RiviaBorder),
    modifier = Modifier.fillMaxWidth(),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth().padding(3.dp),
      horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
      val segments =
        listOf(
          Triple(Depth.SIMPLE, "Simple", "pipeline_depth_simple"),
          Triple(Depth.BUILDER, "Builder", "pipeline_depth_builder"),
          Triple(Depth.DEVELOPER, "Developer", "pipeline_depth_developer"),
        )
      segments.forEach { (depthValue, label, tag) ->
        val isSelected = selected == depthValue
        val shape = RoundedCornerShape(9.dp)
        Box(
          modifier =
            Modifier.weight(1f)
              .clip(shape)
              .background(if (isSelected) accent else Color.Transparent)
              .clickable { onSelect(depthValue) }
              .padding(vertical = 8.dp)
              .testTag(tag),
          contentAlignment = Alignment.Center,
        ) {
          Text(
            text = label,
            fontFamily = ChivoFontFamily,
            fontSize = 13.sp,
            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
            color = if (isSelected) RiviaOnAccent else RiviaTextSecondary,
          )
        }
      }
    }
  }
}

@Composable
private fun FreshnessLine(
  state: PipelineFreshness,
  mapCommit: String,
  tabletCommit: String?,
  depth: Depth,
  accent: Color,
) {
  val dotColor =
    when (state) {
      PipelineFreshness.MATCH -> accent
      PipelineFreshness.DIFFERENT -> RiviaWarningAmber
      PipelineFreshness.UNKNOWN -> RiviaTextTertiary
    }
  val textColor =
    if (state == PipelineFreshness.DIFFERENT) RiviaWarningAmber else RiviaTextSecondary

  Row(
    modifier = Modifier.fillMaxWidth().testTag("pipeline_freshness"),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    Box(
      modifier = Modifier.size(7.dp).clip(CircleShape).background(dotColor),
    )
    Text(
      text = freshnessMessage(state, mapCommit, tabletCommit, depth),
      style = MaterialTheme.typography.bodySmall,
      color = textColor,
      modifier = Modifier.weight(1f),
    )
    Text(
      text = "v${BuildConfig.VERSION_NAME}",
      fontFamily = ChivoMonoFontFamily,
      fontSize = 11.sp,
      color = RiviaTextTertiary,
    )
  }
}

@Composable
private fun PlaybackControlsRow(
  playerState: PipelinePlayerState,
  accent: Color,
  onBack: () -> Unit,
  onTogglePlay: () -> Unit,
  onNext: () -> Unit,
) {
  Row(
    modifier = Modifier.fillMaxWidth(),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    Surface(
      color = RiviaSurface2,
      shape = RoundedCornerShape(10.dp),
      border = BorderStroke(1.dp, RiviaBorder),
    ) {
      IconButton(
        onClick = onBack,
        enabled = playerState.canGoBack,
        modifier = Modifier.size(38.dp).testTag("pipeline_prev"),
      ) {
        Icon(
          imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
          contentDescription = "Back",
          tint =
            if (playerState.canGoBack) RiviaTextPrimary else RiviaTextTertiary.copy(alpha = 0.35f),
        )
      }
    }

    Button(
      onClick = onTogglePlay,
      colors =
        ButtonDefaults.buttonColors(
          containerColor = accent,
          contentColor = RiviaOnAccent,
        ),
      shape = RoundedCornerShape(10.dp),
      contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
      modifier = Modifier.height(38.dp).testTag("pipeline_play"),
    ) {
      Icon(
        imageVector = if (playerState.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
        contentDescription = if (playerState.isPlaying) "Pause" else "Play",
        modifier = Modifier.size(18.dp),
      )
      Spacer(modifier = Modifier.width(4.dp))
      Text(
        text = if (playerState.isPlaying) "Pause" else "Play",
        fontSize = 13.sp,
        fontWeight = FontWeight.SemiBold,
      )
    }

    Surface(
      color = RiviaSurface2,
      shape = RoundedCornerShape(10.dp),
      border = BorderStroke(1.dp, RiviaBorder),
    ) {
      IconButton(
        onClick = onNext,
        enabled = playerState.canGoNext,
        modifier = Modifier.size(38.dp).testTag("pipeline_next"),
      ) {
        Icon(
          imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
          contentDescription = "Next",
          tint =
            if (playerState.canGoNext) RiviaTextPrimary else RiviaTextTertiary.copy(alpha = 0.35f),
        )
      }
    }

    Spacer(modifier = Modifier.weight(1f))

    Text(
      text = "Step ${playerState.currentStep} of ${playerState.stepCount}",
      fontFamily = ChivoMonoFontFamily,
      fontSize = 12.sp,
      fontWeight = FontWeight.Medium,
      color = RiviaTextSecondary,
    )
  }
}

private fun readSavedDepth(context: Context): Depth =
  try {
    val prefs = context.getSharedPreferences(PIPELINE_PREFS_NAME, Context.MODE_PRIVATE)
    depthFromPrefValue(prefs.getString(PIPELINE_DEPTH_KEY, null))
  } catch (_: Throwable) {
    Depth.SIMPLE
  }

private fun saveDepth(context: Context, depth: Depth) {
  try {
    context
      .getSharedPreferences(PIPELINE_PREFS_NAME, Context.MODE_PRIVATE)
      .edit()
      .putString(PIPELINE_DEPTH_KEY, depthToPrefValue(depth))
      .apply()
  } catch (_: Throwable) {
    // Ignore SharedPreferences failures; keep the selected depth in memory.
  }
}
