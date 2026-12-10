package com.example.network

import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

// Memory suite M2 (Jordan, Dec 3: "Do M2 first then push both together"): the client for the Memory Suite screen.
// GET /phone/v1/memory on the tablet: whether the Day Log is logging, and counts only (today's log, long-term memories, open
// questions, archived nights). Never any message text. Same door and rules as /phone/v1/style: plain HTTP with the app
// token, never an MCP tool, so Gemini never sees it. No retries, 10 s timeouts, never logs or shows the app token.
// The Day Log's switch (l9) itself is read and set through /phone/v1/toggles, like every other layer switch.

data class MemoryCounts(
  val todayEvents: Int,
  val todayDays: Int,
  val memories: Int,
  val openQuestions: Int,
  val archives: Int,
)

/** The newest dream report (M3, shadow). status: "ok", "failed" or "skipped". lines are the dream's own words. */
data class DreamReport(
  val night: String,
  val mode: String,
  val status: String,
  val lines: List<String>,
  val events: Int,
  val newMemories: Int,
  val questions: Int,
  val costUsd: Double?,
  val manual: Boolean,
  /** How many nights so far gave a good report. */
  val okNights: Int,
)

/**
 * One part of the memory suite. state: "built", "next" or "later". on (Dec 5): whether its switch runs right now, so the
 * screen shows LIVE or OFF; null from a tablet that doesn't send it, which falls back to state.
 */
data class MemoryStep(val id: String, val title: String, val state: String, val what: String, val on: Boolean? = null)

data class MemorySnapshot(
  val on: Boolean,
  val counts: MemoryCounts?,
  val rawDays: Int,
  val archiveNights: Int,
  val dreamAt: String,
  val steps: List<MemoryStep>,
  val problem: String,
  val dreamOn: Boolean = false,
  val lastDream: DreamReport? = null,
  /** Dec 5: whether 9.4 (the dream saves memories and clears the day) runs; null from an older tablet. */
  val savesOn: Boolean? = null,
)

/** M6 (Dec 4): one memory she keeps, in her words. */
data class MemoryItem(val id: Int, val kind: String, val text: String, val happened: String, val confidence: Double)

data class MemoryQuestion(val id: Int, val text: String, val why: String)

data class MemoryItems(val memories: List<MemoryItem>, val questions: List<MemoryQuestion>, val reports: List<DreamReport>)

sealed class MemoryResult {
  data class Success(val snapshot: MemorySnapshot) : MemoryResult()

  data class Failure(val message: String, val errorCode: String? = null) : MemoryResult()
}

class TabletMemoryClient {
  companion object {
    const val NOT_INSTALLED_MESSAGE = "The memory suite isn't installed on the tablet yet"
    private const val WRONG_DOOR_FALLBACK = "This token isn't for the app door."

    /**
     * Dec 6 (Jordan: "Let's give rivia the ability you see my screen and images"; photos: "Keep everywhere"): where one
     * photo goes, TabletDoors.Turn.IMAGE with his message's id, the chat and when he sent it. Null when the address is bad.
     */
    fun imageUrl(serverUrl: String, messageId: String, chatId: String?, atMs: Long): String? {
      val base = TabletDoors.url(serverUrl, TabletDoors.Turn.IMAGE).getOrNull() ?: return null
      val b = base.toHttpUrlOrNull()?.newBuilder() ?: return null
      b.addQueryParameter("message_id", messageId.take(80))
      if (!chatId.isNullOrBlank() && chatId.length <= 80) b.addQueryParameter("chat_id", chatId)
      b.addQueryParameter("at", atMs.toString())
      return b.build().toString()
    }

    fun buildUrl(rawServerUrl: String): Result<String> =
      TabletDoors.url(rawServerUrl, TabletDoors.Screens.MEMORY)

    fun buildItemsUrl(rawServerUrl: String): Result<String> =
      TabletDoors.url(rawServerUrl, TabletDoors.Screens.MEMORY_ITEMS)

    fun buildPostUrl(rawServerUrl: String, pathOrSub: String): Result<String> {
      val path =
        when (pathOrSub) {
          "/item", TabletDoors.Settings.MEMORY_ITEM -> TabletDoors.Settings.MEMORY_ITEM
          "/question", TabletDoors.Settings.MEMORY_QUESTION -> TabletDoors.Settings.MEMORY_QUESTION
          else -> pathOrSub
        }
      return TabletDoors.url(rawServerUrl, path)
    }

    private fun str(o: JSONObject?, key: String): String =
      if (o == null || !o.has(key) || o.isNull(key)) "" else o.optString(key, "")

    private fun objects(arr: JSONArray?): List<JSONObject> = buildList {
      if (arr == null) return@buildList
      for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { add(it) }
    }

    private fun dream(o: JSONObject?): DreamReport? {
      if (o == null) return null
      val c = o.optJSONObject("counts")
      val lines = o.optJSONArray("lines")
      return DreamReport(
        night = str(o, "night"),
        mode = str(o, "mode"),
        status = str(o, "status"),
        lines = buildList { if (lines != null) for (i in 0 until lines.length()) lines.optString(i, "").takeIf { it.isNotBlank() }?.let { add(it) } },
        events = c?.optInt("events", 0) ?: 0,
        newMemories = c?.optInt("new", 0) ?: 0,
        questions = c?.optInt("questions", 0) ?: 0,
        costUsd = if (c != null && c.has("cost_usd") && !c.isNull("cost_usd")) c.optDouble("cost_usd") else null,
        manual = c?.optBoolean("manual", false) ?: false,
        okNights = o.optInt("ok_nights", 0),
      )
    }

    /** GET /phone/v1/memory/items -> the memory screen's lists. Unknown fields are ignored. */
    fun parseItems(obj: JSONObject): MemoryItems =
      MemoryItems(
        memories =
          objects(obj.optJSONArray("memories")).map {
            MemoryItem(it.optInt("id"), str(it, "kind"), str(it, "text"), str(it, "happened"), it.optDouble("confidence", 0.0))
          },
        questions = objects(obj.optJSONArray("questions")).map { MemoryQuestion(it.optInt("id"), str(it, "text"), str(it, "why")) },
        reports = objects(obj.optJSONArray("reports")).mapNotNull { dream(it) },
      )

    /** GET /phone/v1/memory's reply -> what the screen draws. Unknown fields are ignored. */
    fun parseSnapshot(obj: JSONObject): MemorySnapshot {
      val c = if (obj.isNull("counts")) null else obj.optJSONObject("counts")
      val keeps = obj.optJSONObject("keeps")
      return MemorySnapshot(
        on = obj.optBoolean("on", false),
        counts =
          c?.let {
            MemoryCounts(
              todayEvents = it.optInt("today_events", 0),
              todayDays = it.optInt("today_days", 0),
              memories = it.optInt("memories", 0),
              openQuestions = it.optInt("open_questions", 0),
              archives = it.optInt("archives", 0),
            )
          },
        rawDays = keeps?.optInt("raw_days", 1) ?: 1,
        archiveNights = keeps?.optInt("archive_nights", 3) ?: 3,
        dreamAt = str(obj, "dream_at"),
        steps =
          objects(obj.optJSONArray("steps")).mapNotNull {
            val id = str(it, "id")
            if (id.isBlank()) null
            else
              MemoryStep(
                id, str(it, "title").ifBlank { id }, str(it, "state"), str(it, "what"),
                on = if (it.has("on") && !it.isNull("on")) it.optBoolean("on") else null,
              )
          },
        problem = str(obj, "problem"),
        dreamOn = obj.optBoolean("dream_on", false),
        lastDream = if (obj.isNull("last_dream")) null else dream(obj.optJSONObject("last_dream")),
        savesOn = if (obj.has("saves_on") && !obj.isNull("saves_on")) obj.optBoolean("saves_on") else null,
      )
    }
  }

  private val httpClient: OkHttpClient =
    OkHttpClient.Builder()
      .connectTimeout(10, TimeUnit.SECONDS)
      .readTimeout(10, TimeUnit.SECONDS)
      .callTimeout(10, TimeUnit.SECONDS)
      .retryOnConnectionFailure(false)
      .build()

  /** M6: the memory screen's lists, or null on any problem (the card says so). */
  suspend fun getItems(serverUrl: String, appToken: String): MemoryItems? =
    withContext(Dispatchers.IO) {
      val url = buildItemsUrl(serverUrl).getOrNull() ?: return@withContext null
      val token = TabletMcpClient.normalizeAppToken(appToken)
      if (token.isBlank()) return@withContext null
      try {
        httpClient.newCall(Request.Builder().url(url).header("Authorization", "Bearer $token").get().build()).execute().use {
          val p = parse(it.body?.string().orEmpty())
          if (it.code == 200 && p != null && p.optBoolean("ok", false)) parseItems(p) else null
        }
      } catch (_: IOException) {
        null
      }
    }

  private val uploadClient: OkHttpClient =
    httpClient.newBuilder().writeTimeout(30, TimeUnit.SECONDS).callTimeout(45, TimeUnit.SECONDS).build()

  /** Dec 6: sends one photo to the tablet, which keeps it with the day log. True when the tablet kept it. Quiet. */
  suspend fun postImage(serverUrl: String, appToken: String, messageId: String, chatId: String?, atMs: Long, file: java.io.File): Boolean =
    withContext(Dispatchers.IO) {
      val url = imageUrl(serverUrl, messageId, chatId, atMs) ?: return@withContext false
      val token = TabletMcpClient.normalizeAppToken(appToken)
      if (token.isBlank() || !file.isFile) return@withContext false
      val req =
        Request.Builder().url(url).header("Authorization", "Bearer $token")
          .post(file.asRequestBody("image/jpeg".toMediaType())).build()
      try {
        uploadClient.newCall(req).execute().use { it.code == 200 && parse(it.body?.string().orEmpty())?.optBoolean("ok") == true }
      } catch (_: IOException) {
        false
      }
    }

  /** Outbox delivery for one photo copy, keeping HTTP status so the outbox knows whether to retry or drop. */
  suspend fun postImageWithResult(
    serverUrl: String,
    appToken: String,
    messageId: String,
    chatId: String?,
    atMs: Long,
    file: java.io.File,
  ): OutboxSendResult =
    withContext(Dispatchers.IO) {
      val url =
        imageUrl(serverUrl, messageId, chatId, atMs)
          ?: return@withContext OutboxSendResult.RetryableError("invalid_url")
      val token = TabletMcpClient.normalizeAppToken(appToken)
      if (token.isBlank()) return@withContext OutboxSendResult.Unauthorized
      if (!file.isFile) return@withContext OutboxSendResult.PermanentError(404, "missing_file")
      val req =
        Request.Builder()
          .url(url)
          .header("Authorization", "Bearer $token")
          .post(file.asRequestBody("image/jpeg".toMediaType()))
          .build()
      try {
        uploadClient.newCall(req).execute().use { resp ->
          TabletOutbox.classifyHttpStatus(resp.code)
        }
      } catch (_: SocketTimeoutException) {
        OutboxSendResult.RetryableError("timeout")
      } catch (_: InterruptedIOException) {
        OutboxSendResult.RetryableError("timeout")
      } catch (_: IOException) {
        OutboxSendResult.RetryableError("network_error")
      }
    }

  /** M6: forget, edit or delete one memory; drop one question. True when the tablet saved it. */
  suspend fun post(serverUrl: String, appToken: String, sub: String, body: JSONObject): Boolean =
    withContext(Dispatchers.IO) {
      val url = buildPostUrl(serverUrl, sub).getOrNull() ?: return@withContext false
      val token = TabletMcpClient.normalizeAppToken(appToken)
      if (token.isBlank()) return@withContext false
      val req =
        Request.Builder().url(url).header("Authorization", "Bearer $token")
          .post(body.toString().toRequestBody("application/json".toMediaType())).build()
      try {
        httpClient.newCall(req).execute().use { it.code == 200 }
      } catch (_: IOException) {
        false
      }
    }

  suspend fun getMemory(serverUrl: String, appToken: String): MemoryResult =
    withContext(Dispatchers.IO) {
      val url =
        buildUrl(serverUrl).getOrElse { err ->
          return@withContext MemoryResult.Failure(err.message ?: TabletDoors.URL_RULE)
        }
      val cleanToken = TabletMcpClient.normalizeAppToken(appToken)
      if (cleanToken.isBlank()) return@withContext MemoryResult.Failure("Sign in first")
      val request = Request.Builder().url(url).header("Authorization", "Bearer $cleanToken").get().build()
      try {
        httpClient.newCall(request).execute().use { resp ->
          val raw = resp.body?.string().orEmpty()
          val parsed = parse(raw)
          if (resp.code != 200) {
            val (msg, code) = failure(resp.code, parsed, cleanToken)
            return@withContext MemoryResult.Failure(msg, code)
          }
          if (parsed == null || !parsed.optBoolean("ok", false)) {
            return@withContext MemoryResult.Failure(NOT_INSTALLED_MESSAGE)
          }
          MemoryResult.Success(parseSnapshot(parsed))
        }
      } catch (_: SocketTimeoutException) {
        MemoryResult.Failure("Tablet didn't answer", "timeout")
      } catch (_: InterruptedIOException) {
        MemoryResult.Failure("Tablet didn't answer", "timeout")
      } catch (_: IOException) {
        MemoryResult.Failure("Couldn't reach the tablet", "network_error")
      }
    }

  private fun failure(status: Int, parsed: JSONObject?, cleanToken: String): Pair<String, String> {
    if (status == 401) return "Signed out, sign in again" to "http_401"
    if (status == 404 || status == 405) return NOT_INSTALLED_MESSAGE to "http_$status"
    if (parsed != null && parsed.opt("ok") == false && !parsed.isNull("error")) {
      val err = sanitize(parsed.optString("error", "").trim(), cleanToken)
      val code = parsed.optString("code", "").trim()
      if (err.isNotEmpty()) return err to code.ifBlank { "http_$status" }
    }
    if (status == 403) {
      val desc = if (parsed == null) "" else sanitize(parsed.optString("error_description", "").trim(), cleanToken)
      return desc.ifBlank { WRONG_DOOR_FALLBACK } to "http_403"
    }
    return "HTTP $status" to "http_$status"
  }

  private fun parse(raw: String): JSONObject? {
    val t = raw.trim()
    if (!t.startsWith("{")) return null
    return try {
      JSONObject(t)
    } catch (_: Exception) {
      null
    }
  }

  private fun sanitize(raw: String, cleanToken: String): String =
    if (cleanToken.length >= 4) raw.replace(cleanToken, "[REDACTED]") else raw
}
