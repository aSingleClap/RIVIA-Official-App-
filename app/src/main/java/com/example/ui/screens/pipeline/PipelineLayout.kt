package com.example.ui.screens.pipeline

import com.example.model.pipeline.PipelineLane
import com.example.model.pipeline.PipelineMap
import com.example.model.pipeline.PipelineNode
import com.example.model.pipeline.PipelinePath
import com.example.model.pipeline.PipelineStep
import kotlin.math.hypot

/**
 * Pure Kotlin layout calculator for the Pipeline graph.
 *
 * Lanes are horizontal rows in map order, and time flows left to right by column:
 * - A starting step (empty [PipelineStep.fromSteps], including n > 1 with explicit `from = []`) sits in column 0.
 * - Any other step sits in `1 + max(column of its "from" steps)`.
 * - Steps sharing the same (column, lane) stack vertically into distinct slots inside that lane,
 *   and each lane grows vertically to fit its most crowded column.
 */
object PipelineLayoutMetrics {
  const val NODE_WIDTH_DP = 112f
  const val NODE_HEIGHT_DP = 44f
  const val COLUMN_GAP_DP = 40f
  const val SLOT_GAP_DP = 6f
  const val LANE_VERTICAL_PADDING_DP = 8f
  const val EMPTY_LANE_HEIGHT_DP = 40f
  const val CANVAS_HORIZONTAL_PADDING_DP = 16f

  fun laneHeightDp(maxSlots: Int): Float =
    if (maxSlots <= 0) {
      EMPTY_LANE_HEIGHT_DP
    } else {
      LANE_VERTICAL_PADDING_DP * 2f +
        maxSlots * NODE_HEIGHT_DP +
        (maxSlots - 1) * SLOT_GAP_DP
    }
}

data class LaneLayout(
  val lane: PipelineLane,
  val index: Int,
  val maxSlots: Int,
  val topDp: Float,
  val heightDp: Float,
) {
  val bottomDp: Float
    get() = topDp + heightDp
}

data class StepPosition(
  val step: PipelineStep,
  val node: PipelineNode,
  val laneId: String,
  val laneIndex: Int,
  val column: Int,
  val slot: Int,
  val leftDp: Float,
  val topDp: Float,
  val widthDp: Float,
  val heightDp: Float,
) {
  val rightDp: Float
    get() = leftDp + widthDp

  val bottomDp: Float
    get() = topDp + heightDp

  val centerXDp: Float
    get() = leftDp + widthDp / 2f

  val centerYDp: Float
    get() = topDp + heightDp / 2f
}

data class PipelineGraphLayout(
  val pathId: String,
  val lanes: List<LaneLayout>,
  val steps: List<StepPosition>,
  val columnCount: Int,
  val totalWidthDp: Float,
  val totalHeightDp: Float,
) {
  private val byStepNumber: Map<Int, StepPosition> = steps.associateBy { it.step.n }
  private val byLaneId: Map<String, LaneLayout> = lanes.associateBy { it.lane.id }

  fun positionFor(stepNumber: Int): StepPosition? = byStepNumber[stepNumber]

  fun laneFor(laneId: String): LaneLayout? = byLaneId[laneId]
}

private data class PlacedRaw(
  val step: PipelineStep,
  val node: PipelineNode,
  val laneId: String,
  val laneIndex: Int,
  val column: Int,
  val slot: Int,
)

object PipelineLayout {
  fun compute(map: PipelineMap, path: PipelinePath): PipelineGraphLayout =
    compute(
      lanes = map.lanes,
      nodesById = map.nodes.associateBy { it.id },
      path = path,
    )

  fun compute(
    lanes: List<PipelineLane>,
    nodesById: Map<String, PipelineNode>,
    path: PipelinePath,
  ): PipelineGraphLayout {
    val orderedSteps = path.steps.sortedBy { it.n }
    val stepByN = orderedSteps.associateBy { it.n }
    val columnMemo = mutableMapOf<Int, Int>()
    val visiting = mutableSetOf<Int>()

    fun columnOf(stepN: Int): Int {
      columnMemo[stepN]?.let { return it }
      if (!visiting.add(stepN)) return 0
      val step = stepByN[stepN]
      val froms = step?.fromSteps().orEmpty().filter { it in stepByN }
      val col =
        if (froms.isEmpty()) {
          0
        } else {
          1 + froms.maxOf { columnOf(it) }
        }
      visiting.remove(stepN)
      columnMemo[stepN] = col
      return col
    }

    val laneIndexById = lanes.mapIndexed { idx, lane -> lane.id to idx }.toMap()
    val slotCounts = mutableMapOf<Pair<String, Int>, Int>()

    val rawPlacements = mutableListOf<PlacedRaw>()
    for (step in orderedSteps) {
      val node = nodesById[step.node] ?: continue
      val laneIndex = laneIndexById[node.lane] ?: continue
      val col = columnOf(step.n)
      val key = node.lane to col
      val slot = slotCounts[key] ?: 0
      slotCounts[key] = slot + 1
      rawPlacements.add(
        PlacedRaw(
          step = step,
          node = node,
          laneId = node.lane,
          laneIndex = laneIndex,
          column = col,
          slot = slot,
        )
      )
    }

    val maxSlotsByLane = mutableMapOf<String, Int>()
    for ((laneCol, count) in slotCounts) {
      val laneId = laneCol.first
      val currentMax = maxSlotsByLane[laneId] ?: 0
      if (count > currentMax) {
        maxSlotsByLane[laneId] = count
      }
    }

    var runningY = 0f
    val laneLayouts =
      lanes.mapIndexed { idx, lane ->
        val maxSlots = maxSlotsByLane[lane.id] ?: 0
        val height = PipelineLayoutMetrics.laneHeightDp(maxSlots)
        val layout =
          LaneLayout(
            lane = lane,
            index = idx,
            maxSlots = maxSlots,
            topDp = runningY,
            heightDp = height,
          )
        runningY += height
        layout
      }

    val laneLayoutById = laneLayouts.associateBy { it.lane.id }
    val positions =
      rawPlacements.map { raw ->
        val laneLayout = laneLayoutById.getValue(raw.laneId)
        val leftDp =
          PipelineLayoutMetrics.CANVAS_HORIZONTAL_PADDING_DP +
            raw.column * (PipelineLayoutMetrics.NODE_WIDTH_DP + PipelineLayoutMetrics.COLUMN_GAP_DP)
        val topDp =
          laneLayout.topDp +
            PipelineLayoutMetrics.LANE_VERTICAL_PADDING_DP +
            raw.slot * (PipelineLayoutMetrics.NODE_HEIGHT_DP + PipelineLayoutMetrics.SLOT_GAP_DP)
        StepPosition(
          step = raw.step,
          node = raw.node,
          laneId = raw.laneId,
          laneIndex = raw.laneIndex,
          column = raw.column,
          slot = raw.slot,
          leftDp = leftDp,
          topDp = topDp,
          widthDp = PipelineLayoutMetrics.NODE_WIDTH_DP,
          heightDp = PipelineLayoutMetrics.NODE_HEIGHT_DP,
        )
      }

    val columnCount = if (positions.isEmpty()) 0 else positions.maxOf { it.column } + 1
    val totalWidthDp =
      if (columnCount == 0) {
        PipelineLayoutMetrics.CANVAS_HORIZONTAL_PADDING_DP * 2f
      } else {
        PipelineLayoutMetrics.CANVAS_HORIZONTAL_PADDING_DP * 2f +
          columnCount * PipelineLayoutMetrics.NODE_WIDTH_DP +
          (columnCount - 1) * PipelineLayoutMetrics.COLUMN_GAP_DP
      }

    return PipelineGraphLayout(
      pathId = path.id,
      lanes = laneLayouts,
      steps = positions,
      columnCount = columnCount,
      totalWidthDp = totalWidthDp,
      totalHeightDp = runningY,
    )
  }

  /** Hit-tests unscaled layout dp coordinates against rendered step boxes. */
  fun findStepAt(
    layout: PipelineGraphLayout,
    xDp: Float,
    yDp: Float,
    touchPaddingDp: Float = 4f,
  ): StepPosition? {
    layout.steps.firstOrNull { pos ->
      xDp >= pos.leftDp && xDp <= pos.rightDp && yDp >= pos.topDp && yDp <= pos.bottomDp
    }?.let { return it }

    return layout.steps
      .filter { pos ->
        xDp >= pos.leftDp - touchPaddingDp &&
          xDp <= pos.rightDp + touchPaddingDp &&
          yDp >= pos.topDp - touchPaddingDp &&
          yDp <= pos.bottomDp + touchPaddingDp
      }
      .minByOrNull { pos -> hypot(xDp - pos.centerXDp, yDp - pos.centerYDp) }
  }
}
