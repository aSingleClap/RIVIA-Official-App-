package com.example.ui.screens

import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ThumbDown
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.material.icons.outlined.ThumbDown
import androidx.compose.material.icons.outlined.ThumbUp
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.data.MessageEntity
import android.app.Application
import com.example.network.LayerSwitches
import com.example.network.MoodLine
import com.example.network.TabletOutbox
import com.example.network.TabletTrustClient
import com.example.network.TrustResult
import com.example.notifications.NotificationRetention
import com.example.ui.theme.RiviaIconActive
import com.example.ui.theme.RiviaIconDefault
import com.example.viewmodel.RiviaViewModel
import kotlinx.coroutines.CoroutineScope
import java.util.UUID
import kotlinx.coroutines.launch

// Step 6.3: thumbs up and down on Rivia's replies.
// Jordan (Nov 23): "we can add a thumbs up and thumbs down to messages too".
// A thumb goes to the tablet (POST /phone/v1/trust/feedback) as your satisfaction signal for that day. It's a separate
// number from her accuracy, and in shadow it changes nothing she does. A second press on the other thumb replaces
// the first (the tablet keeps one per message). A thumb also takes the place of that day's "quiet day" half point.
// Only on Rivia chats (not Lab), and only on finished replies. Never a Gemini tool.
// Your words: a copy of each message you type in a Rivia chat goes to /phone/v1/trust/words, because your chats go from
// the phone straight to Google and never pass the tablet. Tablet code, not Rivia, decides whether it was praise
// ("good plan"), a correction ("that's wrong") or neither, and keeps only what it heard, not your message.
// Step 7.1 (Nov 24): the same copy also carries when you sent it and when her reply before it finished, so Step 7
// can see your reply speed. Step 7 reads your text on the tablet and drops it; only numbers are kept.

internal class TrustThumbsState(private val viewModel: RiviaViewModel, private val scope: CoroutineScope) {
  private val client = TabletTrustClient()
  /** message id -> 1 or -1, as the tablet last confirmed it. */
  val pressed = mutableStateMapOf<String, Int>()
  private val sending = mutableStateMapOf<String, Boolean>()
  private var loaded = false

  /** Reads your recent thumbs once, so the buttons show them after a restart. Quiet if the tablet isn't ready. */
  fun loadIfNeeded() {
    if (loaded) return
    loaded = true
    scope.launch {
      val res = client.getTrust(url(), token())
      if (res is TrustResult.Success) res.snapshot?.thumbs?.forEach { (id, v) -> pressed.putIfAbsent(id, v) }
    }
  }

  /** Layer switches: reads them when the chat opens, so the words copy, the thumbs and health_status follow them. */
  fun loadSwitches() {
    LayerSwitches.loadPhone(viewModel.getApplication<Application>())
    scope.launch { LayerSwitches.refresh(url(), token()) }
  }

  fun press(message: MessageEntity, value: Int) {
    if (!LayerSwitches.phoneOn(LayerSwitches.PHONE_THUMBS)) return
    if (sending[message.id] == true || pressed[message.id] == value) return
    sending[message.id] = true
    scope.launch {
      try {
        val feedbackText =
          if (message.afterNotifications) NotificationRetention.NOTIFICATION_REPLY_NOTE
          else message.content
        when (val res = client.sendThumb(url(), token(), message.id, value, feedbackText)) {
          is TrustResult.Success -> pressed[message.id] = value
          is TrustResult.Failure -> {
            if (res.errorCode == "http_401" && token().isNotBlank()) {
              viewModel.signOutGoogleAccount()
              viewModel.showError("Signed out, sign in again")
            } else {
              viewModel.showError("Thumb not saved: ${res.message}")
            }
          }
        }
      } finally {
        sending.remove(message.id)
      }
    }
  }

  /**
   * A copy of a message you just typed in a Rivia chat, so your words count (6.3). Quiet: if the tablet can't be
   * reached, the message still goes to Rivia as always and only this copy is lost.
   */
  fun sendWords(
    text: String,
    previousReply: String?,
    previousReplyAtMs: Long? = null,
    chatId: String? = null,
    previousReplyAfterNotifications: Boolean = false,
  ): String? {
    if (text.isBlank()) return null
    // Layer switches: no copy at all while both 6.3 words and Layer 7 are off on the tablet.
    if (!LayerSwitches.wordsCopyOn()) return null
    // Step 7.1: the send time is taken here, before the network call, so a slow tablet doesn't skew it.
    val sentAt = System.currentTimeMillis()
    // Line after Flash (Dec 3): the id is made here and handed to her mood line first, so the reply that is about to
    // start asks the tablet for the line after the Flash read of this very message (?after=<id>).
    val messageId = UUID.randomUUID().toString()
    MoodLine.expectAfter(messageId, sentAt)
    // Memory M5 (Dec 4): the same id lets this reply's memory block find his message on the tablet.
    com.example.network.MemoryLine.expectAfter(messageId, sentAt)
    // Memory M2 (Dec 3): the chat id goes only to a tablet that lists the Day Log (l9); an older one would refuse the copy.
    val chat = if (LayerSwitches.memoryOnTablet()) chatId else null
    val body =
      TabletTrustClient.wordsBody(
        messageId = messageId,
        text = text,
        replyText = previousReply,
        sentAtMs = sentAt,
        replyAtMs = previousReplyAtMs,
        chatId = chat,
        replyAfterNotifications = previousReplyAfterNotifications,
      )
    scope.launch {
      viewModel.tabletOutbox.enqueue(TabletOutbox.KIND_WORDS, messageId, chat, body.toString())
    }
    return messageId
  }

  /**
   * Dec 6 (photos: "Keep everywhere"): the photos he just sent go to the tablet too, which keeps them with the day log
   * (and its Drive backup), under the same message id as his words. Only to a tablet with the Day Log (l9); quiet:
   * if the tablet can't be reached, Rivia still sees the photo and the chat keeps it.
   */
  fun sendPhotos(paths: List<String>, messageId: String?, chatId: String?) {
    if (paths.isEmpty() || !LayerSwitches.memoryOnTablet()) return
    val id = messageId ?: UUID.randomUUID().toString()
    val at = System.currentTimeMillis()
    scope.launch {
      for (path in paths) {
        val body = TabletOutbox.imageBody(path, chatId, at)
        viewModel.tabletOutbox.enqueue(TabletOutbox.KIND_IMAGE, id, chatId, body.toString())
      }
    }
  }

  private suspend fun url() = viewModel.keyRepository.getTabletServerUrl()

  private suspend fun token() = viewModel.keyRepository.getTabletAppToken()
}

/** Two small buttons for the quiet action row under one of Rivia's replies. Draws nothing on Lab chats. */
@Composable
internal fun TrustThumbButtons(message: MessageEntity, state: TrustThumbsState) {
  if (!message.chatKind.equals("Rivia", ignoreCase = true) || message.status != "completed") return
  if (!LayerSwitches.phoneOn(LayerSwitches.PHONE_THUMBS)) return
  val now = state.pressed[message.id]
  IconButton(
    onClick = { state.press(message, 1) },
    modifier = Modifier.size(38.dp).minimumInteractiveComponentSize().testTag("thumb_up_${message.id}"),
  ) {
    Icon(
      imageVector = if (now == 1) Icons.Filled.ThumbUp else Icons.Outlined.ThumbUp,
      contentDescription = if (now == 1) "You gave this a thumbs up" else "Thumbs up",
      tint = if (now == 1) RiviaIconActive else RiviaIconDefault,
      modifier = Modifier.size(16.dp),
    )
  }
  IconButton(
    onClick = { state.press(message, -1) },
    modifier = Modifier.size(38.dp).minimumInteractiveComponentSize().testTag("thumb_down_${message.id}"),
  ) {
    Icon(
      imageVector = if (now == -1) Icons.Filled.ThumbDown else Icons.Outlined.ThumbDown,
      contentDescription = if (now == -1) "You gave this a thumbs down" else "Thumbs down",
      tint = if (now == -1) RiviaIconActive else RiviaIconDefault,
      modifier = Modifier.size(16.dp),
    )
  }
}
