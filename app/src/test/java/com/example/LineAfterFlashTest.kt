package com.example

import com.example.network.MoodLine
import com.example.network.MoodLineFetch
import com.example.network.TabletMoodLineClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

// Line after Flash (Dec 3): the reply's mood line is asked for after the tablet's Flash read of the message just typed.
@RunWith(RobolectricTestRunner::class)
class LineAfterFlashTest {
  private val server = "https://mcp.rivia.observer/rivia/v1/mcp"

  @Test
  fun lineUrl_withoutAnId_isUnchanged() {
    assertEquals("https://mcp.rivia.observer/phone/v1/emotion/line", TabletMoodLineClient.buildLineUrl(server).getOrThrow())
    assertEquals("https://mcp.rivia.observer/phone/v1/emotion/line", TabletMoodLineClient.buildLineUrl(server, "  ").getOrThrow())
  }

  @Test
  fun lineUrl_oldSavedAddress_stillGoesToThePhoneDoor() {
    assertEquals(
      "https://mcp.rivia.observer/phone/v1/emotion/line",
      TabletMoodLineClient.buildLineUrl("https://mcp.rivia.observer/app/mcp").getOrThrow(),
    )
  }

  @Test
  fun lineUrl_withAnId_asksAfterIt() {
    val id = "3f1c2b9e-1d2a-4c55-9a51-0b7b8f6f2a10"
    assertEquals(
      "https://mcp.rivia.observer/phone/v1/emotion/line?after=$id",
      TabletMoodLineClient.buildLineUrl(server, id).getOrThrow(),
    )
    // Anything odd is encoded, never passed through raw.
    assertEquals(
      "https://mcp.rivia.observer/phone/v1/emotion/line?after=a+b%26c%3Dd",
      TabletMoodLineClient.buildLineUrl(server, "a b&c=d").getOrThrow(),
    )
  }

  @Test
  fun lineUrl_tooLongId_fallsBackToNoWait() {
    val long = "x".repeat(TabletMoodLineClient.AFTER_ID_MAX + 1)
    assertEquals("https://mcp.rivia.observer/phone/v1/emotion/line", TabletMoodLineClient.buildLineUrl(server, long).getOrThrow())
  }

  @Test
  fun waitingId_isUsedOnce_andExpires() {
    MoodLine.takeAfter(0) // clear anything left by another test
    MoodLine.expectAfter("id-1", nowMs = 1_000)
    assertEquals("id-1", MoodLine.takeAfter(nowMs = 2_000))
    assertNull("used once", MoodLine.takeAfter(nowMs = 2_001))

    MoodLine.expectAfter("id-2", nowMs = 1_000)
    assertNull("too old", MoodLine.takeAfter(nowMs = 1_000 + MoodLine.PENDING_MAX_MS + 1))

    MoodLine.expectAfter("", nowMs = 1_000)
    assertNull("blank ids are ignored", MoodLine.takeAfter(nowMs = 1_001))
  }

  @Test
  fun waitNote_saysHowTheWaitWent() {
    assertEquals("", MoodLine.waitNote(MoodLineFetch("x", false, "")))
    assertTrue(MoodLine.waitNote(MoodLineFetch("x", false, "", "done", 2100)).contains("waited 2.1 s"))
    assertTrue(MoodLine.waitNote(MoodLineFetch("", false, "", "timeout", 3500)).contains("longer than 3.5 s"))
    assertTrue(MoodLine.waitNote(MoodLineFetch("", false, "", "skipped", 0)).contains("switched off"))
  }
}
