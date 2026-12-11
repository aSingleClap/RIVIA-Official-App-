package com.example

import com.example.network.BeforeReplyResult
import com.example.network.MemoryLine
import com.example.network.MoodLine
import com.example.network.PingInfo
import com.example.network.TabletDoors
import com.example.network.TabletMoodLineClient
import com.example.network.TabletTurnContextClient
import com.example.network.TurnAction
import com.example.network.TurnContextFetcher
import java.io.IOException
import java.net.SocketTimeoutException
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

// Refactor piece 6: one before-reply call (GET /phone/v1/turn/context) when ping lists it,
// fallback to emotion/line + memory/context when ping is null or omits it, identical field mapping,
// and fail-safe reply continuation on error.
@RunWith(RobolectricTestRunner::class)
class TurnContextTest {
  private val serverUrl = "https://mcp.rivia.observer/rivia/v1/mcp"
  private val appToken = "test-app-token"

  private fun jsonResponse(chain: Interceptor.Chain, code: Int, body: String): Response =
    Response.Builder()
      .request(chain.request())
      .protocol(Protocol.HTTP_1_1)
      .code(code)
      .message(if (code == 200) "OK" else "ERR")
      .body(body.toResponseBody("application/json".toMediaType()))
      .build()

  private fun turnClientWith(handler: (Interceptor.Chain) -> Response): TabletTurnContextClient =
    TabletTurnContextClient(
      OkHttpClient.Builder()
        .addInterceptor(Interceptor { chain -> handler(chain) })
        .build()
    )

  private fun moodClientWith(handler: (Interceptor.Chain) -> Response): TabletMoodLineClient =
    TabletMoodLineClient(
      OkHttpClient.Builder()
        .addInterceptor(Interceptor { chain -> handler(chain) })
        .build()
    )

  @Test
  fun turnContext_isUsedWhenPingListsIt_andOldTwoAreSkipped() = runBlocking {
    val turnUrls = mutableListOf<String>()
    var oldMoodCalls = 0
    var oldMemoryCalls = 0

    val turnClient =
      turnClientWith { chain ->
        turnUrls.add(chain.request().url.toString())
        jsonResponse(
          chain,
          200,
          """
          {
            "ok": true,
            "line": "mood: joy, intensity 2 of 4",
            "shadow": false,
            "style": "playful, strength 2",
            "caution": "Double-check before acting.",
            "permissions": "You may speak up.",
            "read": "done",
            "waited_ms": 420,
            "memory": {"ok": true, "text": "About Jordan:\nLives in NY."}
          }
          """.trimIndent(),
        )
      }
    val moodClient =
      moodClientWith { chain ->
        oldMoodCalls++
        jsonResponse(chain, 200, """{"ok": true, "line": ""}""")
      }

    val pingWithTurnContext =
      PingInfo(
        server = "abc1234",
        startedAt = 1765000000000L,
        switches = emptyMap(),
        routes = setOf(TabletDoors.PING, TabletDoors.Turn.CONTEXT),
        lateCopyMin = 30,
      )

    var moodAfter: String? = "msg-42"
    var memAfter: String? = "msg-42"
    val fetcher =
      TurnContextFetcher(
        turnClient = turnClient,
        moodClient = moodClient,
        fetchMemoryLegacy = { _, _ ->
          oldMemoryCalls++
          "legacy memory"
        },
        moodLineEnabled = { true },
        loadPhoneSwitches = {},
        takeMoodAfter = { moodAfter.also { moodAfter = null } },
        takeMemoryAfter = { memAfter.also { memAfter = null } },
      )

    val result = fetcher.fetchForTurn(null, serverUrl, appToken, pingWithTurnContext, record = true)
    assertEquals(listOf("https://mcp.rivia.observer/phone/v1/turn/context?after=msg-42"), turnUrls)
    assertEquals(0, oldMoodCalls)
    assertEquals(0, oldMemoryCalls)
    assertNull(moodAfter)
    assertNull(memAfter)
    assertTrue(result.moodPart.contains("joy, intensity 2 of 4"))
    assertTrue(result.moodPart.contains("How to sound right now: playful, strength 2"))
    assertTrue(result.moodPart.contains("Double-check before acting."))
    assertTrue(result.moodPart.contains("What you may do on your own: You may speak up."))
    assertEquals("About Jordan:\nLives in NY.", result.memoryPart)
    assertEquals("${result.moodPart}\n\n${result.memoryPart}", result.combined)
  }

  @Test
  fun oldTwoCalls_areUsedWhenPingIsNullOrOmitsTurnContext() = runBlocking {
    var turnCalls = 0
    val oldMoodUrls = mutableListOf<String>()
    var oldMemoryCalls = 0

    val turnClient =
      turnClientWith { chain ->
        turnCalls++
        jsonResponse(chain, 200, """{"ok": true}""")
      }
    val moodClient =
      moodClientWith { chain ->
        oldMoodUrls.add(chain.request().url.toString())
        jsonResponse(
          chain,
          200,
          """{"ok": true, "line": "mood: calm, intensity 1 of 4", "shadow": false, "style": "crisp, strength 1", "caution": "", "permissions": "", "read": "done", "waited_ms": 150}""",
        )
      }

    var pendingId: String? = "msg-7"
    val fetcher =
      TurnContextFetcher(
        turnClient = turnClient,
        moodClient = moodClient,
        fetchMemoryLegacy = { _, _ ->
          oldMemoryCalls++
          "Earlier today: walked the dog."
        },
        moodLineEnabled = { true },
        loadPhoneSwitches = {},
        takeMoodAfter = { pendingId.also { pendingId = null } },
        takeMemoryAfter = { null },
      )

    // Ping is null -> falls back to the two old calls.
    val resNull = fetcher.fetchForTurn(null, serverUrl, appToken, ping = null, record = true)
    assertEquals(0, turnCalls)
    assertEquals(listOf("https://mcp.rivia.observer/phone/v1/emotion/line?after=msg-7"), oldMoodUrls)
    assertEquals(1, oldMemoryCalls)
    assertTrue(resNull.moodPart.contains("calm, intensity 1 of 4"))
    assertEquals("Earlier today: walked the dog.", resNull.memoryPart)

    // Ping present but without /phone/v1/turn/context -> still uses the two old calls.
    val oldTabletPing =
      PingInfo(
        server = "old1234",
        startedAt = 1765000000000L,
        switches = emptyMap(),
        routes = setOf(TabletDoors.PING, TabletDoors.Screens.EMOTION),
        lateCopyMin = 30,
      )
    val resOld = fetcher.fetchForTurn(null, serverUrl, appToken, ping = oldTabletPing, record = true)
    assertEquals(0, turnCalls)
    assertEquals(2, oldMoodUrls.size)
    assertEquals(2, oldMemoryCalls)
    assertEquals("Earlier today: walked the dog.", resOld.memoryPart)
  }

  @Test
  fun turnContext_mapsFieldsIdenticallyToOldTwo() = runBlocking {
    val moodPayload =
      """
      {
        "ok": true,
        "line": "mood: annoyance, intensity 2 of 4",
        "shadow": false,
        "style": "dry, strength 2",
        "caution": "Check dates carefully.",
        "permissions": "Check tablet health on your own.",
        "read": "done",
        "waited_ms": 1250
      }
      """.trimIndent()
    val memoryPayload =
      """
      {
        "ok": true,
        "text": "Keep this line\nI'm scared of bugs\nAnd this line"
      }
      """.trimIndent()
    val combinedJson =
      JSONObject(moodPayload).apply {
        put("memory", JSONObject(memoryPayload))
      }

    // Parse via combined client
    val combinedParsed = TabletTurnContextClient.parseResponse(combinedJson)
    // Parse via the two old helpers
    val oldMoodParsed = TabletMoodLineClient.parseOkJson(JSONObject(moodPayload))
    val oldMemoryParsed = MemoryLine.parseJson(JSONObject(memoryPayload))

    assertEquals(oldMoodParsed, combinedParsed.mood)
    assertEquals(oldMemoryParsed, combinedParsed.memoryText)
    assertEquals("Keep this line\nAnd this line", combinedParsed.memoryText)
    assertEquals("mood: annoyance, intensity 2 of 4", combinedParsed.mood.line)
    assertEquals(false, combinedParsed.mood.shadow)
    assertEquals("dry, strength 2", combinedParsed.mood.style)
    assertEquals("Check dates carefully.", combinedParsed.mood.caution)
    assertEquals("Check tablet health on your own.", combinedParsed.mood.permissions)
    assertEquals("done", combinedParsed.mood.read)
    assertEquals(1250, combinedParsed.mood.waitedMs)

    // Also verify end-to-end fetcher produces the exact same combined string on both paths.
    val turnClient = turnClientWith { chain -> jsonResponse(chain, 200, combinedJson.toString()) }
    val moodClient = moodClientWith { chain -> jsonResponse(chain, 200, moodPayload) }
    val fetcher =
      TurnContextFetcher(
        turnClient = turnClient,
        moodClient = moodClient,
        fetchMemoryLegacy = { _, _ -> oldMemoryParsed },
        moodLineEnabled = { true },
        loadPhoneSwitches = {},
        takeMoodAfter = { null },
        takeMemoryAfter = { null },
      )
    val pingCombined =
      PingInfo("sha", 1L, emptyMap(), setOf(TabletDoors.Turn.CONTEXT), 30)
    val viaCombined = fetcher.fetchForTurn(null, serverUrl, appToken, pingCombined, record = true)
    val viaLegacy = fetcher.fetchForTurn(null, serverUrl, appToken, null, record = true)
    assertEquals(viaLegacy, viaCombined)
  }

  @Test
  fun failedTurnContext_letsReplyGoAhead() = runBlocking {
    val pingCombined =
      PingInfo("sha", 1L, emptyMap(), setOf(TabletDoors.Turn.CONTEXT), 30)

    val failingClients =
      listOf(
        turnClientWith { chain -> jsonResponse(chain, 500, """{"ok": false, "code": "internal"}""") },
        turnClientWith { throw SocketTimeoutException("timed out") },
        turnClientWith { throw IOException("offline") },
        turnClientWith { chain -> jsonResponse(chain, 200, "not-json") },
      )

    for (client in failingClients) {
      val fetcher =
        TurnContextFetcher(
          turnClient = client,
          moodLineEnabled = { true },
          loadPhoneSwitches = {},
          takeMoodAfter = { null },
          takeMemoryAfter = { null },
        )
      val res = fetcher.fetchForTurn(null, serverUrl, appToken, pingCombined, record = true)
      assertEquals("", res.moodPart)
      assertEquals("", res.memoryPart)
      assertEquals("", res.combined)
    }

    // Partial failure: line half errored (read="error") while memory half succeeded.
    val partialClient =
      turnClientWith { chain ->
        jsonResponse(
          chain,
          200,
          """
          {
            "ok": true,
            "line": "",
            "shadow": false,
            "style": "",
            "caution": "",
            "permissions": "",
            "read": "error",
            "waited_ms": 0,
            "memory": {"ok": true, "text": "Maya is his sister."}
          }
          """.trimIndent(),
        )
      }
    val partialFetcher =
      TurnContextFetcher(
        turnClient = partialClient,
        moodLineEnabled = { true },
        loadPhoneSwitches = {},
        takeMoodAfter = { null },
        takeMemoryAfter = { null },
      )
    val partialRes = partialFetcher.fetchForTurn(null, serverUrl, appToken, pingCombined, record = true)
    assertEquals("", partialRes.moodPart)
    assertEquals("Maya is his sister.", partialRes.memoryPart)
    assertEquals("Maya is his sister.", partialRes.combined)
  }

  @Test
  fun memoryLine_keeps30sPendingIdReuseWindow() {
    MemoryLine.takeAfter(0L) // clear any prior state
    MemoryLine.expectAfter("mem-1", nowMs = 1_000L)
    assertEquals("mem-1", MemoryLine.takeAfter(nowMs = 31_000L))
    assertNull("used once", MemoryLine.takeAfter(nowMs = 31_001L))

    MemoryLine.expectAfter("mem-2", nowMs = 1_000L)
    assertNull("expired past 30 s", MemoryLine.takeAfter(nowMs = 31_001L))
  }

  @Test
  fun shouldUseCombined_checksTurnContextRoute() {
    assertFalse(TurnContextFetcher.shouldUseCombined(null))
    assertFalse(TurnContextFetcher.shouldUseCombined(PingInfo("a", 1L, emptyMap(), setOf(TabletDoors.PING), 30)))
    assertTrue(
      TurnContextFetcher.shouldUseCombined(
        PingInfo("a", 1L, emptyMap(), setOf(TabletDoors.PING, TabletDoors.Turn.CONTEXT), 30)
      )
    )
  }

  @Test
  fun turnContext_parsesActions_andFormatsZeroOneAndSixCappedAtFive() = runBlocking {
    val withActions =
      JSONObject(
        """
        {
          "ok": true,
          "line": "mood: calm, intensity 1 of 4",
          "shadow": false,
          "style": "",
          "caution": "",
          "permissions": "",
          "read": "done",
          "waited_ms": 100,
          "memory": {"ok": true, "text": ""},
          "actions": [
            {"summary": "Add dentist Tuesday", "state": "confirmed"},
            {"summary": "Delete old note", "state": "declined"},
            {"summary": "Move meeting", "state": "expired"},
            {"summary": "Send invite", "state": "failed"}
          ]
        }
        """.trimIndent()
      )
    val parsed = TabletTurnContextClient.parseResponse(withActions)
    assertEquals(
      listOf(
        TurnAction("Add dentist Tuesday", "confirmed"),
        TurnAction("Delete old note", "declined"),
        TurnAction("Move meeting", "expired"),
        TurnAction("Send invite", "failed"),
      ),
      parsed.actions,
    )
    assertEquals(
      "Since your last reply: he confirmed 'Add dentist Tuesday' (done); he declined 'Delete old note'; 'Move meeting' expired; 'Send invite' couldn't finish.",
      TabletTurnContextClient.formatActionsLine(parsed.actions),
    )

    // 0 actions -> empty actionsPart and combined unchanged.
    assertEquals("", TabletTurnContextClient.formatActionsLine(emptyList()))
    val zeroCombined = BeforeReplyResult(moodPart = "Mood line", memoryPart = "Mem line", actionsPart = "")
    assertEquals("Mood line\n\nMem line", zeroCombined.combined)

    // 1 action -> single line appended to combined.
    val oneLine = TabletTurnContextClient.formatActionsLine(listOf(TurnAction("Add event", "confirmed")))
    assertEquals("Since your last reply: he confirmed 'Add event' (done).", oneLine)
    val oneCombined = BeforeReplyResult(moodPart = "Mood line", memoryPart = "", actionsPart = oneLine)
    assertEquals("Mood line\n\nSince your last reply: he confirmed 'Add event' (done).", oneCombined.combined)

    // 6 actions -> capped at 5 in combined via TurnContextFetcher.
    val sixPayload =
      """
      {
        "ok": true,
        "line": "mood: calm, intensity 1 of 4",
        "shadow": false,
        "style": "",
        "caution": "",
        "permissions": "",
        "read": "done",
        "waited_ms": 80,
        "memory": {"ok": true, "text": "About user:\nPrefers mornings."},
        "actions": [
          {"summary": "Action 1", "state": "confirmed"},
          {"summary": "Action 2", "state": "declined"},
          {"summary": "Action 3", "state": "expired"},
          {"summary": "Action 4", "state": "failed"},
          {"summary": "Action 5", "state": "confirmed"},
          {"summary": "Action 6 should be omitted", "state": "confirmed"}
        ]
      }
      """.trimIndent()
    val turnClient = turnClientWith { chain -> jsonResponse(chain, 200, sixPayload) }
    val fetcher =
      TurnContextFetcher(
        turnClient = turnClient,
        moodLineEnabled = { true },
        loadPhoneSwitches = {},
        takeMoodAfter = { null },
        takeMemoryAfter = { null },
      )
    val pingCombined = PingInfo("sha", 1L, emptyMap(), setOf(TabletDoors.Turn.CONTEXT), 30)
    val fetched = fetcher.fetchForTurn(null, serverUrl, appToken, pingCombined, record = true)
    val expectedSixLine =
      "Since your last reply: he confirmed 'Action 1' (done); he declined 'Action 2'; 'Action 3' expired; 'Action 4' couldn't finish; he confirmed 'Action 5' (done)."
    assertEquals(expectedSixLine, fetched.actionsPart)
    assertFalse(fetched.combined.contains("Action 6"))
    assertTrue(fetched.combined.endsWith("\n\n$expectedSixLine"))
  }

  @Test
  fun formatActionsLine_capsEachSummaryAt120CharsWithEllipsis() {
    val long = "x".repeat(200)
    val line = TabletTurnContextClient.formatActionsLine(listOf(TurnAction(long, "declined")))
    assertEquals("Since your last reply: he declined '" + "x".repeat(119) + "…'.", line)
    val short = "y".repeat(120)
    val lineShort = TabletTurnContextClient.formatActionsLine(listOf(TurnAction(short, "expired")))
    assertEquals("Since your last reply: '" + short + "' expired.", lineShort)
  }
}
