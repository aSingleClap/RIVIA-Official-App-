package com.example.network

import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

// Memory suite M2 (Jordan, Dec 3: "Do M2 first then push both together"): the client for the Memory Suite screen.
// GET /app/memory on the tablet: whether the Day Log is logging, and counts only (today's log, long-term memories, open
// questions, archived nights). Never any message text. Same door and rules as /app/style: plain HTTP with the app
// token, never an MCP tool, so Gemini never sees it. No retries, 10 s timeouts, never logs or shows the app token.
// The Day Log's switch (l9) itself is read and set through /app/toggles, like every other layer switch.

data class MemoryCounts(
  val todayEvents: Int,
  val todayDays: Int,
  val memories: Int,
  val openQuestions: Int,
  val archives: Int,
)

/** One build step of the memory suite. state: "built", "next" or "later". */
data class MemoryStep(val id: String, val title: String, val state: String, val what: String)

data class MemorySnapshot(
  val on: Boolean,
  val counts: MemoryCounts?,
  val rawDays: Int,
  val archiveNights: Int,
  val dreamAt: String,
  val steps: List<MemoryStep>,
  val problem: String,
)

sealed class MemoryResult {
  data class Success(val snapshot: MemorySnapshot) : MemoryResult()

  data class Failure(val message: String, val errorCode: String? = null) : MemoryResult()
}

class TabletMemoryClient {
  companion object {
    const val NOT_INSTALLED_MESSAGE = "The memory suite isn't installed on the tablet yet"
    private const val WRONG_DOOR_FALLBACK = "This token isn't for the app door."

    fun buildUrl(rawServerUrl: String): Result<String> =
      TabletMcpClient.validateServerUrl(rawServerUrl).map { it.removeSuffix("/app/mcp") + "/app/memory" }

    private fun str(o: JSONObject?, key: String): String =
      if (o == null || !o.has(key) || o.isNull(key)) "" else o.optString(key, "")

    private fun objects(arr: JSONArray?): List<JSONObject> = buildList {
      if (arr == null) return@buildList
      for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { add(it) }
    }

    /** GET /app/memory's reply -> what the screen draws. Unknown fields are ignored. */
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
            if (id.isBlank()) null else MemoryStep(id, str(it, "title").ifBlank { id }, str(it, "state"), str(it, "what"))
          },
        problem = str(obj, "problem"),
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

  suspend fun getMemory(serverUrl: String, appToken: String): MemoryResult =
    withContext(Dispatchers.IO) {
      val url =
        buildUrl(serverUrl).getOrElse { err ->
          return@withContext MemoryResult.Failure(err.message ?: "Server URL must start with https:// and end in /app/mcp")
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
