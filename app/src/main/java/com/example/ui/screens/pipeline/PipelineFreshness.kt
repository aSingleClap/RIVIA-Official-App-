package com.example.ui.screens.pipeline

import com.example.model.pipeline.Depth
import com.example.network.PingInfo

/** Comparison between the bundled map's tablet commit and the tablet's last ping. */
enum class PipelineFreshness {
  MATCH,
  DIFFERENT,
  UNKNOWN,
}

private val SEVEN_HEX_REGEX = Regex("^[0-9a-fA-F]{7}$")

/**
 * Compares [mapCommit] against [ping]'s server commit SHA.
 *
 * Returns [PipelineFreshness.UNKNOWN] when [ping] is null, when `ping.server` is `"unknown"`,
 * or when either commit is not exactly 7 hex characters.
 */
fun freshness(mapCommit: String, ping: PingInfo?): PipelineFreshness {
  if (ping == null) return PipelineFreshness.UNKNOWN
  val tabletSha = ping.server.trim()
  if (tabletSha.equals("unknown", ignoreCase = true)) return PipelineFreshness.UNKNOWN
  if (!SEVEN_HEX_REGEX.matches(tabletSha)) return PipelineFreshness.UNKNOWN
  val mapSha = mapCommit.trim()
  if (!SEVEN_HEX_REGEX.matches(mapSha)) return PipelineFreshness.UNKNOWN
  return if (mapSha.equals(tabletSha, ignoreCase = true)) {
    PipelineFreshness.MATCH
  } else {
    PipelineFreshness.DIFFERENT
  }
}

/** One-line freshness status message tailored to the active [Depth]. */
fun freshnessMessage(
  state: PipelineFreshness,
  mapCommit: String,
  tabletCommit: String?,
  depth: Depth,
): String {
  val mapSha = mapCommit.trim()
  val tabletSha = tabletCommit?.trim().orEmpty()
  return when (state) {
    PipelineFreshness.MATCH ->
      if (depth == Depth.SIMPLE) {
        "Up to date with Rivia's tablet."
      } else {
        "Matches the tablet's current version ($tabletSha)."
      }
    PipelineFreshness.DIFFERENT ->
      if (depth == Depth.SIMPLE) {
        "Rivia's tablet has been updated since this map was made; a few details may differ."
      } else {
        "The tablet has been updated since this map was checked (map $mapSha, tablet $tabletSha). A few details may differ."
      }
    PipelineFreshness.UNKNOWN ->
      "Can't reach the tablet to compare versions right now."
  }
}
