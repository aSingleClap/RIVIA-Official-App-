package com.example

import com.example.network.TabletAppraisalClient
import com.example.network.TabletMemoryClient
import com.example.network.TabletTrustClient
import com.example.ui.screens.memoryCountLine
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

// Memory suite M2 (Dec 3): the chat id on both copies, and the Memory Suite screen's data.
@RunWith(RobolectricTestRunner::class)
class MemorySuiteTest {
  private val server = "https://mcp.rivia.observer/rivia/v1/mcp"

  @Test
  fun wordsCopy_carriesChatId_onlyWhenGiven() {
    val without = TabletTrustClient.wordsBody("m-1", "hi", null, 1L, null)
    assertFalse("no chat id unless the tablet has memory", without.has("chat_id"))
    val with = TabletTrustClient.wordsBody("m-1", "hi", null, 1L, null, "chat-a")
    assertEquals("chat-a", with.getString("chat_id"))
    assertFalse("an odd id is left out", TabletTrustClient.wordsBody("m", "t", null, null, null, "x".repeat(81)).has("chat_id"))
    assertFalse("a blank id is left out", TabletTrustClient.wordsBody("m", "t", null, null, null, " ").has("chat_id"))
  }

  @Test
  fun replyCopy_carriesChatId_onlyWhenGiven() {
    val without = TabletAppraisalClient.replyBody("her-1", "Hello.", 5L, false)
    assertEquals(setOf("message_id", "text", "at", "tool_only"), without.keys().asSequence().toSet())
    val with = TabletAppraisalClient.replyBody("her-1", "Hello.", 5L, false, "chat-b")
    assertEquals("chat-b", with.getString("chat_id"))
  }

  @Test
  fun memoryUrl_isNextToTheAppDoor() {
    assertEquals("https://mcp.rivia.observer/phone/v1/screens/memory", TabletMemoryClient.buildUrl(server).getOrThrow())
  }

  @Test
  fun snapshot_readsCountsAndSteps() {
    val obj =
      JSONObject(
        """{"ok": true, "on": true, "keeps": {"raw_days": 1, "archive_nights": 3}, "dream_at": "03:30",
          "counts": {"today_events": 12, "today_days": 1, "memories": 0, "open_questions": 0, "archives": 2},
          "steps": [{"id": "M1", "title": "Day log", "state": "built", "what": "x"},
                    {"id": "", "title": "skipped"}, {"id": "M3", "state": "next"}], "extra": 1}"""
      )
    val s = TabletMemoryClient.parseSnapshot(obj)
    assertTrue(s.on)
    assertEquals(12, s.counts!!.todayEvents)
    assertEquals(2, s.counts!!.archives)
    assertEquals("03:30", s.dreamAt)
    assertEquals(listOf("M1", "M3"), s.steps.map { it.id })
    assertEquals("M3", s.steps[1].title)
    assertEquals("", s.problem)
  }

  @Test
  fun snapshot_readsWhetherEachPartIsOn() {
    // Dec 5: each step says whether its switch runs now (LIVE or OFF); an older tablet sends no "on" at all.
    val s =
      TabletMemoryClient.parseSnapshot(
        JSONObject(
          """{"ok": true, "on": true, "saves_on": true,
            "steps": [{"id": "M4", "title": "Dream saves memories", "state": "built", "switch": "l9.dream_live", "on": true},
                      {"id": "M5", "title": "Recall", "state": "built", "switch": "l9.recall", "on": false},
                      {"id": "M6", "title": "Memory screen", "state": "built", "switch": null, "on": true}]}"""
        )
      )
    assertEquals(true, s.savesOn)
    assertEquals(listOf(true, false, true), s.steps.map { it.on })
    val old =
      TabletMemoryClient.parseSnapshot(
        JSONObject("""{"ok": true, "steps": [{"id": "M1", "title": "Day log", "state": "built", "what": "x"}]}""")
      )
    assertNull(old.savesOn)
    assertNull(old.steps.single().on)
  }

  @Test
  fun snapshot_withoutCounts_isStillReadable() {
    val s = TabletMemoryClient.parseSnapshot(JSONObject("""{"ok": true, "on": false, "counts": null, "problem": "x"}"""))
    assertFalse(s.on)
    assertNull(s.counts)
    assertEquals(3, s.archiveNights)
    assertEquals("x", s.problem)
  }

  @Test
  fun snapshot_readsTheNewestDream() {
    val s =
      TabletMemoryClient.parseSnapshot(
        JSONObject(
          """{"ok": true, "on": true, "dream_on": true, "last_dream": {"night": "2026-12-05", "mode": "shadow",
            "status": "ok", "lines": ["Would keep: the move.", ""], "ok_nights": 2,
            "counts": {"events": 40, "new": 3, "questions": 1, "cost_usd": 0.21, "manual": true}}}"""
        )
      )
    assertTrue(s.dreamOn)
    val d = s.lastDream!!
    assertEquals("2026-12-05", d.night)
    assertEquals(listOf("Would keep: the move."), d.lines)
    assertEquals(3, d.newMemories)
    assertEquals(0.21, d.costUsd!!, 1e-9)
    assertTrue(d.manual)
    assertEquals(2, d.okNights)
    assertNull(TabletMemoryClient.parseSnapshot(JSONObject("""{"ok": true, "last_dream": null}""")).lastDream)
  }

  @Test
  fun photoUrl_carriesHisMessageTheChatAndWhen() {
    // Dec 6 (photos: "Keep everywhere"): each photo goes to the tablet next to the memory door, under his message's id
    assertEquals(
      "https://mcp.rivia.observer/phone/v1/turn/image?message_id=m-1&chat_id=chat-a&at=1765000000000",
      TabletMemoryClient.imageUrl(server, "m-1", "chat-a", 1765000000000L),
    )
    assertEquals(
      "a new chat has no id yet",
      "https://mcp.rivia.observer/phone/v1/turn/image?message_id=m-2&at=5",
      TabletMemoryClient.imageUrl(server, "m-2", null, 5L),
    )
    assertTrue("odd characters are escaped", TabletMemoryClient.imageUrl(server, "a b&c", null, 1L)!!.contains("message_id=a%20b%26c"))
    assertNull("a bad address sends nothing", TabletMemoryClient.imageUrl("not a url", "m", null, 1L))
  }

  @Test
  fun countLines_readNaturally() {
    assertEquals("1 memory", memoryCountLine(1, "memory", "memories"))
    assertEquals("0 memories", memoryCountLine(0, "memory", "memories"))
  }
}
