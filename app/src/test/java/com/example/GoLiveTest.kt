package com.example

import com.example.network.MemoryLine
import com.example.network.MoodLine
import com.example.network.TabletMemoryClient
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

// Going live (Dec 4): caution and permissions after the mood line; the memory block; the memory screen's lists.
@RunWith(RobolectricTestRunner::class)
class GoLiveTest {
  @Test
  fun extras_goAfterMoodAndStyle() {
    val mood = MoodLine.frame("mood: joy, intensity 2 of 4")
    val out = MoodLine.withExtras(mood, "Caution (check before answering): double-check before acting", "You may speak up.")
    assertEquals("$mood Caution (check before answering): double-check before acting What you may do on your own: You may speak up.", out)
    assertEquals(mood, MoodLine.withExtras(mood, "", null))
    assertEquals("", MoodLine.withExtras("", null, "Sound scared."))
  }

  @Test
  fun memoryUrl_andClean() {
    val server = "https://mcp.rivia.observer/rivia/v1/mcp"
    assertEquals("https://mcp.rivia.observer/phone/v1/memory/context?after=m-1", MemoryLine.buildUrl(server, "m-1").getOrThrow())
    assertEquals("https://mcp.rivia.observer/phone/v1/memory/context", MemoryLine.buildUrl(server, null).getOrThrow())
    assertEquals("a\nc", MemoryLine.clean("a\nI'm scared of it\nc"))
    assertEquals("", MemoryLine.clean("x".repeat(MemoryLine.TEXT_MAX + 1)))
  }

  @Test
  fun memoryUrl_oldSavedAddress_stillGoesToThePhoneDoor() {
    val old = "https://mcp.rivia.observer/app/mcp"
    assertEquals("https://mcp.rivia.observer/phone/v1/memory/context?after=m-1", MemoryLine.buildUrl(old, "m-1").getOrThrow())
    assertEquals("https://mcp.rivia.observer/phone/v1/memory/context", MemoryLine.buildUrl(old, null).getOrThrow())
  }

  @Test
  fun items_parse() {
    val it =
      TabletMemoryClient.parseItems(
        JSONObject(
          """{"ok": true, "memories": [{"id": 3, "kind": "person", "text": "Maya is his sister.", "happened": null,
             "confidence": 0.9}], "questions": [{"id": 1, "text": "How's Maya?", "why": "follow up"}],
             "reports": [{"night": "2026-12-05", "status": "ok", "lines": ["Kept Maya."], "counts": {}}]}"""
        )
      )
    assertEquals(3, it.memories[0].id)
    assertEquals("", it.memories[0].happened)
    assertEquals("How's Maya?", it.questions[0].text)
    assertTrue(it.reports[0].lines.contains("Kept Maya."))
  }
}
