package com.example.model.pipeline

import android.content.Context
import kotlinx.serialization.json.Json

/** Reads the Pipeline map asset. The screen and the unit test use the same parse(). */
object PipelineMapParser {
  const val ASSET = "pipeline/pipeline_map.json"

  private val format = Json { ignoreUnknownKeys = true }

  private val refPlaceholder = Regex("""\[\[(\d+)]]""")

  /** Parses the map JSON. Throws on malformed JSON (load() catches it). */
  fun parse(json: String): PipelineMap = format.decodeFromString(PipelineMap.serializer(), json)

  /** The map from the app's assets, or null on any error. Never throws. */
  fun load(context: Context): PipelineMap? =
    try {
      context.assets.open(ASSET).bufferedReader(Charsets.UTF_8).use { parse(it.readText()) }
    } catch (_: Exception) {
      null
    }

  /**
   * Turns each [[n]] in a developer text into "<file name>:<line>" from node.refs[n-1] (1-based), e.g.
   * "ChatScreen.kt:592". An index outside the refs is left as written.
   */
  fun renderRefs(text: String, node: PipelineNode): String =
    refPlaceholder.replace(text) { m ->
      val index = m.groupValues[1].toIntOrNull()
      val ref = if (index != null && index >= 1) node.refs.getOrNull(index - 1) else null
      if (ref == null) m.value else "${ref.fileName}:${ref.line}"
    }
}
