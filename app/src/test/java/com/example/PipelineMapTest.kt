package com.example

import com.example.model.pipeline.Depth
import com.example.model.pipeline.Leveled
import com.example.model.pipeline.PipelineMap
import com.example.model.pipeline.PipelineMapParser
import com.example.model.pipeline.PipelineNode
import com.example.model.pipeline.PipelineRef
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Pipeline map asset: shape, three levels of text, refs into the app code, paths and the privacy scan. */
class PipelineMapTest {
  private companion object {
    // Lowercase, so the asset itself never needs the owner's name.
    const val OWNER_FIRST_NAME = "jordan"

    val LANES = listOf("you", "phone", "cloud", "tablet", "output", "later")
    val PATHS = listOf("typed", "dictation", "live", "photo", "voice_reply", "tool", "background", "overnight", "offline", "apps")
    val SIMPLE_BANNED = listOf(".kt", ".py", ".db", ".sh", ".json", "/phone/", "/rivia/", "/hub/", "()", "[[")
    val SIMPLE_BANNED_WORDS = Regex("""\b(?:Flash|JPEG|ping|token|MCP|JSON|API|outbox)\b|Layer \d""")
    val BUILDER_SENTENCE_END = Regex("""[.!?](?:\s+|$)""")
    val TABLET_FILES = setOf("rivia_server.py", "rivia_paths.py", "rivia.sh")
    val TABLET_FOLDERS = listOf("core/", "doors/", "body/", "mind/", "memory/", "apps/")
    val PRIVACY_BANNED =
      listOf(
        OWNER_FIRST_NAME, "@gmail", "~/.rivia", ".rivia/", "admin_token", "app-token", "token.json", "tell-grok",
        "trycloudflare", "cfargotunnel", ".ts.net", "tailscale", "aiza", "bearer ey", "mailbox", "secrets",
        "fear", "scared", "afraid", "terrified",
      )
    val ALLOWED_HTTPS = listOf("generativelanguage.googleapis.com", "api.elevenlabs.io")
    const val FIX = "run `python3 tools/pipeline_refs.py --app . --fix-lines`"
  }

  private fun mainDir(): File {
    val base = File(System.getProperty("user.dir") ?: ".")
    val dir = listOf(File(base, "src/main"), File(base, "app/src/main")).firstOrNull { it.isDirectory }
    assertNotNull("Could not find src/main under ${base.absolutePath}", dir)
    return dir!!
  }

  private fun assetText(): String = File(mainDir(), "assets/" + PipelineMapParser.ASSET).readText(Charsets.UTF_8)

  private fun map(): PipelineMap = PipelineMapParser.parse(assetText())

  /** Every leveled value in the map, with a label saying where it is. */
  private fun leveled(m: PipelineMap): List<Pair<String, Leveled>> {
    val out = mutableListOf<Pair<String, Leveled>>()
    m.lanes.forEach {
      out.add("lane ${it.id} title" to it.title)
      out.add("lane ${it.id} about" to it.about)
    }
    m.nodes.forEach { n ->
      out.add("node ${n.id} title" to n.title)
      out.add("node ${n.id} text" to n.text)
      n.fallback?.let { out.add("node ${n.id} fallback" to it) }
    }
    m.paths.forEach { p ->
      out.add("path ${p.id} title" to p.title)
      out.add("path ${p.id} summary" to p.summary)
      p.steps.forEach { s -> s.note?.let { out.add("path ${p.id} step ${s.n} note" to it) } }
    }
    return out
  }

  @Test
  fun assetParsesWithTheScreensParser() {
    val m = map()
    assertEquals(1, m.schema)
    assertTrue("no nodes", m.nodes.isNotEmpty())
    assertTrue("no paths", m.paths.isNotEmpty())
  }

  @Test
  fun lanesAndNodesAreConsistent() {
    val m = map()
    assertEquals(LANES, m.lanes.map { it.id })
    val ids = m.nodes.map { it.id }
    assertEquals("duplicate node ids: ${ids.groupBy { it }.filter { it.value.size > 1 }.keys}", ids.size, ids.toSet().size)
    val used = m.paths.flatMap { p -> p.steps.map { it.node } }.toSet()
    for (n in m.nodes) {
      assertTrue("node ${n.id} has unknown lane ${n.lane}", n.lane in LANES)
      assertTrue("node ${n.id} id should start with its lane", n.id.startsWith(n.lane + "."))
      assertTrue("node ${n.id} is in no path", n.id in used)
    }
  }

  @Test
  fun everyLeveledValueHasThreeGoodLevels() {
    val m = map()
    for ((where, l) in leveled(m)) {
      for (d in Depth.entries) {
        assertTrue("$where: $d is blank", l.at(d).isNotBlank())
      }
      val words = l.simple.trim().split(Regex("\\s+")).size
      assertTrue("$where: simple has $words words (max 45)", words <= 45)
      for (bad in SIMPLE_BANNED) {
        assertFalse("$where: simple contains \"$bad\"", l.simple.contains(bad))
      }
      val badWord = SIMPLE_BANNED_WORDS.find(l.simple)
      assertTrue("$where: simple contains jargon \"${badWord?.value}\"", badWord == null)
      assertFalse(
        "$where: developer has a raw file:line; use [[n]]",
        Regex("""\.(kt|py):\d""").containsMatchIn(l.developer),
      )
    }
  }

  @Test
  fun everyNodeBuilderHasTwoToFiveSentences() {
    val m = map()
    for (n in m.nodes) {
      val count = BUILDER_SENTENCE_END.findAll(n.text.builder.trim()).count()
      assertTrue("node ${n.id}: builder has $count sentences (expected 2..5)", count in 2..5)
    }
  }

  @Test
  fun developerPlaceholdersPointAtRefs() {
    val m = map()
    for (n in m.nodes) {
      val texts = listOfNotNull(n.text.developer, n.fallback?.developer)
      for (t in texts) {
        for (match in Regex("""\[\[(\d+)]]""").findAll(t)) {
          val i = match.groupValues[1].toInt()
          assertTrue("node ${n.id}: [[$i]] but only ${n.refs.size} refs", i in 1..n.refs.size)
        }
      }
    }
  }

  @Test
  fun everyNodeButYouHasGoodRefs() {
    val m = map()
    for (n in m.nodes) {
      if (n.lane != "you") assertTrue("node ${n.id} has no refs", n.refs.isNotEmpty())
      for ((i, r) in n.refs.withIndex()) {
        val where = "node ${n.id} ref ${i + 1}"
        assertTrue("$where: repo ${r.repo}", r.repo in setOf("app", "tablet", "bin"))
        assertTrue("$where: line ${r.line}", r.line >= 1)
        assertTrue("$where: blank symbol", r.symbol.isNotBlank())
        assertTrue("$where: blank path", r.path.isNotBlank())
      }
    }
  }

  @Test
  fun appRefsPointAtTheirSymbol() {
    val m = map()
    val src = File(mainDir(), "java/com/example")
    for (n in m.nodes) {
      for ((i, r) in n.refs.withIndex()) {
        if (r.repo != "app") continue
        val where = "node ${n.id} ref ${i + 1} (${r.path}:${r.line}, \"${r.symbol}\")"
        val f = File(src, r.path)
        assertTrue("$where: file is missing; $FIX", f.isFile)
        val lines = f.readLines(Charsets.UTF_8)
        val ok = r.line >= 1 && r.line <= lines.size && lines[r.line - 1].contains(r.symbol)
        assertTrue("$where: the symbol is not on that line; $FIX", ok)
      }
    }
  }

  @Test
  fun tabletRefsStayInTheTabletFolders() {
    val m = map()
    for (n in m.nodes) {
      for (r in n.refs.filter { it.repo == "tablet" }) {
        val ok = r.path in TABLET_FILES || TABLET_FOLDERS.any { r.path.startsWith(it) }
        assertTrue("node ${n.id}: tablet ref ${r.path} is outside the tablet code folders", ok)
      }
    }
  }

  @Test
  fun pathsAreWellFormed() {
    val m = map()
    assertEquals(PATHS, m.paths.map { it.id })
    val nodeIds = m.nodes.map { it.id }.toSet()
    val pathIds = m.paths.map { it.id }.toSet()
    for (p in m.paths) {
      assertTrue("path ${p.id}: style ${p.style}", p.style in setOf("normal", "fallback"))
      p.nextPath?.let { assertTrue("path ${p.id}: next_path $it", it in pathIds) }
      assertTrue("path ${p.id} has no steps", p.steps.isNotEmpty())
      assertEquals("path ${p.id}: steps must be numbered 1..k", (1..p.steps.size).toList(), p.steps.map { it.n })
      var starts = 0
      for (s in p.steps) {
        val where = "path ${p.id} step ${s.n}"
        assertTrue("$where: unknown node ${s.node}", s.node in nodeIds)
        assertTrue("$where: edge ${s.edge}", s.edge in setOf("solid", "dashed"))
        val from = s.fromSteps()
        if (from.isEmpty()) starts++
        from.forEach { assertTrue("$where: from $it is not an earlier step", it in 1 until s.n) }
        s.joins.forEach { assertTrue("$where: joins $it is not an earlier step", it in 1 until s.n) }
      }
      assertTrue("path ${p.id} has no starting step", starts >= 1)
    }
  }

  @Test
  fun metaNamesTheTabletCommit() {
    assertTrue(Regex("[0-9a-f]{7}").matches(map().meta.tabletCommit))
  }

  @Test
  fun renderRefsUsesFileNameAndLine() {
    val node =
      PipelineNode(
        id = "phone.x",
        lane = "phone",
        title = Leveled("a", "b", "c"),
        text = Leveled("a", "b", "c"),
        refs = listOf(PipelineRef("app", "ui/screens/ChatScreen.kt", 592, "sendWords", "")),
      )
    assertEquals("Sends ChatScreen.kt:592 then [[2]]", PipelineMapParser.renderRefs("Sends [[1]] then [[2]]", node))
    assertEquals("[[0]]", PipelineMapParser.renderRefs("[[0]]", node))
  }

  @Test
  fun assetPassesThePrivacyScan() {
    val low = assetText().lowercase()
    for (bad in PRIVACY_BANNED) {
      assertFalse("the map contains \"$bad\"", low.contains(bad))
    }
    val ip = Regex("""\b\d{1,3}\.\d{1,3}\.\d{1,3}\.\d{1,3}\b""").find(low)
    assertTrue("the map contains an IP address: ${ip?.value}", ip == null)
    assertFalse("the map contains http://", low.contains("http://"))
    var at = low.indexOf("https://")
    while (at >= 0) {
      val rest = low.substring(at + "https://".length)
      assertTrue("https:// before a host that isn't allowed: ${rest.take(40)}", ALLOWED_HTTPS.any { rest.startsWith(it) })
      at = low.indexOf("https://", at + 1)
    }
  }
}
