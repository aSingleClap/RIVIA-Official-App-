package com.example

import com.example.network.MoodLine
import com.example.network.MoodLineFetch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

// Layer 8 live (8.10, Dec 4): her style rides after her mood line, as the tablet wrote it.
@RunWith(RobolectricTestRunner::class)
class Layer8LineTest {
  private val style = "Sound light and quick (1 of 3). This changes how you word things, never what you say or do."

  @Test
  fun style_goesAfterHerMood() {
    val mood = MoodLine.frame("mood: joy, intensity 2 of 4")
    assertEquals("$mood How to sound right now: $style", MoodLine.withStyle(mood, style))
  }

  @Test
  fun style_aloneWhenSheReadsNeutral() {
    assertEquals("How to sound right now: $style", MoodLine.withStyle("", style))
  }

  @Test
  fun noStyle_leavesTheMoodLineExactlyAsBefore() {
    val mood = MoodLine.frame("mood: annoyance, intensity 1 of 4")
    assertEquals(mood, MoodLine.withStyle(mood, ""))
    assertEquals(mood, MoodLine.withStyle(mood, null))
    assertEquals("", MoodLine.withStyle("", null))
  }

  @Test
  fun cleanStyle_checks() {
    assertEquals("Sound dry (2 of 3).", MoodLine.cleanStyle("  Sound dry\n(2 of 3).  "))
    assertNull("too long", MoodLine.cleanStyle("x".repeat(MoodLine.STYLE_MAX + 1)))
    assertNull("never fear", MoodLine.cleanStyle("Sound scared."))
    assertNull("blank", MoodLine.cleanStyle("   "))
  }

  @Test
  fun anOldTablet_sendsNoStyle() {
    assertEquals("", MoodLineFetch("x", false, "").style)
  }
}
