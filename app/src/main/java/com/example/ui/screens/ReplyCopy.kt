package com.example.ui.screens

import com.example.data.MessageEntity
import com.example.network.LayerSwitches
import com.example.network.TabletAppraisalClient
import com.example.network.TabletOutbox
import com.example.viewmodel.RiviaViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.json.JSONObject

// Step 3.6: a copy of each finished typed reply of hers goes to the tablet (/phone/v1/appraisal/reply) once it's on your
// screen, so the shadow rewording can be tried there. Rivia text chats only: never Lab chats, never Live voice
// messages. Each reply is sent once. Replies already in a chat when it's first opened (after a restart, or switching
// chats) are marked as seen and never sent, so old chats don't flood the tablet. Quiet: if the tablet can't be
// reached, that one copy is lost and nothing else changes. Her reply on your screen is never touched.
// Jordan (Nov 24): "Split", "Keep it all". Layer switches: sent only while Layer 3 is on (LayerSwitches.replyCopyOn).

internal class ReplyCopyState(private val viewModel: RiviaViewModel, private val scope: CoroutineScope) {
  private val seen = HashSet<String>()
  private val openedChats = HashSet<String>()

  /** Call each time the active chat's messages change. */
  fun onMessages(messages: List<MessageEntity>, isLab: Boolean) {
    val chatId = messages.firstOrNull()?.chatId ?: return
    val finished = messages.filter { it.role == "assistant" && it.status == "completed" }
    if (openedChats.add(chatId)) {
      // First look at this chat: what's already finished was seen before, not new.
      finished.forEach { seen.add(it.id) }
      return
    }
    if (isLab) return
    for (m in finished) {
      if (!seen.add(m.id)) continue
      // Layer switches: no copy at all while Layer 3 is off on the tablet. Marked as seen, so turning it back on
      // doesn't send old replies.
      if (!LayerSwitches.replyCopyOn()) continue
      if (!m.chatKind.equals("Rivia", ignoreCase = true) || m.channel != "text") continue
      val text = m.content.trim()
      if (text.isBlank()) continue
      send(m, text)
    }
  }

  private fun send(m: MessageEntity, text: String) {
    // Memory M2 (Dec 3): the chat id goes only to a tablet that lists the Day Log (l9); an older one would refuse the copy.
    val includeChatId = LayerSwitches.memoryOnTablet()
    val chatId = if (includeChatId) m.chatId else null
    val body = buildReplyBody(m, text, includeChatId)
    scope.launch {
      viewModel.tabletOutbox.enqueue(TabletOutbox.KIND_REPLY, m.id, chatId, body.toString())
    }
  }

  companion object {
    /** A short reply right after one of her tools ran is a tool report, not chat. */
    const val TOOL_ONLY_WORDS = 25

    fun buildReplyBody(m: MessageEntity, text: String = m.content.trim(), includeChatId: Boolean = false): JSONObject {
      val at = m.createdAt + m.totalTimeMs.coerceAtLeast(0L)
      val toolOnly = usedTool(m) && wordCount(text) <= TOOL_ONLY_WORDS
      val chatId = if (includeChatId) m.chatId else null
      return TabletAppraisalClient.replyBody(
        messageId = m.id,
        text = text,
        atMs = at,
        toolOnly = toolOnly,
        chatId = chatId,
        afterNotifications = m.afterNotifications,
      )
    }

    fun usedTool(m: MessageEntity): Boolean = m.rawStepsJson.contains("\"function_call\"")

    fun wordCount(text: String): Int = text.split(Regex("\\s+")).count { it.isNotBlank() }
  }
}
