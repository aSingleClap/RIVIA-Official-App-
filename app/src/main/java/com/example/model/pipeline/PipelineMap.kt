package com.example.model.pipeline

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * The Pipeline map (assets/pipeline/pipeline_map.json): how Rivia works from your input to her output, readable at three
 * depths. This file is only the data shape; the screen that draws it comes later. Node ids are stable on purpose: a
 * later step lights nodes up from live events by id.
 */
enum class Depth { SIMPLE, BUILDER, DEVELOPER }

/** One text written three times: for anyone, for a builder, and for a developer (exact, file by file). */
@Serializable
data class Leveled(
  val simple: String = "",
  val builder: String = "",
  val developer: String = "",
) {
  fun at(depth: Depth): String =
    when (depth) {
      Depth.SIMPLE -> simple
      Depth.BUILDER -> builder
      Depth.DEVELOPER -> developer
    }
}

@Serializable
data class PipelineMeta(
  @SerialName("tablet_commit") val tabletCommit: String = "",
  @SerialName("checked_on") val checkedOn: String = "",
)

@Serializable
data class PipelineLane(
  val id: String,
  val title: Leveled,
  val about: Leveled,
)

/**
 * A place in the code. repo is "app" (path under app/src/main/java/com/example/), "tablet" (path under tablet/ in
 * rivia-hub) or "bin" (a file name in the tablet's ~/bin). symbol is a literal piece of the code on that line.
 */
@Serializable
data class PipelineRef(
  val repo: String,
  val path: String,
  val line: Int,
  val symbol: String,
  val what: String = "",
) {
  val fileName: String
    get() = path.substringAfterLast('/')
}

@Serializable
data class PipelineNode(
  val id: String,
  val lane: String,
  val title: Leveled,
  val text: Leveled,
  val timing: String? = null,
  val switches: List<String> = emptyList(),
  val routes: List<String> = emptyList(),
  val stores: List<String> = emptyList(),
  val fallback: Leveled? = null,
  val refs: List<PipelineRef> = emptyList(),
)

@Serializable
data class PipelineStep(
  val n: Int,
  val node: String,
  /** Earlier step numbers this step follows. Null (left out) means the step before it; empty means a starting point. */
  val from: List<Int>? = null,
  /** Earlier steps this one waits for (drawn dotted, "waits for"). */
  val joins: List<Int> = emptyList(),
  val edge: String = "solid",
  val wait: String = "",
  val note: Leveled? = null,
) {
  fun fromSteps(): List<Int> = from ?: if (n <= 1) emptyList() else listOf(n - 1)
}

@Serializable
data class PipelinePath(
  val id: String,
  val title: Leveled,
  val summary: Leveled,
  val style: String = "normal",
  @SerialName("next_path") val nextPath: String? = null,
  val steps: List<PipelineStep> = emptyList(),
)

@Serializable
data class PipelineMap(
  val schema: Int,
  val meta: PipelineMeta = PipelineMeta(),
  val lanes: List<PipelineLane> = emptyList(),
  val nodes: List<PipelineNode> = emptyList(),
  val paths: List<PipelinePath> = emptyList(),
) {
  fun node(id: String): PipelineNode? = nodes.firstOrNull { it.id == id }

  fun lane(id: String): PipelineLane? = lanes.firstOrNull { it.id == id }

  fun path(id: String): PipelinePath? = paths.firstOrNull { it.id == id }
}
