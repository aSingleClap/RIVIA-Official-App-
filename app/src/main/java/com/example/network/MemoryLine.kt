package com.example.network

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

// Memory M5 recall (Jordan, Dec 4: "Yes go ahead with all of it"): once per Rivia reply the phone asks the tablet for
// what she remembers that's relevant (GET /phone/v1/memory/context?after=<the words copy's id>): a short profile, memories
// related to his message, earlier today, and at most one queued question. The text goes into her instructions after
// her mood line. Switched on the tablet (Memory Suite, 9.3). Fails safe: slow, unreachable, off or odd = no memory
// block, exactly as before. Never logs or shows the app token or the text.
object MemoryLine {
  /** The tablet waits for the Flash read like the mood line (3.5 s), plus the network. */
  const val WAIT_MS = 5000L
  const val TEXT_MAX = 4000

  @Volatile private var pendingAfter: Pair<String, Long>? = null

  private val httpClient: OkHttpClient =
    OkHttpClient.Builder()
      .connectTimeout(WAIT_MS, TimeUnit.MILLISECONDS)
      .readTimeout(WAIT_MS, TimeUnit.MILLISECONDS)
      .callTimeout(WAIT_MS, TimeUnit.MILLISECONDS)
      .retryOnConnectionFailure(false)
      .build()

  /** TrustThumbs.sendWords calls this with the copy's message_id, before the reply starts. */
  fun expectAfter(messageId: String, nowMs: Long = System.currentTimeMillis()) {
    if (messageId.isBlank() || messageId.length > 80) return
    pendingAfter = messageId to nowMs
  }

  fun takeAfter(nowMs: Long = System.currentTimeMillis()): String? {
    val p = pendingAfter ?: return null
    pendingAfter = null
    return if (nowMs - p.second in 0..30_000L) p.first else null
  }

  fun buildUrl(rawServerUrl: String, afterId: String?): Result<String> =
    TabletDoors.url(rawServerUrl, TabletDoors.LegacyFallback.MEMORY_CONTEXT).map { base ->
      val id = afterId?.trim().orEmpty()
      if (id.isEmpty() || id.length > 80) base else base + "?after=" + java.net.URLEncoder.encode(id, "UTF-8")
    }

  /** Parses the memory JSON object ({"ok": true, "text": "..."}) into cleaned text, or "" when off/failed. */
  fun parseJson(json: JSONObject?): String {
    if (json == null || !json.optBoolean("ok", false)) return ""
    return clean(if (json.isNull("text")) "" else json.optString("text", ""))
  }

  /** The tablet's text made safe: at most TEXT_MAX characters, no "fear" or "scared" line. "" when it fails. */
  fun clean(raw: String): String {
    val t = raw.trim()
    if (t.isEmpty() || t.length > TEXT_MAX) return ""
    return t.lines().filterNot { val l = it.lowercase(); "fear" in l || "scared" in l }.joinToString("\n").trim()
  }

  /** Called once per real Rivia reply. Returns the memory block or "". Never throws. */
  suspend fun forTurn(serverUrl: String, appToken: String): String =
    withContext(Dispatchers.IO) {
      try {
        val url = buildUrl(serverUrl, takeAfter()).getOrElse { return@withContext "" }
        val token = TabletMcpClient.normalizeAppToken(appToken)
        if (token.isBlank()) return@withContext ""
        val req = Request.Builder().url(url).get().header("Authorization", "Bearer $token").build()
        httpClient.newCall(req).execute().use { resp ->
          if (resp.code != 200) return@withContext ""
          val raw = resp.body?.string().orEmpty().trim()
          val json = if (raw.startsWith("{")) runCatching { JSONObject(raw) }.getOrNull() else null
          parseJson(json)
        }
      } catch (e: CancellationException) {
        throw e
      } catch (_: IOException) {
        ""
      } catch (_: Exception) {
        ""
      }
    }
}
