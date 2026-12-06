package com.example

import com.example.network.MoodLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Dec 5: her temperament for the particles comes from the style the tablet chose for her latest reply. */
class TemperamentTest {
  @Test
  fun stylesMapToTightOrLoose() {
    val crisp = MoodLine.temperamentOf("How to sound right now: crisp, no fluff style, strength 3.")!!
    val gentle = MoodLine.temperamentOf("gentle and brief style, strength 2")!!
    val playful = MoodLine.temperamentOf("playful and quick style, strength 1")!!
    val dry = MoodLine.temperamentOf("dry style, strength 2")!!
    assertEquals(1f, crisp, 1e-4f)
    assertTrue("gentle holds close but less than crisp", gentle in 0.1f..0.9f)
    assertTrue("playful loosens", playful < 0f)
    assertTrue("dry loosens a little", dry < 0f && dry > playful)
    assertEquals(0f, MoodLine.temperamentOf("plain style")!!, 1e-4f)
    assertTrue("strength sets how far", MoodLine.temperamentOf("crisp style, strength 0")!! < crisp)
    assertNull("nothing to go on: keep the last temperament", MoodLine.temperamentOf(""))
    assertNull(MoodLine.temperamentOf("something new"))
  }
}
