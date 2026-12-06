package com.example

import android.media.session.PlaybackState
import com.example.audio.PlaybackTimeline
import com.example.audio.SpokenPlayback
import com.example.notify.RiviaNotificationLook
import com.example.notify.RiviaVoiceSession
import com.example.service.LiveUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Dec 6 (Jordan: "a playback navigation bar ... to skip around spoken playback", "a live notification that allows me
 * to control playback and live mode when I exit the app", "update the notifications to match rivias current ui theme
 * including the orb").
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class VoiceControlsTest {
  @Test
  fun timeline_mapsTheWholeReplyToSentences() {
    val t = PlaybackTimeline(listOf(40, 60, 100))
    assertNull("nothing to go to before the first clip", t.locate(0))
    assertEquals("estimated from characters at first", (200 * PlaybackTimeline.DEFAULT_MS_PER_CHAR).toLong(), t.totalMs())
    t.addReady(2_000)
    t.addReady(3_000)
    assertEquals(5_000, t.readyMs())
    assertEquals("the rest at the pace she's speaking (50 ms a character)", 10_000, t.totalMs())
    assertEquals(0 to 500L, t.locate(500))
    assertEquals(1 to 0L, t.locate(2_000))
    assertEquals(1 to 2_500L, t.locate(4_500))
    assertEquals("past what's made: just before its end", 1 to 2_999L, t.locate(9_000))
    assertEquals(4_500, t.overall(1, 2_500))
  }

  @Test
  fun timeline_skipsBySentence() {
    val t = PlaybackTimeline(listOf(10, 10, 10))
    t.addReady(1_000); t.addReady(1_000); t.addReady(1_000)
    assertEquals("forward one", 2, t.skipTarget(1, 300, 1))
    assertEquals("back, early in a sentence: the one before", 0, t.skipTarget(1, 300, -1))
    assertEquals("back, well into a sentence: its start", 1, t.skipTarget(1, 2_000, -1))
    assertEquals("not past the last", 2, t.skipTarget(2, 0, 1))
    assertEquals("not before the first", 0, t.skipTarget(0, 0, -1))
  }

  @Test
  fun timeline_staysInStepWhenASentenceIsSilentOrTheVoiceStops() {
    val t = PlaybackTimeline(listOf(10, 10, 10, 10))
    t.addReady(1_000)
    t.dropNext() // a sentence with nothing to say aloud
    assertEquals(3, t.sentenceCount)
    t.addReady(1_000)
    t.truncateToReady() // the voice service stopped
    assertEquals(2, t.sentenceCount)
    assertEquals(2_000, t.totalMs())
  }

  private fun playback(playing: Boolean = true, paused: Boolean = false, finished: Boolean = false) =
    SpokenPlayback("her-1", "Here's the plan for Saturday.", 4, 2, 1, 2_500, 5_000, 9_000, playing, paused, finished)

  @Test
  fun readAloud_offersPauseSkipAndSeek() {
    val v = RiviaVoiceSession.viewOf(playback(), speaking = true, pausedByUser = false, live = LiveUiState())
    assertEquals(RiviaVoiceSession.Mode.READ_ALOUD, v.mode)
    assertEquals("Here's the plan for Saturday.", v.text)
    assertEquals(9_000, v.durationMs)
    val st = RiviaVoiceSession.state(v)
    assertEquals(PlaybackState.STATE_PLAYING, st.state)
    for (a in listOf(PlaybackState.ACTION_PAUSE, PlaybackState.ACTION_SKIP_TO_NEXT, PlaybackState.ACTION_SKIP_TO_PREVIOUS,
        PlaybackState.ACTION_SEEK_TO)) {
      assertTrue(st.actions and a != 0L)
    }
    val paused = RiviaVoiceSession.viewOf(playback(playing = false, paused = true), true, true, LiveUiState())
    assertEquals(PlaybackState.STATE_PAUSED, RiviaVoiceSession.state(paused).state)
    assertEquals("finished: the player goes away", RiviaVoiceSession.Mode.NONE,
      RiviaVoiceSession.viewOf(playback(playing = false, finished = true), false, false, LiveUiState()).mode)
    assertEquals(RiviaVoiceSession.Mode.NONE, RiviaVoiceSession.viewOf(null, false, false, LiveUiState()).mode)
  }

  @Test
  fun live_offersMuteAndEnd_andPauseOnlyWhileSheTalks() {
    val listening = RiviaVoiceSession.viewOf(null, speaking = false, pausedByUser = false, live = LiveUiState(isActive = true))
    assertEquals(RiviaVoiceSession.Mode.LIVE, listening.mode)
    assertEquals("Listening", listening.text)
    val st = RiviaVoiceSession.state(listening)
    assertEquals(listOf(RiviaVoiceSession.CUSTOM_MUTE, RiviaVoiceSession.CUSTOM_END_LIVE), st.customActions.map { it.action })
    assertEquals("no pause while she's listening", 0L, st.actions and PlaybackState.ACTION_PAUSE)
    val talking = RiviaVoiceSession.viewOf(null, true, false, LiveUiState(isActive = true))
    assertEquals("Talking", talking.text)
    assertTrue(RiviaVoiceSession.state(talking).actions and PlaybackState.ACTION_PAUSE != 0L)
    val muted = RiviaVoiceSession.viewOf(null, false, false, LiveUiState(isActive = true, isMuted = true))
    assertEquals("Unmute your mic", RiviaVoiceSession.state(muted).customActions.first().name.toString())
    assertEquals("Live wins over a read-aloud", RiviaVoiceSession.Mode.LIVE,
      RiviaVoiceSession.viewOf(playback(), true, false, LiveUiState(isActive = true)).mode)
  }

  @Test
  fun notificationsCarryHerOrb() {
    val orb = RiviaNotificationLook.render(256)
    val (centre, corner) = RiviaNotificationLook.centreVsCorner(orb)
    assertTrue("the orb's particles are bright", centre > 0.6f)
    assertTrue("the corners stay her black", corner < 0.05f)
    val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
    val v = RiviaVoiceSession.viewOf(playback(), true, false, LiveUiState())
    val n = RiviaVoiceSession.readAloudNotification(ctx, v)
    assertEquals(RiviaNotificationLook.COLOR, n.color)
    assertEquals(3, n.actions.size)
    assertEquals(listOf("Back a sentence", "Pause", "Next sentence"), n.actions.map { it.title.toString() })
    assertFalse(n.getLargeIcon() == null)
  }

  /**
   * Dec 6 (Jordan: "update the rivia app icon to match her ui theme now too"): her particle orb on black as the app
   * icon, a themed (monochrome) version, and the notification orb, side by side in rivia-screens.
   */
  @Test
  fun appIcon_isHerOrbOnBlack() {
    val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
    val size = 432
    val strip = android.graphics.Bitmap.createBitmap(size * 3, size, android.graphics.Bitmap.Config.ARGB_8888)
    val c = android.graphics.Canvas(strip)
    c.drawColor(0xFF3A3F44.toInt()) // a plain wallpaper so the icon's edge shows
    val icon = ctx.getDrawable(R.mipmap.ic_launcher) as android.graphics.drawable.AdaptiveIconDrawable
    // 1. the icon as a launcher draws it (layers scaled so the middle 72 of 108 dp fill the square)
    val pad = size / 4
    icon.background!!.setBounds(-pad, -pad, size + pad, size + pad)
    icon.foreground!!.setBounds(-pad, -pad, size + pad, size + pad)
    c.save()
    val clip = android.graphics.Path().apply { addCircle(size / 2f, size / 2f, size / 2f - 8f, android.graphics.Path.Direction.CW) }
    c.clipPath(clip)
    icon.background!!.draw(c)
    icon.foreground!!.draw(c)
    c.restore()
    // 2. the themed icon (Android 13+ tints the monochrome layer)
    c.save()
    c.translate(size.toFloat(), 0f)
    c.clipPath(clip)
    c.drawColor(0xFF1F2A33.toInt())
    val mono = icon.monochrome!!.mutate()
    mono.setTint(0xFFCFE3F2.toInt())
    mono.setBounds(-pad, -pad, size + pad, size + pad)
    mono.draw(c)
    c.restore()
    // 3. the notification orb
    c.drawBitmap(RiviaNotificationLook.render(size), size * 2f, 0f, null)
    val edge = strip.getPixel(size / 2, 20)
    assertTrue("the icon's edge is her black", android.graphics.Color.red(edge) < 30)
    assertTrue("particles show near the middle",
      (0 until size).any { x -> android.graphics.Color.red(strip.getPixel(x, size / 2)) > 180 })
    try {
      val dir = java.io.File(System.getProperty("user.dir"), "build/rivia-screens").apply { mkdirs() }
      java.io.File(dir, "13-app-icon-themed-icon-notification-orb.png").outputStream().use {
        strip.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
      }
    } catch (e: Throwable) {
      println("VoiceControlsTest: couldn't save the icon strip (${e.javaClass.simpleName})")
    }
  }
}
