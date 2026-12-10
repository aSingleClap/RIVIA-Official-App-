package com.example.network

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

// Layer 1 live (Nov 25). Jordan: "Can layer one go live now instead of being shadowed?"
// Her mood line (Step 1.6) is written on the tablet by rivia_inject.for_gemini(). This file asks the tablet for that
// line once per Rivia reply, by plain HTTP to GET /phone/v1/emotion/line with the existing app token, the same way the mood
// dial reads /phone/v1/emotion. It is never a Gemini tool: the phone reads the line and puts it into her instructions itself.
// Two things must both be on before anything reaches her:
//   1. the tablet's shadow for the mood line is off (a hand edit on the tablet, by design), and
//   2. the App switch "1.6 Mood line to Gemini" on this phone is on.
// Fails safe: if the tablet is slow (over 1.5 s), unreachable, signed out, in shadow, says she's neutral, or sends
// anything odd, the reply goes out with no mood line, exactly as before. Never logs or shows the app token.
//
// Line after Flash (Dec 3; tablet side PR #41, Jordan Nov 28: "Lets make this change"): on Nov 27 the app asked for
// the line while the tablet's Flash read of his typed message was still running, so Step 3's push landed after the
// reply had gone out and Gemini never heard it. Now the copy of his typed message (TrustThumbs.sendWords) gets its
// message_id first and hands it here, and the line is asked for with ?after=<that id>. The tablet waits for that read
// (at most 3.5 s) before building the line, so the phone waits up to AFTER_WAIT_MS instead of WAIT_MS for that reply.
// No id (the words copy is off, a Live call, a regenerate): the line is asked for at once, exactly as before.
//
// Layer 8 live (8.10, Dec 4; Jordan: "Lets just build the layers"): the tablet also sends "style", one or two short
// sentences on how she should sound for this reply (light and quick, dry, gentle and brief; steady when he's worked
// up). It goes after her mood: "How to sound right now: ...". Same switch (1.6) and the same fail-safe: an old tablet
// sends no style and the line goes out exactly as before.

/** What the tablet answered for one reply. line is "" when there is nothing to send. */
data class MoodLineFetch(
  val line: String,
  val shadow: Boolean?,
  val problem: String,
  /** With ?after=: "done", "timeout" or "skipped" as the tablet reported it; "" when not asked for. */
  val read: String = "",
  /** With ?after=: how long the tablet waited for the read, in ms; null when not reported. */
  val waitedMs: Int? = null,
  /** Layer 8 (8.10, Dec 4): how she should sound for this reply, as the tablet wrote it; "" for none. */
  val style: String = "",
  /** 3.5 live (Dec 4): code-made caution flags; "" for none. */
  val caution: String = "",
  /** Layer 6 live (Dec 4): what Jordan has stepped her up to, as plain permissions; "" for none. */
  val permissions: String = "",
)

class TabletMoodLineClient(
  private val httpClient: OkHttpClient = defaultHttpClient(),
) {
  companion object {
    /** Total time the phone waits for the tablet before sending the reply without a mood line. */
    const val WAIT_MS = 1500L

    /** With ?after=: the tablet's own wait (3.5 s, rivia_line_wait.WAIT_S) plus 1.5 s for the network. */
    const val AFTER_WAIT_MS = 5000L

    /** The tablet takes message ids up to 80 characters (rivia_line_wait.ID_MAX). */
    const val AFTER_ID_MAX = 80

    fun buildLineUrl(rawServerUrl: String, afterId: String? = null): Result<String> =
      TabletDoors.url(rawServerUrl, TabletDoors.LegacyFallback.EMOTION_LINE).map { base ->
        val id = afterId?.trim().orEmpty()
        if (id.isEmpty() || id.length > AFTER_ID_MAX) {
          base
        } else {
          base + "?after=" + java.net.URLEncoder.encode(id, "UTF-8")
        }
      }

    fun parseOkJson(json: JSONObject): MoodLineFetch {
      val shadow = if (json.has("shadow") && !json.isNull("shadow")) json.optBoolean("shadow") else null
      val line = if (json.isNull("line")) "" else json.optString("line", "")
      val read = if (json.isNull("read")) "" else json.optString("read", "")
      val waited = if (json.has("waited_ms") && !json.isNull("waited_ms")) json.optInt("waited_ms") else null
      val style = if (json.isNull("style")) "" else json.optString("style", "")
      val caution = if (json.isNull("caution")) "" else json.optString("caution", "")
      val permissions = if (json.isNull("permissions")) "" else json.optString("permissions", "")
      return MoodLineFetch(line, shadow, "", read, waited, style, caution, permissions)
    }

    private fun defaultHttpClient(): OkHttpClient =
      OkHttpClient.Builder()
        .connectTimeout(WAIT_MS, TimeUnit.MILLISECONDS)
        .readTimeout(WAIT_MS, TimeUnit.MILLISECONDS)
        .callTimeout(WAIT_MS, TimeUnit.MILLISECONDS)
        .retryOnConnectionFailure(false)
        .build()
  }

  /** Same client, with room for the tablet's wait for the Flash read (used only with ?after=). */
  private val afterClient: OkHttpClient =
    httpClient.newBuilder()
      .readTimeout(AFTER_WAIT_MS, TimeUnit.MILLISECONDS)
      .callTimeout(AFTER_WAIT_MS, TimeUnit.MILLISECONDS)
      .build()

  suspend fun getLine(serverUrl: String, appToken: String, afterId: String? = null): MoodLineFetch =
    withContext(Dispatchers.IO) {
      val url =
        buildLineUrl(serverUrl, afterId).getOrElse {
          return@withContext MoodLineFetch("", null, "the tablet address isn't set")
        }
      val cleanToken = TabletMcpClient.normalizeAppToken(appToken)
      if (cleanToken.isBlank()) return@withContext MoodLineFetch("", null, "not signed in")
      val request = Request.Builder().url(url).get().header("Authorization", "Bearer $cleanToken").build()
      val usesAfter = url.contains("?after=")
      try {
        (if (usesAfter) afterClient else httpClient).newCall(request).execute().use { resp ->
          val raw = resp.body?.string().orEmpty().trim()
          val json =
            if (raw.startsWith("{")) {
              try {
                JSONObject(raw)
              } catch (_: Exception) {
                null
              }
            } else {
              null
            }
          when {
            resp.code == 401 -> MoodLineFetch("", null, "signed out on the tablet")
            resp.code == 404 || resp.code == 405 -> MoodLineFetch("", null, "the tablet has no mood line route yet")
            json?.optString("code") == "layer_off" -> MoodLineFetch("", null, "Layer 1 is off on the tablet")
            resp.code != 200 || json == null || !json.optBoolean("ok", false) ->
              MoodLineFetch("", null, "the tablet answered with an error")
            else -> parseOkJson(json)
          }
        }
      } catch (_: InterruptedIOException) {
        MoodLineFetch("", null, "the tablet didn't answer in time")
      } catch (_: IOException) {
        MoodLineFetch("", null, "couldn't reach the tablet")
      }
    }
}

/** The phone's side of her mood line: the App switch check, the safety checks, the wording, and the last result. */
object MoodLine {
  private val client = TabletMoodLineClient()

  /** A words-copy id waits at most this long for its reply to pick it up; older ones are dropped. */
  const val PENDING_MAX_MS = 30_000L

  /** The message_id of the typed message just copied to the tablet, and when, for the reply about to start. */
  @Volatile private var pendingAfter: Pair<String, Long>? = null

  /** TrustThumbs.sendWords calls this with the copy's message_id, before the reply starts. */
  fun expectAfter(messageId: String, nowMs: Long = System.currentTimeMillis()) {
    if (messageId.isBlank() || messageId.length > TabletMoodLineClient.AFTER_ID_MAX) return
    pendingAfter = messageId to nowMs
  }

  /** The waiting id for this reply, if fresh; it is used once. */
  fun takeAfter(nowMs: Long = System.currentTimeMillis()): String? {
    val p = pendingAfter ?: return null
    pendingAfter = null
    return if (nowMs - p.second in 0..PENDING_MAX_MS) p.first else null
  }

  /** How the wait for the Flash read went, as a few words for the 1.6 row ("" when there was no wait). */
  fun waitNote(fetch: MoodLineFetch): String {
    val secs = fetch.waitedMs?.let { String.format(java.util.Locale.US, "%.1f s", it / 1000.0) }
    return when (fetch.read) {
      "done" -> " It waited ${secs ?: "a moment"} for the tablet's read of your message."
      "timeout" -> " The tablet's read of your message took longer than ${secs ?: "3.5 s"}, so the line is from before it."
      "skipped" -> " No wait: the read of your message is switched off on the tablet."
      else -> ""
    }
  }

  /** One plain sentence about the last Rivia reply, shown on the 1.6 row. */
  var lastStatus by mutableStateOf("No Rivia reply since the app opened.")
    private set

  /**
   * Dec 5 (Rivia's idea, passed on by Jordan): her temperament for the particles, from the style the tablet chose for
   * her latest reply: -1 loose (light, casual) .. +1 tight (serious, analytical); 0 for plain or none yet.
   */
  var temperament by mutableFloatStateOf(0f)
    private set

  /** crisp (focused) and gentle (careful) hold tight; dry, deadpan and playful loosen; strength 0-3 sets how far. */
  fun temperamentOf(style: String?): Float? {
    val s = style?.lowercase()?.trim().orEmpty()
    if (s.isEmpty()) return null
    val base =
      when {
        "crisp" in s -> 1.0f
        "gentle" in s -> 0.6f
        "playful" in s -> -1.0f
        "dry" in s -> -0.35f
        "deadpan" in s -> -0.3f
        "plain" in s -> 0f
        else -> return null
      }
    val strength = Regex("""strength (\d)""").find(s)?.groupValues?.get(1)?.toIntOrNull()
    val scale = if (strength == null) 0.7f else (0.4f + 0.2f * strength).coerceIn(0.4f, 1f)
    return (base * scale).coerceIn(-1f, 1f)
  }

  /**
   * The words Gemini gets, or "" for none. The tablet's words go in unchanged, between a fixed start and end.
   * The scale matches the tablet's: faint 1, mild 2, moderate 3, strong 4.
   */
  fun frame(tabletLine: String): String {
    // The tablet sends e.g. "mood: annoyance, intensity 2 of 4". Drop its "mood:" start so it isn't said twice.
    val words = tabletLine.trim().removePrefix("mood:").trim()
    return "Your mood right now: $words (1 is faint, 4 is strong). Let it color how you speak, never what you do."
  }

  /**
   * Layer 8 live (8.10, Dec 4, Jordan: "Lets just build the layers"): the tablet's style sentence made safe, or null.
   * One line, at most STYLE_MAX characters, no "fear" or "scared". It goes after her mood, as written.
   */
  const val STYLE_MAX = 300

  fun cleanStyle(raw: String): String? {
    val oneLine = raw.replace('\r', ' ').replace('\n', ' ').replace(Regex("\\s+"), " ").trim()
    if (oneLine.isEmpty() || oneLine.length > STYLE_MAX) return null
    val lower = oneLine.lowercase()
    if ("fear" in lower || "scared" in lower) return null
    return oneLine
  }

  /**
   * Dec 4 (Jordan: "Yes go ahead with all of it"): 3.5 caution flags and Layer 6's permissions ride after her mood and
   * style, each checked like the style (one line, no fear). "" pieces are left out.
   */
  fun withExtras(text: String, caution: String?, permissions: String?): String {
    val parts = mutableListOf<String>()
    if (text.isNotBlank()) parts.add(text)
    cleanStyle(caution ?: "")?.let { parts.add(it) }
    cleanStyle(permissions ?: "")?.let { parts.add("What you may do on your own: $it") }
    return parts.joinToString(" ")
  }

  /** Her mood sentence (may be "") with Layer 8's style after it. */
  fun withStyle(framedMood: String, style: String?): String =
    when {
      style.isNullOrBlank() -> framedMood
      framedMood.isBlank() -> "How to sound right now: $style"
      else -> "$framedMood How to sound right now: $style"
    }

  /** The tablet's line made safe: one short line, no "fear" or "scared". Null if it fails a check. */
  fun clean(raw: String): String? {
    val oneLine = raw.replace('\r', ' ').replace('\n', ' ').replace(Regex("\\s+"), " ").trim().trimEnd('.').trim()
    if (oneLine.isEmpty() || oneLine.length > 120) return null
    val lower = oneLine.lowercase()
    if ("fear" in lower || "scared" in lower) return null
    return oneLine
  }

  internal fun recordSwitchOff(record: Boolean) {
    if (record) lastStatus = "Last reply: no mood line. The App switch is off."
  }

  internal fun applyFetch(fetch: MoodLineFetch, record: Boolean): String {
    if (fetch.problem.isNotEmpty()) {
      if (record) lastStatus = "Last reply: no mood line. ${fetch.problem.replaceFirstChar { it.uppercase() }}."
      return ""
    }
    val style = cleanStyle(fetch.style)
    if (record) temperamentOf(fetch.style)?.let { temperament = it }
    val styleNote = if (style != null) " Her style went too." else ""
    if (fetch.line.isBlank()) {
      if (record) {
        lastStatus =
          when (fetch.shadow) {
            true -> "Last reply: no mood line. The tablet's mood line is still in shadow (logged only)."
            false -> "Last reply: no mood line. She reads neutral, and neutral sends nothing."
            null -> "Last reply: no mood line. She reads neutral, or the tablet is still in shadow."
          } + styleNote + waitNote(fetch)
      }
      return withExtras(withStyle("", style), fetch.caution, fetch.permissions)
    }
    val safe = clean(fetch.line)
    if (safe == null) {
      if (record) lastStatus = "Last reply: no mood line. The tablet's line failed the app's checks." + styleNote
      return withExtras(withStyle("", style), fetch.caution, fetch.permissions)
    }
    if (record) lastStatus = "Last reply: sent \"$safe\"." + styleNote + waitNote(fetch)
    return withExtras(withStyle(frame(safe), style), fetch.caution, fetch.permissions)
  }

  /**
   * Called once per Rivia reply, before the first request to Gemini. Returns the framed line, or "" for none.
   * Never throws. record = false (the request preview) leaves the 1.6 row's status alone.
   */
  suspend fun forTurn(context: Context, serverUrl: String, appToken: String, record: Boolean = true): String {
    try {
      LayerSwitches.loadPhone(context)
      if (!LayerSwitches.moodLineOn()) {
        recordSwitchOff(record)
        return ""
      }
      // Line after Flash: only a real reply uses up the waiting id; the request preview (record = false) leaves it.
      val afterId = if (record) takeAfter() else null
      val fetch = client.getLine(serverUrl, appToken, afterId)
      return applyFetch(fetch, record)
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      if (record) lastStatus = "Last reply: no mood line. Something went wrong reading it."
      return ""
    }
  }
}
