package com.example.notifications

import com.example.data.RiviaDao
import org.json.JSONArray
import org.json.JSONObject

/**
 * Retention and scrubbing rules for turns that read notifications:
 * - rawStepsJson never keeps the recent_notifications function_result content: it is replaced with
 *   {"count":n,"kept":false} while function_call args may stay.
 * - On app start and whenever the chat list loads, any assistant reply marked afterNotifications
 *   older than 24 h has its content replaced by [NOTIFICATION_REPLY_NOTE], its thoughtSummary
 *   cleared, and any reply/thought text removed from rawStepsJson.
 */
object NotificationRetention {
  const val NOTIFICATION_REPLY_NOTE =
    "[her reply after reading your notifications; text not kept]"

  const val RETENTION_MS = 24L * 60L * 60L * 1000L

  /** Placeholder payload stored in rawStepsJson instead of recent_notifications results. */
  fun placeholderResultJson(count: Int): JSONObject =
    JSONObject().put("count", count.coerceAtLeast(0)).put("kept", false)

  /** Builds a sanitized function_result step safe to persist inside rawStepsJson. */
  fun buildSanitizedResultStep(callId: String, count: Int): JSONObject =
    JSONObject()
      .put("type", "function_result")
      .put("name", RecentNotificationsPlugin.TOOL_NAME)
      .put("call_id", callId)
      .put(
        "result",
        JSONArray().put(
          JSONObject()
            .put("type", "text")
            .put("text", placeholderResultJson(count).toString())
        ),
      )

  /**
   * Returns a copy of [rawSteps] where every recent_notifications function_result has its result
   * replaced by {"count":n,"kept":false}. Function calls (including args) are preserved.
   */
  fun sanitizeRawStepsForSave(
    rawSteps: JSONArray,
    countsByCallId: Map<String, Int> = emptyMap(),
    fallbackCount: Int? = null,
  ): JSONArray {
    val out = JSONArray()
    for (i in 0 until rawSteps.length()) {
      val step = rawSteps.optJSONObject(i) ?: continue
      out.put(sanitizeStep(step, countsByCallId, fallbackCount))
    }
    return out
  }

  fun sanitizeRawStepsJsonForSave(
    rawStepsJson: String,
    countsByCallId: Map<String, Int> = emptyMap(),
    fallbackCount: Int? = null,
  ): String {
    val arr =
      try {
        JSONArray(rawStepsJson)
      } catch (_: Exception) {
        return "[]"
      }
    return sanitizeRawStepsForSave(arr, countsByCallId, fallbackCount).toString()
  }

  private fun sanitizeStep(
    step: JSONObject,
    countsByCallId: Map<String, Int>,
    fallbackCount: Int?,
  ): JSONObject {
    val copy = JSONObject(step.toString())
    if (isRecentNotificationsResult(copy)) {
      replaceResultWithPlaceholder(copy, countsByCallId, fallbackCount)
      return copy
    }
    val contentArr = copy.optJSONArray("content")
    if (contentArr != null) {
      val newContent = JSONArray()
      for (j in 0 until contentArr.length()) {
        val part = contentArr.optJSONObject(j)
        if (part != null && isRecentNotificationsResult(part)) {
          val partCopy = JSONObject(part.toString())
          replaceResultWithPlaceholder(partCopy, countsByCallId, fallbackCount)
          newContent.put(partCopy)
        } else {
          newContent.put(contentArr.get(j))
        }
      }
      copy.put("content", newContent)
    } else {
      val contentObj = copy.optJSONObject("content")
      if (contentObj != null && isRecentNotificationsResult(contentObj)) {
        val partCopy = JSONObject(contentObj.toString())
        replaceResultWithPlaceholder(partCopy, countsByCallId, fallbackCount)
        copy.put("content", partCopy)
      }
    }
    return copy
  }

  private fun isRecentNotificationsResult(obj: JSONObject): Boolean {
    val type = obj.optString("type", "")
    if (type != "function_result") return false
    val name =
      obj.optString("name", "").trim().ifBlank {
        obj.optJSONObject("function_result")?.optString("name", "")?.trim().orEmpty()
      }
    return name == RecentNotificationsPlugin.TOOL_NAME
  }

  private fun replaceResultWithPlaceholder(
    obj: JSONObject,
    countsByCallId: Map<String, Int>,
    fallbackCount: Int?,
  ) {
    val callId = obj.optString("call_id", "").ifBlank { obj.optString("id", "") }
    val count =
      countsByCallId[callId]
        ?: extractCountFromExistingResult(obj.opt("result"))
        ?: fallbackCount
        ?: 0
    val placeholder = placeholderResultJson(count)
    when (obj.opt("result")) {
      is JSONArray ->
        obj.put(
          "result",
          JSONArray().put(
            JSONObject().put("type", "text").put("text", placeholder.toString())
          ),
        )
      is JSONObject -> obj.put("result", placeholder)
      else -> obj.put("result", placeholder.toString())
    }
  }

  private fun extractCountFromExistingResult(rawResult: Any?): Int? {
    fun parseJsonCount(s: String): Int? =
      try {
        val o = JSONObject(s)
        if (o.has("count")) o.optInt("count", 0) else null
      } catch (_: Exception) {
        null
      }

    return when (rawResult) {
      is JSONObject -> if (rawResult.has("count")) rawResult.optInt("count", 0) else null
      is String -> parseJsonCount(rawResult)
      is JSONArray -> {
        for (i in 0 until rawResult.length()) {
          val item = rawResult.optJSONObject(i) ?: continue
          val txt = item.optString("text", "")
          parseJsonCount(txt)?.let { return it }
        }
        null
      }
      else -> null
    }
  }

  /**
   * Removes reply text, thought summaries, and H7 untrimmed text from rawStepsJson when an
   * afterNotifications message shrinks after 24 h. Keeps function_call args and sanitized
   * {"count":n,"kept":false} function_result steps.
   */
  fun scrubRawStepsForShrink(rawStepsJson: String): String {
    val arr =
      try {
        JSONArray(rawStepsJson)
      } catch (_: Exception) {
        return "[]"
      }
    val out = JSONArray()
    for (i in 0 until arr.length()) {
      val step = arr.optJSONObject(i) ?: continue
      val type = step.optString("type", "")
      if (type == "h7_full_untrimmed_reply") continue
      if (type == "function_call") {
        out.put(JSONObject(step.toString()))
        continue
      }
      if (isRecentNotificationsResult(step)) {
        out.put(sanitizeStep(step, emptyMap(), null))
        continue
      }
      if (type == "thought_summary" || type == "thought") continue
      val clean = JSONObject(step.toString())
      if (clean.has("text")) {
        clean.put("text", NOTIFICATION_REPLY_NOTE)
      }
      val contentArr = clean.optJSONArray("content")
      if (contentArr != null) {
        val newContent = JSONArray()
        for (j in 0 until contentArr.length()) {
          val part = contentArr.optJSONObject(j) ?: continue
          val partType = part.optString("type", "")
          when {
            partType == "thought_summary" || partType == "thought" -> continue
            partType == "text" ->
              newContent.put(JSONObject().put("type", "text").put("text", NOTIFICATION_REPLY_NOTE))
            isRecentNotificationsResult(part) ->
              newContent.put(sanitizeStep(part, emptyMap(), null))
            else -> newContent.put(JSONObject(part.toString()))
          }
        }
        clean.put("content", newContent)
      }
      out.put(clean)
    }
    return out.toString()
  }

  /**
   * Shrinks any afterNotifications message older than 24 h (createdAt <= nowMs - 24 h).
   * Replaces content with [NOTIFICATION_REPLY_NOTE], clears thoughtSummary, and scrubs reply text
   * out of rawStepsJson. Returns the number of rows updated.
   */
  suspend fun shrinkExpiredNotificationReplies(
    dao: RiviaDao,
    nowMs: Long = System.currentTimeMillis(),
  ): Int {
    val cutoffMs = nowMs - RETENTION_MS
    val expired = dao.getNotificationMessagesOlderThan(cutoffMs)
    var shrunk = 0
    for (msg in expired) {
      val scrubbedSteps = scrubRawStepsForShrink(msg.rawStepsJson)
      if (
        msg.content != NOTIFICATION_REPLY_NOTE ||
          msg.thoughtSummary.isNotEmpty() ||
          msg.rawStepsJson != scrubbedSteps
      ) {
        dao.shrinkNotificationMessage(
          id = msg.id,
          note = NOTIFICATION_REPLY_NOTE,
          scrubbedRawStepsJson = scrubbedSteps,
        )
        shrunk++
      }
    }
    return shrunk
  }
}
