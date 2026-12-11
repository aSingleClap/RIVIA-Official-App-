package com.example.network

import android.content.Context
import java.io.IOException
import java.io.InterruptedIOException
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

// Refactor piece 6: one before-reply call (GET TabletDoors.Turn.CONTEXT?after=<id>) that fetches her mood line,
// style, caution, permissions, read/waited_ms AND her memory recall block in a single round trip.
// Plain HTTP with the app token, never an MCP tool, never logs or shows the app token.
// Fails safe: slow, unreachable, off or odd = empty strings and the reply goes ahead as before.

data class TurnAction(
  val summary: String,
  val state: String,
)

data class TurnContextFetch(
  val mood: MoodLineFetch,
  val memoryText: String,
  val actions: List<TurnAction> = emptyList(),
)

data class BeforeReplyResult(
  val moodPart: String,
  val memoryPart: String,
  val actionsPart: String = "",
) {
  val combined: String
    get() = listOf(moodPart, memoryPart, actionsPart).filter { it.isNotBlank() }.joinToString("\n\n")
}

class TabletTurnContextClient(
  private val httpClient: OkHttpClient = defaultHttpClient(),
) {
  companion object {
    /** Same timeout as TabletMoodLineClient when no Flash wait is requested. */
    const val WAIT_MS = TabletMoodLineClient.WAIT_MS

    /** Same timeout as TabletMoodLineClient and MemoryLine when waiting on ?after=. */
    const val AFTER_WAIT_MS = TabletMoodLineClient.AFTER_WAIT_MS

    const val AFTER_ID_MAX = TabletMoodLineClient.AFTER_ID_MAX
    const val MAX_REPORTED_ACTIONS = 5
    const val MAX_ACTION_SUMMARY_CHARS = 120

    fun parseActions(json: JSONObject): List<TurnAction> {
      if (!json.has("actions") || json.isNull("actions")) return emptyList()
      val arr = json.optJSONArray("actions") ?: return emptyList()
      return buildList {
        for (i in 0 until arr.length()) {
          val o = arr.optJSONObject(i) ?: continue
          val summary = if (o.isNull("summary")) "" else o.optString("summary", "").trim()
          val state = if (o.isNull("state")) "" else o.optString("state", "").trim().lowercase(Locale.US)
          if (summary.isNotEmpty() && state.isNotEmpty()) {
            add(TurnAction(summary = summary, state = state))
          }
        }
      }
    }

    fun formatActionsLine(actions: List<TurnAction>): String {
      val clauses =
        actions
          .mapNotNull { action ->
            val cleanSummary = action.summary.replace("\r", " ").replace("\n", " ").trim()
            val cappedSummary =
              if (cleanSummary.length > MAX_ACTION_SUMMARY_CHARS) {
                cleanSummary.take(MAX_ACTION_SUMMARY_CHARS - 1).trimEnd() + "…"
              } else {
                cleanSummary
              }
            if (cleanSummary.isEmpty()) return@mapNotNull null
            when (action.state.trim().lowercase(Locale.US)) {
              "confirmed" -> "he confirmed '$cappedSummary' (done)"
              "declined" -> "he declined '$cappedSummary'"
              "expired" -> "'$cappedSummary' expired"
              "failed" -> "'$cappedSummary' couldn't finish"
              else -> "'$cappedSummary' (${action.state.trim()})"
            }
          }
          .take(MAX_REPORTED_ACTIONS)
      if (clauses.isEmpty()) return ""
      return "Since your last reply: " + clauses.joinToString("; ") + "."
    }

    fun buildUrl(rawServerUrl: String, afterId: String? = null, preview: Boolean = false): Result<String> =
      TabletDoors.url(rawServerUrl, TabletDoors.Turn.CONTEXT).map { base ->
        val params = mutableListOf<String>()
        val id = afterId?.trim().orEmpty()
        if (id.isNotEmpty() && id.length <= AFTER_ID_MAX) {
          params.add("after=" + URLEncoder.encode(id, "UTF-8"))
        }
        if (preview) {
          params.add("preview=1")
        }
        if (params.isEmpty()) base else base + "?" + params.joinToString("&")
      }

    /**
     * Parses GET /phone/v1/turn/context JSON into the same MoodLineFetch and cleaned memory text that the two
     * old routes produced.
     */
    fun parseResponse(json: JSONObject): TurnContextFetch {
      val memoryObj = if (json.isNull("memory")) null else json.optJSONObject("memory")
      val memoryText = MemoryLine.parseJson(memoryObj)
      val actions = parseActions(json)
      if (json.optString("code") == "layer_off") {
        return TurnContextFetch(MoodLineFetch("", null, "Layer 1 is off on the tablet"), memoryText, actions)
      }
      if (!json.optBoolean("ok", false)) {
        return TurnContextFetch(MoodLineFetch("", null, "the tablet answered with an error"), "")
      }
      val parsedMood = TabletMoodLineClient.parseOkJson(json)
      val mood =
        if (parsedMood.read == "error") {
          parsedMood.copy(problem = "the tablet answered with an error")
        } else {
          parsedMood
        }
      return TurnContextFetch(mood = mood, memoryText = memoryText, actions = actions)
    }

    private fun defaultHttpClient(): OkHttpClient =
      OkHttpClient.Builder()
        .connectTimeout(WAIT_MS, TimeUnit.MILLISECONDS)
        .readTimeout(WAIT_MS, TimeUnit.MILLISECONDS)
        .callTimeout(WAIT_MS, TimeUnit.MILLISECONDS)
        .retryOnConnectionFailure(false)
        .build()
  }

  private val afterClient: OkHttpClient =
    httpClient.newBuilder()
      .readTimeout(AFTER_WAIT_MS, TimeUnit.MILLISECONDS)
      .callTimeout(AFTER_WAIT_MS, TimeUnit.MILLISECONDS)
      .build()

  suspend fun getContext(
    serverUrl: String,
    appToken: String,
    afterId: String? = null,
    preview: Boolean = false,
  ): TurnContextFetch =
    withContext(Dispatchers.IO) {
      val url =
        buildUrl(serverUrl, afterId = afterId, preview = preview).getOrElse {
          return@withContext TurnContextFetch(MoodLineFetch("", null, "the tablet address isn't set"), "")
        }
      val cleanToken = TabletMcpClient.normalizeAppToken(appToken)
      if (cleanToken.isBlank()) {
        return@withContext TurnContextFetch(MoodLineFetch("", null, "not signed in"), "")
      }
      val request = Request.Builder().url(url).get().header("Authorization", "Bearer $cleanToken").build()
      val usesAfter = url.contains("after=")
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
            resp.code == 401 -> TurnContextFetch(MoodLineFetch("", null, "signed out on the tablet"), "")
            resp.code == 404 || resp.code == 405 ->
              TurnContextFetch(MoodLineFetch("", null, "the tablet has no turn context route yet"), "")
            json?.optString("code") == "layer_off" -> parseResponse(json)
            resp.code != 200 || json == null || !json.optBoolean("ok", false) ->
              TurnContextFetch(MoodLineFetch("", null, "the tablet answered with an error"), "")
            else -> parseResponse(json)
          }
        }
      } catch (e: CancellationException) {
        throw e
      } catch (_: InterruptedIOException) {
        TurnContextFetch(MoodLineFetch("", null, "the tablet didn't answer in time"), "")
      } catch (_: IOException) {
        TurnContextFetch(MoodLineFetch("", null, "couldn't reach the tablet"), "")
      } catch (_: Exception) {
        TurnContextFetch(MoodLineFetch("", null, "something went wrong reading it"), "")
      }
    }
}

/**
 * Coordinates the before-reply fetch: uses one GET turn/context call when ping lists it, and falls back to the two
 * old calls (emotion/line + memory/context) when ping is null or doesn't list turn/context. Never throws.
 */
class TurnContextFetcher(
  private val turnClient: TabletTurnContextClient = TabletTurnContextClient(),
  private val moodClient: TabletMoodLineClient = TabletMoodLineClient(),
  private val fetchMemoryLegacy: suspend (serverUrl: String, appToken: String) -> String = { url, tok ->
    MemoryLine.forTurn(url, tok)
  },
  private val moodLineEnabled: () -> Boolean = { LayerSwitches.moodLineOn() },
  private val loadPhoneSwitches: (Context?) -> Unit = { ctx -> if (ctx != null) LayerSwitches.loadPhone(ctx) },
  private val takeMoodAfter: () -> String? = { MoodLine.takeAfter() },
  private val takeMemoryAfter: () -> String? = { MemoryLine.takeAfter() },
) {
  companion object {
    fun shouldUseCombined(ping: PingInfo?): Boolean = ping?.hasRoute(TabletDoors.Turn.CONTEXT) == true
  }

  suspend fun fetchForTurn(
    context: Context?,
    serverUrl: String,
    appToken: String,
    ping: PingInfo?,
    record: Boolean = true,
  ): BeforeReplyResult {
    try {
      loadPhoneSwitches(context)
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      // Keep going with current switch state.
    }
    val moodOn =
      try {
        moodLineEnabled()
      } catch (e: CancellationException) {
        throw e
      } catch (_: Exception) {
        true
      }

    if (shouldUseCombined(ping)) {
      val afterId =
        if (record) {
          val moodAfter = takeMoodAfter()
          val memAfter = takeMemoryAfter()
          moodAfter ?: memAfter
        } else {
          null
        }
      val fetched =
        try {
          turnClient.getContext(serverUrl = serverUrl, appToken = appToken, afterId = afterId, preview = !record)
        } catch (e: CancellationException) {
          throw e
        } catch (_: Exception) {
          TurnContextFetch(MoodLineFetch("", null, "something went wrong reading it"), "")
        }
      val moodPart =
        if (!moodOn) {
          MoodLine.recordSwitchOff(record)
          ""
        } else {
          MoodLine.applyFetch(fetched.mood, record)
        }
      val memoryPart = if (record) fetched.memoryText else ""
      val actionsPart = if (record) TabletTurnContextClient.formatActionsLine(fetched.actions) else ""
      return BeforeReplyResult(moodPart = moodPart, memoryPart = memoryPart, actionsPart = actionsPart)
    }

    // Fallback for old tablets (ping is null or doesn't list turn/context): keep the two old calls in parallel.
    return coroutineScope {
      val moodDeferred = async {
        if (!moodOn) {
          MoodLine.recordSwitchOff(record)
          ""
        } else {
          val afterId = if (record) takeMoodAfter() else null
          val fetch =
            try {
              moodClient.getLine(serverUrl, appToken, afterId)
            } catch (e: CancellationException) {
              throw e
            } catch (_: Exception) {
              MoodLineFetch("", null, "something went wrong reading it")
            }
          MoodLine.applyFetch(fetch, record)
        }
      }
      val memoryDeferred =
        if (record) {
          async {
            try {
              fetchMemoryLegacy(serverUrl, appToken)
            } catch (e: CancellationException) {
              throw e
            } catch (_: Exception) {
              ""
            }
          }
        } else {
          null
        }
      BeforeReplyResult(
        moodPart = moodDeferred.await(),
        memoryPart = memoryDeferred?.await().orEmpty(),
      )
    }
  }
}
