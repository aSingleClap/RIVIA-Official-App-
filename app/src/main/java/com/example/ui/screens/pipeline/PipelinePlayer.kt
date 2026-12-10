package com.example.ui.screens.pipeline

import com.example.model.pipeline.Depth
import com.example.model.pipeline.Leveled
import com.example.model.pipeline.PipelineStep

/** Auto-advance interval when stepping through a path with Play. */
const val PIPELINE_PLAY_INTERVAL_MS = 1800L

/**
 * Pure Kotlin state for the Pipeline step-through controls.
 *
 * [currentStep] is 1-based in `1..stepCount` and can be set directly via [selectStep]
 * so a later live-events mode can drive the graph and step stream from outside.
 */
data class PipelinePlayerState(
  val pathId: String,
  val stepCount: Int,
  val currentStep: Int = 1,
  val isPlaying: Boolean = false,
) {
  val canGoBack: Boolean
    get() = stepCount > 0 && currentStep > 1

  val canGoNext: Boolean
    get() = stepCount > 0 && currentStep < stepCount

  val isAtEnd: Boolean
    get() = stepCount <= 0 || currentStep >= stepCount

  fun next(): PipelinePlayerState {
    if (stepCount <= 0) return copy(currentStep = 1, isPlaying = false)
    val nextStep = (currentStep + 1).coerceAtMost(stepCount)
    val keepPlaying = isPlaying && nextStep < stepCount
    return copy(currentStep = nextStep, isPlaying = keepPlaying)
  }

  fun back(): PipelinePlayerState {
    if (stepCount <= 0) return copy(currentStep = 1, isPlaying = false)
    val prevStep = (currentStep - 1).coerceAtLeast(1)
    return copy(currentStep = prevStep, isPlaying = false)
  }

  /** Sets the current 1-based step directly (clamped to `1..stepCount`). */
  fun selectStep(step: Int, stopPlaying: Boolean = true): PipelinePlayerState {
    if (stepCount <= 0) return copy(currentStep = 1, isPlaying = false)
    val clamped = step.coerceIn(1, stepCount)
    val playing = if (stopPlaying || clamped >= stepCount) false else isPlaying
    return copy(currentStep = clamped, isPlaying = playing)
  }

  /** Toggles Play/Pause. Tapping Play while on the last step restarts from step 1. */
  fun togglePlay(): PipelinePlayerState {
    if (stepCount <= 1) return copy(isPlaying = false)
    if (isPlaying) return copy(isPlaying = false)
    val startStep = if (currentStep >= stepCount) 1 else currentStep
    return copy(currentStep = startStep, isPlaying = true)
  }

  fun stopPlaying(): PipelinePlayerState = copy(isPlaying = false)

  /** Advances one step while playing and stops automatically on the last step. */
  fun onPlayTick(): PipelinePlayerState {
    if (!isPlaying) return this
    if (stepCount <= 0 || currentStep >= stepCount) return copy(isPlaying = false)
    val nextStep = currentStep + 1
    return copy(currentStep = nextStep, isPlaying = nextStep < stepCount)
  }

  /** Switches to another path: resets to step 1 and stops playing. */
  fun switchPath(newPathId: String, newStepCount: Int): PipelinePlayerState =
    PipelinePlayerState(
      pathId = newPathId,
      stepCount = newStepCount.coerceAtLeast(0),
      currentStep = 1,
      isPlaying = false,
    )
}

/** Resolves a [Leveled] string at the selected [Depth]. */
fun leveledText(leveled: Leveled, depth: Depth): String = leveled.at(depth)

/** Text shown in the highlighted step row: the step note if present, otherwise the node's text. */
fun stepSummaryText(step: PipelineStep, nodeText: Leveled, depth: Depth): String =
  leveledText(step.note ?: nodeText, depth)

/** Accessibility description for the graph at the current step. */
fun graphContentDescription(
  stepNumber: Int,
  totalSteps: Int,
  laneTitle: String,
  nodeTitle: String,
): String = "Step $stepNumber of $totalSteps: $laneTitle, $nodeTitle"

/** Persisted preference key mapping for [Depth]. */
fun depthToPrefValue(depth: Depth): String =
  when (depth) {
    Depth.SIMPLE -> "simple"
    Depth.BUILDER -> "builder"
    Depth.DEVELOPER -> "developer"
  }

fun depthFromPrefValue(raw: String?): Depth =
  when (raw?.trim()?.lowercase()) {
    "builder" -> Depth.BUILDER
    "developer" -> Depth.DEVELOPER
    else -> Depth.SIMPLE
  }
