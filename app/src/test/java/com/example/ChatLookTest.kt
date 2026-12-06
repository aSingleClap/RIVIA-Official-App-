package com.example

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import com.example.data.MessageEntity
import com.example.ui.components.ChatEdgeZones
import com.example.ui.components.LocalChatEdgeZones
import com.example.ui.components.RiviaParticleOrb
import androidx.compose.ui.geometry.Offset
import com.example.ui.screens.AssistantMessageBubble
import com.example.ui.screens.ChatComposerBar
import com.example.ui.screens.UserMessageBubble
import com.example.ui.theme.AppUiMode
import com.example.ui.theme.RiviaTheme
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The typed chat from the "Rivia — sleek UI" design, board "Chat · reply in progress (particle cloud)" (Jordan, Dec 5:
 * "You can do 5, 3, and 2"): plain bubbles with Copy and Edit on long-press, her reply beside the orb, the quiet
 * "trimmed" chip, the outlined "No reply" notice, the message bar with the mic inside and Live beside it, and messages
 * dissolving at the chat's edge. Each state is also saved as a PNG in app/build/rivia-screens so a person can look at it (CI uploads
 * the folder); a capture that this machine can't make is skipped, never failed.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w390dp-h844dp-xxhdpi")
class ChatLookTest {
  @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

  private fun msg(id: String, role: String, content: String, status: String = "completed", error: String? = null,
                  voice: String? = null, trimmed: Boolean = false) =
    MessageEntity(
      id = id, chatId = "c", role = role, content = content, status = status, errorMessage = error,
      voiceLabel = voice, requestId = "r-$id", createdAt = 1L,
      h7TrimmedFrom = if (trimmed) 4 else null, h7TrimmedTo = if (trimmed) 2 else null,
    )

  @Composable
  private fun Screen(content: @Composable () -> Unit) {
    RiviaTheme(appUiMode = AppUiMode.RIVIA) {
      Box(Modifier.size(390.dp, 844.dp).background(Color.Black)) { content() }
    }
  }

  @Composable
  private fun Conversation(last: MessageEntity, streaming: Boolean, composerText: String = "") {
    Column(Modifier.size(390.dp, 844.dp)) {
      Column(
        Modifier.weight(1f).fillMaxWidth().padding(horizontal = 20.dp, vertical = 52.dp),
        verticalArrangement = Arrangement.spacedBy(22.dp, androidx.compose.ui.Alignment.Bottom),
      ) {
        UserMessageBubble(msg("u1", "user", "Morning. What does today look like?", voice = "voice · 0:04"), onEdit = {})
        AssistantMessageBubble(
          msg("a1", "assistant", "Farm at 9, then your shift at HMC from 14:30 to 23:30. The gym fits before the farm."),
          isLastAssistantReply = false, isSpeaking = false, isStreaming = false,
          onListen = {}, onRegenerate = {}, onShowDetails = {},
        )
        UserMessageBubble(msg("u2", "user", "And add a stop at the farm first."), onEdit = {})
        AssistantMessageBubble(
          last, isLastAssistantReply = true, isSpeaking = false, isStreaming = streaming,
          onListen = {}, onRegenerate = {}, onShowDetails = {},
        )
      }
      ChatComposerBar(
        text = composerText, onTextChange = {}, isStreaming = streaming,
        onSend = {}, onStop = {}, onOpenLive = {}, onOpenDictation = {},
      )
      Spacer(Modifier.size(28.dp))
    }
  }

  private fun save(name: String) {
    try {
      val dir = File(System.getProperty("user.dir"), "build/rivia-screens").apply { mkdirs() }
      // Drawn straight from the window: captureToImage waits for idle, which the orb's endless animation never gives.
      var drawn: Bitmap? = null
      rule.runOnUiThread {
        val v = rule.activity.window.decorView
        val b = Bitmap.createBitmap(v.width.coerceAtLeast(1), v.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        v.draw(android.graphics.Canvas(b))
        drawn = b
      }
      val bmp = drawn ?: error("nothing drawn")
      File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
      println("ChatLookTest: saved ${File(dir, "$name.png").absolutePath} (${bmp.width}x${bmp.height})")
    } catch (e: Throwable) {
      println("ChatLookTest: couldn't save $name.png (${e.javaClass.simpleName}: ${e.message})")
    }
  }

  @Test
  fun replyOnItsWay_keepsTheOrb_andStopButton() {
    rule.mainClock.autoAdvance = false
    // a background reply that already has a thought summary: no "Thinking" box, no amber "Still working on it" pill
    val pending = msg("a2", "assistant", "", status = "polling (in_progress)").copy(thoughtSummary = "Checking the plan")
    rule.setContent { Screen { Conversation(pending, streaming = true) } }
    rule.mainClock.advanceTimeBy(1800) // the orb's points have flown into the thinking wave
    rule.onNodeWithContentDescription("Rivia is working on a reply").assertExists()
    rule.onAllNodesWithText("Still working on it…").assertCountEquals(0)
    rule.onAllNodesWithText("Thinking").assertCountEquals(0)
    rule.onAllNodesWithText("Checking the plan").assertCountEquals(0)
    rule.onNodeWithTag("stop_streaming_button").assertExists()
    rule.onNodeWithTag("dictate_mic_button").assertExists()
    rule.onAllNodesWithContentDescription("Reply details").assertCountEquals(1) // only the finished reply has a row
    save("1-reply-on-its-way")
  }

  @Test
  fun replyArrived_showsTheQuietRow() {
    rule.mainClock.autoAdvance = false
    rule.setContent {
      Screen {
        Conversation(
          msg("a2", "assistant", "Done. Leave the farm by 13:50 and you'll make the gym on time.", trimmed = true),
          streaming = false,
          composerText = "Thanks",
        )
      }
    }
    rule.mainClock.advanceTimeBy(700)
    rule.onAllNodesWithTag("user_message_bubble").assertCountEquals(2)
    rule.onNodeWithTag("h7_trimmed_chip", useUnmergedTree = true).assertExists()
    rule.onNodeWithTag("send_message_button").assertExists()
    rule.onNodeWithTag("open_live_mode_button").assertExists()
    save("2-reply-arrived")
  }

  @Test
  fun noReplyNotice_isOutlined() {
    rule.mainClock.autoAdvance = false
    rule.setContent {
      Screen {
        Conversation(
          msg("a2", "assistant", "", status = "error", error = "No reply: max output tokens used by thinking"),
          streaming = false,
        )
      }
    }
    rule.mainClock.advanceTimeBy(700)
    rule.onNodeWithTag("h9_no_reply_notice", useUnmergedTree = true).assertExists()
    rule.onNodeWithText("I spent so long thinking", substring = true).assertExists()
    save("3-failure-in-her-words")
  }

  @Test
  fun messageAtTheTopEdge_dissolves() {
    rule.mainClock.autoAdvance = false
    rule.setContent {
      val density = LocalDensity.current
      val zones =
        remember {
          ChatEdgeZones().apply {
            topPx = with(density) { 64.dp.toPx() }
            bottomPx = with(density) { 780.dp.toPx() }
          }
        }
      Screen {
        CompositionLocalProvider(LocalChatEdgeZones provides zones) {
          Column(Modifier.padding(horizontal = 20.dp, vertical = 30.dp), verticalArrangement = Arrangement.spacedBy(22.dp)) {
            AssistantMessageBubble(
              msg("a0", "assistant", "About 24 minutes at your usual pace, a bit longer if the wind is against you on the hill."),
              isLastAssistantReply = false, isSpeaking = false, isStreaming = false,
              onListen = {}, onRegenerate = {}, onShowDetails = {},
            )
            UserMessageBubble(msg("u3", "user", "When do I need to leave for the gym?"), onEdit = {})
          }
        }
      }
    }
    rule.mainClock.advanceTimeBy(300)
    save("4-dissolving-at-the-top")
  }

  @Test
  fun particleOrb_closeUp_andComingApart() {
    rule.mainClock.autoAdvance = false
    var thinking by androidx.compose.runtime.mutableStateOf(false)
    rule.setContent {
      val density = LocalDensity.current
      Screen {
        Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(48.dp)) {
          // idle, big enough to see the sparkle
          RiviaParticleOrb(thinking = false, speaking = false, waveOffset = null, size = 200.dp)
          // the real 28 dp orb, its wave 40 dp to the right
          RiviaParticleOrb(
            thinking = thinking, speaking = false, size = 28.dp,
            waveOffset = with(density) { Offset(40.dp.toPx(), -3.dp.toPx()) },
          )
        }
      }
    }
    rule.mainClock.advanceTimeBy(1200)
    save("5-orb-close-up")
    thinking = true
    rule.mainClock.advanceTimeBy(450)
    save("6-orb-coming-apart")
    rule.mainClock.advanceTimeBy(1200)
    save("7-orb-as-the-wave")
  }

  /** Dec 5: the home sphere gathering onto the message bar, drawn at five moments side by side (scatter, not rope). */
  @Test
  fun sphereGathersOntoTheBar_scatterNotRope() {
    val engine = com.example.ui.components.ParticleFieldEngine(count = 1350)
    val viewport = com.example.ui.components.ViewportScale.fromPaneDp(390f, 844f)
    val w = 390f
    val h = 844f
    val bar = com.example.ui.components.SimpleRectPx(left = 8f, top = 844f - 88f, width = 312f, height = 52f, cornerRadius = 26f)
    fun stepFor(seconds: Float) {
      var t = 0f
      while (t < seconds - 1e-4f) {
        engine.step(dtSec = 0.016f, canvasWidthPx = w, canvasHeightPx = h, pxPerDp = 1f, viewportScale = viewport,
          slotCenterXPx = w * 0.5f, slotCenterYPx = h * 0.44f, chatBarRect = bar)
        t += 0.016f
      }
    }
    stepFor(0.05f)
    engine.setMode(com.example.ui.components.ParticleSceneMode.CHAT_BAR)
    val moments = listOf(0f, 0.25f, 0.45f, 0.65f, 1.30f)
    val strip = Bitmap.createBitmap((w * moments.size).toInt(), h.toInt(), Bitmap.Config.ARGB_8888)
    val canvas = android.graphics.Canvas(strip)
    canvas.drawColor(android.graphics.Color.BLACK)
    val paint = android.graphics.Paint().apply { isAntiAlias = true; color = android.graphics.Color.WHITE }
    var elapsed = 0f
    moments.forEachIndexed { k, at ->
      stepFor(at - elapsed)
      elapsed = at
      for (i in 0 until engine.count) {
        paint.alpha = (engine.currAlpha[i].coerceIn(0f, 1f) * 255).toInt()
        canvas.drawCircle(k * w + engine.currX[i], engine.currY[i], engine.currRadiusPx[i].coerceAtLeast(0.6f), paint)
      }
      paint.alpha = 90
      canvas.drawLine((k + 1) * w - 1f, 0f, (k + 1) * w - 1f, h, paint)
    }
    try {
      val dir = File(System.getProperty("user.dir"), "build/rivia-screens").apply { mkdirs() }
      File(dir, "8-gather-onto-bar-0-25-45-65-130ms.png").outputStream().use { strip.compress(Bitmap.CompressFormat.PNG, 100, it) }
    } catch (e: Throwable) {
      println("ChatLookTest: couldn't save the gather strip (${e.javaClass.simpleName})")
    }
    for (i in 0 until engine.count) assertTrue("particle $i is on the bar", engine.detached[i] > 0.999f)
  }

  /**
   * Dec 5: her words wait for the orb's points to settle back into the sphere, then fade in from the top down.
   * Dec 6 (Jordan: "id like for the chat to appear as a whole fading in from top to bottom"): she keeps the wave while
   * she writes, even once words are coming, and the whole reply appears at once when it's done.
   */
  @Test
  fun replyFadesInTopToBottom_afterTheOrbSettles() {
    rule.mainClock.autoAdvance = false
    var last by androidx.compose.runtime.mutableStateOf(msg("a2", "assistant", "", status = "streaming"))
    var streaming by androidx.compose.runtime.mutableStateOf(true)
    rule.setContent { Screen { Conversation(last, streaming = streaming) } }
    rule.mainClock.advanceTimeBy(1800) // the orb is the wave
    last = msg(
      "a2", "assistant",
      "Done. Leave the farm by 13:50 and you'll make the gym on time. I moved the gym to after your shift so the " +
        "morning stays easy, and I left a note to pack your work shoes the night before.",
      status = "streaming",
    )
    rule.mainClock.advanceTimeBy(400)
    save("9a-still-the-wave-while-she-writes")
    rule.onAllNodesWithText("Leave the farm", substring = true).assertCountEquals(0)
    streaming = false
    last = last.copy(status = "completed")
    rule.mainClock.advanceTimeBy(500)
    save("9b-orb-settling-then-the-whole-reply")
    rule.mainClock.advanceTimeBy(700)
    save("9b2-whole-reply-fading-in-top-down")
    rule.mainClock.advanceTimeBy(1500)
    save("9c-words-in")
    rule.onAllNodesWithText("Leave the farm", substring = true).assertCountEquals(1)
    // both replies have their icon row again once the words are in (and no Share anywhere)
    rule.onAllNodesWithContentDescription("Copy reply").assertCountEquals(2)
    rule.onAllNodesWithContentDescription("Share reply").assertCountEquals(0)
  }

  /** Dec 6: each orb keeps its own reply's temperament: tight (crisp) beside one reply, loose (playful) beside another. */
  @Test
  fun orbsKeepTheirOwnTemperament_tightAndLoose() {
    rule.mainClock.autoAdvance = false
    rule.setContent {
      Screen {
        Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(40.dp)) {
          RiviaParticleOrb(thinking = false, speaking = false, waveOffset = null, size = 160.dp, temperament = 1f)
          RiviaParticleOrb(thinking = false, speaking = false, waveOffset = null, size = 160.dp, temperament = -1f)
        }
      }
    }
    rule.mainClock.advanceTimeBy(2000)
    save("10-orb-tight-top-loose-bottom")
  }

  /** Dec 6: a photo he showed her in his bubble, a photo waiting in the bar, and the bar's photo button. */
  @Test
  fun photosInTheChat() {
    rule.mainClock.autoAdvance = false
    val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
    val bmp = android.graphics.Bitmap.createBitmap(1200, 900, android.graphics.Bitmap.Config.ARGB_8888)
    val c = android.graphics.Canvas(bmp)
    c.drawColor(android.graphics.Color.rgb(30, 60, 90))
    val pnt = android.graphics.Paint().apply { color = android.graphics.Color.rgb(240, 200, 120) }
    c.drawCircle(600f, 450f, 260f, pnt)
    val path = kotlinx.coroutines.runBlocking { com.example.media.ImageStore.save(ctx, bmp) }!!.absolutePath
    rule.setContent {
      Screen {
        Column(Modifier.size(390.dp, 844.dp)) {
          Column(
            Modifier.weight(1f).fillMaxWidth().padding(horizontal = 20.dp, vertical = 52.dp),
            verticalArrangement = Arrangement.spacedBy(22.dp, androidx.compose.ui.Alignment.Bottom),
          ) {
            UserMessageBubble(msg("u1", "user", "What do you make of this?").copy(imagePaths = path), onEdit = {})
            AssistantMessageBubble(
              msg("a1", "assistant", "A warm sun over a deep blue evening sky, very simple, like a poster."),
              isLastAssistantReply = true, isSpeaking = false, isStreaming = false,
              onListen = {}, onRegenerate = {}, onShowDetails = {},
            )
          }
          com.example.ui.screens.PendingImagesRow(paths = listOf(path), onRemove = {})
          ChatComposerBar(
            text = "", onTextChange = {}, isStreaming = false, onSend = {}, onStop = {}, onOpenLive = {},
            onOpenDictation = {}, hasAttachments = true,
          )
          Spacer(Modifier.size(28.dp))
        }
      }
    }
    rule.mainClock.advanceTimeBy(800)
    // let Coil finish reading the photo off disk (its own threads), then draw
    repeat(20) {
      Thread.sleep(50)
      org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
      rule.mainClock.advanceTimeByFrame()
    }
    rule.onNodeWithTag("user_message_image", useUnmergedTree = true).assertExists()
    val shown = rule.onNodeWithTag("user_message_image", useUnmergedTree = true).fetchSemanticsNode().size
    org.junit.Assert.assertEquals("the photo keeps its shape (4:3) before and after it loads", 4f / 3f,
      shown.width.toFloat() / shown.height, 0.02f)
    rule.onNodeWithTag("add_photo_button").assertExists()
    rule.onNodeWithTag("send_message_button").assertExists() // a photo alone can be sent
    save("11-photos-in-the-chat")
  }

  /** Dec 6 (Jordan: "a playback navigation bar ... to skip around spoken playback ... with a pause button"). */
  @Test
  fun playbackBar_showsWhereSheIs() {
    rule.mainClock.autoAdvance = false
    var paused by androidx.compose.runtime.mutableStateOf(false)
    rule.setContent {
      Screen {
        Column(Modifier.size(390.dp, 300.dp)) {
          com.example.ui.screens.VoicePlaybackPanel(
            playback = com.example.audio.SpokenPlayback(
              "a1", "Done. Leave the farm by 13:50 and you'll make the gym on time.", 6, 4, 2,
              positionMs = 9_000, readyMs = 21_000, totalMs = 34_000, isPlaying = !paused, isPaused = paused, finished = false,
            ),
            controls = com.example.ui.screens.VoiceControls(togglePause = { paused = !paused }),
            contentAlpha = 1f,
            onPlayLatest = null,
            onBoundsChanged = {},
            drawOwnFill = true,
          )
        }
      }
    }
    rule.mainClock.advanceTimeBy(300)
    rule.onNodeWithTag("voice_playback_elapsed").assertTextEquals("0:09")
    rule.onNodeWithTag("voice_playback_total").assertTextEquals("0:34")
    rule.onNodeWithContentDescription("Pause her").assertExists()
    save("12-playback-bar")
    rule.onNodeWithTag("voice_play_pause").performClick()
    rule.mainClock.advanceTimeBy(100)
    rule.onNodeWithContentDescription("Play").assertExists()
  }
}
