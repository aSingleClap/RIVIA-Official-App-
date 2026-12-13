package com.example

import com.example.model.pipeline.Depth
import com.example.model.pipeline.Leveled
import com.example.model.pipeline.PipelineMap
import com.example.model.pipeline.PipelineMapParser
import com.example.model.pipeline.PipelineStep
import com.example.network.PingInfo
import com.example.ui.screens.pipeline.MAX_ZOOM
import com.example.ui.screens.pipeline.MIN_ZOOM
import com.example.ui.screens.pipeline.PipelineFreshness
import com.example.ui.screens.pipeline.PipelineLayout
import com.example.ui.screens.pipeline.PipelineLayoutMetrics
import com.example.ui.screens.pipeline.PipelinePlayerState
import com.example.ui.screens.pipeline.depthFromPrefValue
import com.example.ui.screens.pipeline.depthToPrefValue
import com.example.ui.screens.pipeline.freshness
import com.example.ui.screens.pipeline.freshnessMessage
import com.example.ui.screens.pipeline.graphContentDescription
import com.example.ui.screens.pipeline.leveledText
import com.example.ui.screens.pipeline.stepSummaryText
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure JVM unit tests for the Pipeline screen layout, player, freshness, depth helper, and offline boundary. */
class PipelineScreenLogicTest {
  private fun mainDir(): File {
    val base = File(System.getProperty("user.dir") ?: ".")
    val dir = listOf(File(base, "src/main"), File(base, "app/src/main")).firstOrNull { it.isDirectory }
    assertNotNull("Could not find src/main under ${base.absolutePath}", dir)
    return dir!!
  }

  private fun realMap(): PipelineMap {
    val raw = File(mainDir(), "assets/" + PipelineMapParser.ASSET).readText(Charsets.UTF_8)
    return PipelineMapParser.parse(raw)
  }

  private fun pingWithServer(server: String): PingInfo =
    PingInfo(
      server = server,
      startedAt = 0L,
      switches = emptyMap(),
      routes = emptySet(),
      lateCopyMin = 30,
    )

  @Test
  fun pipelineLayoutCoversEveryPathInRealAsset() {
    val map = realMap()
    assertEquals(10, map.paths.size)

    for (path in map.paths) {
      val layout = PipelineLayout.compute(map, path)
      assertEquals("path ${path.id}: lane order", map.lanes.map { it.id }, layout.lanes.map { it.lane.id })
      assertEquals("path ${path.id}: every step must get a position", path.steps.size, layout.steps.size)

      val occupied = mutableSetOf<Triple<Int, String, Int>>()
      for (step in path.steps) {
        val pos = layout.positionFor(step.n)
        assertNotNull("path ${path.id}: missing position for step ${step.n}", pos)
        pos!!

        val fromSteps = step.fromSteps()
        if (fromSteps.isEmpty()) {
          assertEquals("path ${path.id}: start step ${step.n} must be in column 0", 0, pos.column)
        } else {
          for (srcN in fromSteps) {
            val srcPos = layout.positionFor(srcN)
            assertNotNull("path ${path.id}: missing source step $srcN", srcPos)
            assertTrue(
              "path ${path.id}: edge $srcN (col ${srcPos!!.column}) -> ${step.n} (col ${pos.column}) must increase column",
              pos.column > srcPos.column,
            )
          }
        }

        val key = Triple(pos.column, pos.laneId, pos.slot)
        assertTrue("path ${path.id}: duplicate (column, lane, slot) $key", occupied.add(key))

        val laneLayout = layout.laneFor(pos.laneId)
        assertNotNull("path ${path.id}: missing lane layout for ${pos.laneId}", laneLayout)
        assertTrue("path ${path.id}: step ${step.n} top outside lane", pos.topDp >= laneLayout!!.topDp)
        assertTrue("path ${path.id}: step ${step.n} bottom outside lane", pos.bottomDp <= laneLayout.bottomDp)
      }

      for (laneLayout in layout.lanes) {
        if (laneLayout.maxSlots > 0) {
          val requiredHeight =
            laneLayout.maxSlots * PipelineLayoutMetrics.NODE_HEIGHT_DP +
              (laneLayout.maxSlots - 1) * PipelineLayoutMetrics.SLOT_GAP_DP
          assertTrue(
            "path ${path.id}: lane ${laneLayout.lane.id} height ${laneLayout.heightDp} < required $requiredHeight",
            laneLayout.heightDp >= requiredHeight,
          )
        } else {
          assertTrue("path ${path.id}: empty lane ${laneLayout.lane.id} must have positive height", laneLayout.heightDp > 0f)
        }
      }

      val expectedTotalHeight = layout.lanes.sumOf { it.heightDp.toDouble() }
      assertEquals(expectedTotalHeight, layout.totalHeightDp.toDouble(), 0.01)
    }
  }

  @Test
  fun pipelineLayoutHitTestFindsEveryStepCenter() {
    val map = realMap()
    val typed = map.path("typed")
    assertNotNull(typed)
    val layout = PipelineLayout.compute(map, typed!!)
    for (pos in layout.steps) {
      val hit = PipelineLayout.findStepAt(layout, pos.centerXDp, pos.centerYDp)
      assertNotNull("Expected hit at center of step ${pos.step.n}", hit)
      assertEquals(pos.step.n, hit!!.step.n)
    }
  }

  @Test
  fun playerNextAndBackStopAtEnds() {
    var state = PipelinePlayerState(pathId = "dictation", stepCount = 3)
    assertEquals(1, state.currentStep)
    assertFalse(state.canGoBack)
    assertTrue(state.canGoNext)

    state = state.back()
    assertEquals(1, state.currentStep)

    state = state.next()
    assertEquals(2, state.currentStep)
    assertTrue(state.canGoBack)
    assertTrue(state.canGoNext)

    state = state.next()
    assertEquals(3, state.currentStep)
    assertTrue(state.canGoBack)
    assertFalse(state.canGoNext)
    assertTrue(state.isAtEnd)

    state = state.next()
    assertEquals(3, state.currentStep)

    state = state.back().back().back()
    assertEquals(1, state.currentStep)
  }

  @Test
  fun playerPlayStopsOnLastStep() {
    var state = PipelinePlayerState(pathId = "dictation", stepCount = 3)
    state = state.togglePlay()
    assertTrue(state.isPlaying)
    assertEquals(1, state.currentStep)

    state = state.onPlayTick()
    assertEquals(2, state.currentStep)
    assertTrue(state.isPlaying)

    state = state.onPlayTick()
    assertEquals(3, state.currentStep)
    assertFalse("Play must stop automatically on the last step", state.isPlaying)

    state = state.onPlayTick()
    assertEquals(3, state.currentStep)
    assertFalse(state.isPlaying)

    // Tapping Play again from the last step restarts from step 1.
    state = state.togglePlay()
    assertEquals(1, state.currentStep)
    assertTrue(state.isPlaying)

    // Tapping Play while playing pauses.
    state = state.togglePlay()
    assertEquals(1, state.currentStep)
    assertFalse(state.isPlaying)
  }

  @Test
  fun playerChangingPathResetsToStepOneAndStopsPlaying() {
    val playing = PipelinePlayerState(pathId = "typed", stepCount = 27, currentStep = 17, isPlaying = true)
    val switched = playing.switchPath("offline", 14)
    assertEquals("offline", switched.pathId)
    assertEquals(14, switched.stepCount)
    assertEquals(1, switched.currentStep)
    assertFalse(switched.isPlaying)
  }

  @Test
  fun playerDirectStepSelectionClampsToValidRange() {
    val base = PipelinePlayerState(pathId = "photo", stepCount = 13, currentStep = 4, isPlaying = true)

    assertEquals(1, base.selectStep(0).currentStep)
    assertEquals(1, base.selectStep(-5).currentStep)
    assertEquals(13, base.selectStep(99).currentStep)
    assertEquals(9, base.selectStep(9).currentStep)
    assertFalse(base.selectStep(9).isPlaying)

    val liveDriving = base.selectStep(7, stopPlaying = false)
    assertEquals(7, liveDriving.currentStep)
    assertTrue(liveDriving.isPlaying)

    val liveAtEnd = base.selectStep(13, stopPlaying = false)
    assertEquals(13, liveAtEnd.currentStep)
    assertFalse(liveAtEnd.isPlaying)
  }

  @Test
  fun freshnessDetectsMatchDifferentAndUnknown() {
    assertEquals(PipelineFreshness.MATCH, freshness("fb82b16", pingWithServer("fb82b16")))
    assertEquals(PipelineFreshness.MATCH, freshness("fb82b16", pingWithServer("FB82B16")))

    assertEquals(PipelineFreshness.DIFFERENT, freshness("fb82b16", pingWithServer("a1b2c3d")))

    assertEquals(PipelineFreshness.UNKNOWN, freshness("fb82b16", null))
    assertEquals(PipelineFreshness.UNKNOWN, freshness("fb82b16", pingWithServer("unknown")))
    assertEquals(PipelineFreshness.UNKNOWN, freshness("fb82b16", pingWithServer("UNKNOWN")))
    assertEquals(PipelineFreshness.UNKNOWN, freshness("fb82b16", pingWithServer("")))
    assertEquals(PipelineFreshness.UNKNOWN, freshness("fb82b16", pingWithServer("123456")))
    assertEquals(PipelineFreshness.UNKNOWN, freshness("fb82b16", pingWithServer("12345678")))
    assertEquals(PipelineFreshness.UNKNOWN, freshness("fb82b16", pingWithServer("123456g")))
    assertEquals(PipelineFreshness.UNKNOWN, freshness("not-hex", pingWithServer("fb82b16")))

    assertEquals(
      "Up to date with Rivia's tablet.",
      freshnessMessage(PipelineFreshness.MATCH, "fb82b16", "fb82b16", Depth.SIMPLE),
    )
    assertEquals(
      "Matches the tablet's current version (fb82b16).",
      freshnessMessage(PipelineFreshness.MATCH, "fb82b16", "fb82b16", Depth.DEVELOPER),
    )
    assertTrue(
      freshnessMessage(PipelineFreshness.DIFFERENT, "fb82b16", "a1b2c3d", Depth.BUILDER)
        .contains("map fb82b16, tablet a1b2c3d"),
    )
    assertEquals(
      "Can't reach the tablet to compare versions right now.",
      freshnessMessage(PipelineFreshness.UNKNOWN, "fb82b16", null, Depth.SIMPLE),
    )
  }

  @Test
  fun depthToTextHelperReturnsExactLevelForEveryNode() {
    val sample = Leveled(simple = "Plain words", builder = "Builder words", developer = "Developer words")
    assertEquals("Plain words", leveledText(sample, Depth.SIMPLE))
    assertEquals("Builder words", leveledText(sample, Depth.BUILDER))
    assertEquals("Developer words", leveledText(sample, Depth.DEVELOPER))

    val map = realMap()
    for (node in map.nodes) {
      assertEquals(node.title.simple, leveledText(node.title, Depth.SIMPLE))
      assertEquals(node.title.builder, leveledText(node.title, Depth.BUILDER))
      assertEquals(node.title.developer, leveledText(node.title, Depth.DEVELOPER))
      assertEquals(node.text.simple, leveledText(node.text, Depth.SIMPLE))
      assertEquals(node.text.builder, leveledText(node.text, Depth.BUILDER))
      assertEquals(node.text.developer, leveledText(node.text, Depth.DEVELOPER))
    }

    val note = Leveled("Note S", "Note B", "Note D")
    val stepWithNote = PipelineStep(n = 1, node = "you.type", note = note)
    val stepWithoutNote = PipelineStep(n = 2, node = "you.type", note = null)
    assertEquals("Note B", stepSummaryText(stepWithNote, sample, Depth.BUILDER))
    assertEquals("Builder words", stepSummaryText(stepWithoutNote, sample, Depth.BUILDER))

    assertEquals("Step 5 of 27: Phone app, Your message is saved", graphContentDescription(5, 27, "Phone app", "Your message is saved"))

    for (d in Depth.entries) {
      assertEquals(d, depthFromPrefValue(depthToPrefValue(d)))
    }
    assertEquals(Depth.SIMPLE, depthFromPrefValue(null))
    assertEquals(Depth.SIMPLE, depthFromPrefValue("other"))
  }

  @Test
  fun pipelineSourcesImportOnlyPingInfoFromNetworkAndContainNoHttp() {
    val srcRoot = File(mainDir(), "java/com/example")
    val screenFile = File(srcRoot, "ui/screens/PipelineScreen.kt")
    val pipelineDir = File(srcRoot, "ui/screens/pipeline")
    assertTrue("Missing PipelineScreen.kt", screenFile.isFile)
    assertTrue("Missing ui/screens/pipeline directory", pipelineDir.isDirectory)

    val files =
      listOf(screenFile) +
        pipelineDir.listFiles().orEmpty().filter { it.isFile && it.name.endsWith(".kt") }.sortedBy { it.name }
    assertTrue("Expected at least 7 Pipeline source files, found ${files.size}", files.size >= 7)

    val networkRefPattern = Regex("""com\.example\.network\.[A-Za-z0-9_.*]+""")
    for (file in files) {
      val content = file.readText(Charsets.UTF_8)
      assertFalse("${file.name} must not contain \"http\"", content.lowercase().contains("http"))

      for (line in content.lines()) {
        val trimmed = line.trim()
        if (trimmed.startsWith("import com.example.network.")) {
          assertEquals(
            "${file.name}: unauthorized network import \"$trimmed\"",
            "import com.example.network.PingInfo",
            trimmed,
          )
        }
      }

      for (match in networkRefPattern.findAll(content)) {
        assertEquals(
          "${file.name}: unauthorized network reference \"${match.value}\"",
          "com.example.network.PingInfo",
          match.value,
        )
      }
    }
  }

  @Test
  fun pipelineGraphZoomRangeAllowsZoomingOutToFitWholePath() {
    assertEquals(0.35f, MIN_ZOOM, 0.0001f)
    assertEquals(1.6f, MAX_ZOOM, 0.0001f)
  }
}
