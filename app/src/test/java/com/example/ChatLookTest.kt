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
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import com.example.data.MessageEntity
import com.example.ui.components.ChatEdgeZones
import com.example.ui.components.LocalChatEdgeZones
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
 * The typed chat from the "Rivia — sleek UI" design, board "Chat · reply in progress (particle cloud)" (Jordan, Dec 5):
 * the thinking cloud while her reply is on its way (slower while she runs a tool), plain bubbles, her full-width text,
 * the outlined "No reply" notice, the message bar with the mic inside and Live beside it, and a message dissolving at
 * the top edge. Each state is also saved as a PNG in app/build/rivia-screens so a person can look at it (CI uploads
 * the folder); a capture that this machine can't make is skipped, never failed.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w390dp-h844dp-xxhdpi")
class ChatLookTest {
  @get:Rule val rule = createComposeRule()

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
      val dir = File("build/rivia-screens").apply { mkdirs() }
      val bmp = rule.onRoot().captureToImage().asAndroidBitmap()
      File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    } catch (e: Throwable) {
      println("ChatLookTest: couldn't save $name.png (${e.javaClass.simpleName}: ${e.message})")
    }
  }

  @Test
  fun replyOnItsWay_showsTheCloud_notTheText() {
    rule.mainClock.autoAdvance = false
    rule.setContent { Screen { Conversation(msg("a2", "assistant", "", status = "streaming"), streaming = true) } }
    rule.mainClock.advanceTimeBy(700)
    rule.onNodeWithContentDescription("Rivia is working on a reply").assertExists()
    rule.onNodeWithTag("stop_streaming_button").assertExists()
    save("1-reply-on-its-way")
  }

  @Test
  fun runningATool_saysSo() {
    rule.mainClock.autoAdvance = false
    rule.setContent {
      Screen { Conversation(msg("a2", "assistant", "", status = "calling get_tablet_battery..."), streaming = true) }
    }
    rule.mainClock.advanceTimeBy(700)
    rule.onNodeWithContentDescription("Rivia is running a tool").assertExists()
    save("2-running-a-tool")
  }

  @Test
  fun replyArrived_textReplacesTheCloud() {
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
    assertTrue(
      "no cloud once the text is here",
      runCatching { rule.onNodeWithTag("reply_thinking_cloud", useUnmergedTree = true).assertExists() }.isFailure,
    )
    rule.onNodeWithTag("h7_trimmed_chip", useUnmergedTree = true).assertExists()
    rule.onNodeWithTag("send_message_button").assertExists()
    rule.onNodeWithTag("open_live_mode_button").assertExists()
    save("3-reply-arrived")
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
    save("4-no-reply-notice")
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
    save("5-dissolving-at-the-top")
  }
}
