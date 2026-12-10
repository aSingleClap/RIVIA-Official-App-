package com.example

import com.example.model.EngineLayerConfig
import com.example.model.EngineProfileConfig
import com.example.model.RunSettings
import com.example.network.GeminiInteractionsClient
import com.example.network.LayerSwitches
import com.example.network.PingInfo
import com.example.network.TabletCallOutcome
import com.example.network.TabletPingClient
import com.example.network.TabletToolBudget
import com.example.network.TabletToolDef
import com.example.network.TabletToolsRefresher
import com.example.plugin.RiviaChannel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

// Refactor piece 9: ping tools_version & tool_budgets, refetch on version change, per-tool coroutine timeout
// budget at the call site, and removal of app_ / LayerSwitches.toolHidden filters for tablet tools.
@RunWith(RobolectricTestRunner::class)
class TabletToolsPiece9Test {
  private val schema = """{"type":"object","properties":{}}"""

  private fun tool(name: String, desc: String = "desc for $name"): TabletToolDef =
    TabletToolDef(name = name, description = desc, inputSchemaJson = schema)

  @Test
  fun ping_parsesToolsVersionAndToolBudgets_andHandlesMissingFields() {
    val parsed =
      TabletPingClient.parsePing(
        JSONObject(
          """
          {
            "ok": true,
            "server": "f2429de",
            "started_at": 1765000000000,
            "tools_version": "0123456789ab",
            "tool_budgets": {"check_myself": 10, "my_tools": 5, "my_recent_tool_use": 5, "bad_zero": 0, "bad_str": "nope"}
          }
          """.trimIndent()
        )
      )!!
    assertEquals("0123456789ab", parsed.toolsVersion)
    assertEquals(mapOf("check_myself" to 10, "my_tools" to 5, "my_recent_tool_use" to 5), parsed.toolBudgets)
    assertEquals(10, TabletToolBudget.budgetSecondsFor(parsed, "check_myself"))
    assertEquals(5, TabletToolBudget.budgetSecondsFor(parsed, "my_tools"))
    assertEquals(30, TabletToolBudget.budgetSecondsFor(parsed, "not_in_ping"))

    // Missing fields mean "unknown": no refetch logic and 30 s fallback.
    val missing = TabletPingClient.parsePing(JSONObject("""{"ok": true, "server": "old1234"}"""))!!
    assertNull(missing.toolsVersion)
    assertEquals(emptyMap<String, Int>(), missing.toolBudgets)
    assertEquals(30, TabletToolBudget.budgetSecondsFor(missing, "check_myself"))
    assertEquals(30, TabletToolBudget.budgetSecondsFor(null, "check_myself"))
    assertFalse(TabletToolBudget.shouldRefetchTools("v1", missing.toolsVersion))
  }

  @Test
  fun toolsVersionChange_triggersRefetch_andSameOrUnknownVersionDoesNot() = runBlocking {
    var fetchCount = 0
    val batches =
      ArrayDeque(
        listOf(
          listOf(tool("check_myself"), tool("my_tools")),
          listOf(tool("check_myself"), tool("my_tools"), tool("my_recent_tool_use")),
        )
      )
    val refresher =
      TabletToolsRefresher(
        fetchTools = {
          fetchCount++
          TabletCallOutcome.Success(value = batches.removeFirst(), latencyMs = 10L)
        }
      )

    // First load fetches with version "v1".
    val (o1, tools1) = refresher.ensureLoaded(pingVersion = "v1")
    assertTrue(o1 is TabletCallOutcome.Success)
    assertEquals(1, fetchCount)
    assertEquals(listOf("check_myself", "my_tools"), tools1.map { it.name })

    // Same version "v1" -> does NOT refetch.
    val (o2, tools2) = refresher.ensureLoaded(pingVersion = "v1")
    assertNull(o2)
    assertEquals(1, fetchCount)
    assertEquals(listOf("check_myself", "my_tools"), tools2.map { it.name })

    // Unknown (null) ping version -> does NOT refetch.
    val (oUnknown, toolsUnknown) = refresher.ensureLoaded(pingVersion = null)
    assertNull(oUnknown)
    assertEquals(1, fetchCount)
    assertEquals(listOf("check_myself", "my_tools"), toolsUnknown.map { it.name })

    // Version changes to "v2" -> triggers refetch and sees the new tool!
    val (o3, tools3) = refresher.ensureLoaded(pingVersion = "v2")
    assertTrue(o3 is TabletCallOutcome.Success)
    assertEquals(2, fetchCount)
    assertEquals(listOf("check_myself", "my_tools", "my_recent_tool_use"), tools3.map { it.name })

    // Same version "v2" again -> does NOT refetch.
    val (o4, _) = refresher.ensureLoaded(pingVersion = "v2")
    assertNull(o4)
    assertEquals(2, fetchCount)
  }

  @Test
  fun budgetTimeout_returnsExactTimeoutJsonForGemini() = runBlocking {
    val ping =
      PingInfo(
        server = "f2429de",
        startedAt = 1L,
        switches = emptyMap(),
        routes = emptySet(),
        lateCopyMin = 30,
        toolsVersion = "abc",
        toolBudgets = mapOf("check_myself" to 10, "my_tools" to 5),
      )

    // Timeout with known budget (10 s reported in error text; fast 40 ms override for unit test).
    val timedOut =
      TabletToolBudget.callWithBudget(
        toolName = "check_myself",
        ping = ping,
        timeoutMsOverride = 40L,
      ) {
        delay(2_000L)
        TabletCallOutcome.Success(JSONObject().put("ok", true), latencyMs = 2_000L)
      }
    assertTrue(timedOut.timedOut)
    assertEquals(10, timedOut.budgetSeconds)
    assertTrue(timedOut.outcome is TabletCallOutcome.Failure)
    assertEquals("timeout", (timedOut.outcome as TabletCallOutcome.Failure).errorCode)

    val parsed = JSONObject(timedOut.geminiResultJson)
    assertEquals(false, parsed.getBoolean("ok"))
    assertEquals("timeout", parsed.getString("code"))
    assertEquals("check_myself didn't answer within 10 s", parsed.getString("error"))

    // Timeout with unknown tool / missing ping uses 30 s fallback in the message.
    val fallbackTimedOut =
      TabletToolBudget.callWithBudget(
        toolName = "slow_tool",
        ping = null,
        timeoutMsOverride = 40L,
      ) {
        delay(2_000L)
        TabletCallOutcome.Success(JSONObject().put("ok", true), latencyMs = 2_000L)
      }
    assertTrue(fallbackTimedOut.timedOut)
    assertEquals(30, fallbackTimedOut.budgetSeconds)
    val fallbackJson = JSONObject(fallbackTimedOut.geminiResultJson)
    assertEquals(false, fallbackJson.getBoolean("ok"))
    assertEquals("timeout", fallbackJson.getString("code"))
    assertEquals("slow_tool didn't answer within 30 s", fallbackJson.getString("error"))

    // Fast call succeeds normally.
    val ok =
      TabletToolBudget.callWithBudget(
        toolName = "my_tools",
        ping = ping,
        timeoutMsOverride = 1_000L,
      ) {
        TabletCallOutcome.Success(JSONObject().put("ok", true).put("count", 3), latencyMs = 15L)
      }
    assertFalse(ok.timedOut)
    assertEquals(5, ok.budgetSeconds)
    assertEquals(3, JSONObject(ok.geminiResultJson).getInt("count"))
  }

  @Test
  fun appPrefixAndToolHiddenFilters_areGoneForTabletTools() {
    val tools =
      listOf(
        tool("check_myself"),
        tool("my_tools"),
        tool("my_recent_tool_use"),
        tool("health_status"),
        tool("app_custom_example"),
      )

    // LayerSwitches.toolHidden hides nothing for tablet tools.
    for (t in tools) {
      assertFalse("toolHidden must not hide ${t.name}", LayerSwitches.toolHidden(t.name))
    }

    // TabletToolsRefresher.filterUsable keeps all tools with description and schema.
    assertEquals(tools.map { it.name }, TabletToolsRefresher.filterUsable(tools).map { it.name })

    val client = GeminiInteractionsClient()
    val input = client.buildSingleTurnInput("How are you doing?")

    // Labs request body includes all tablet tools without app_ or toolHidden filtering.
    val labBody =
      client.buildRequestBodyJson(
        settings = RunSettings(tabletToolsEnabled = true),
        channel = RiviaChannel.TYPED_CHAT,
        inputSteps = input,
        previousInteractionId = null,
        stream = true,
        tabletToolDefs = tools,
        includeToolsOnTurn = true,
      )
    val labToolNames = buildList {
      val arr = labBody.getJSONArray("tools")
      for (i in 0 until arr.length()) add(arr.getJSONObject(i).getString("name"))
    }
    assertEquals(tools.map { it.name }, labToolNames)

    // Rivia request body includes all tablet tools without app_ or toolHidden filtering.
    val engine =
      EngineLayerConfig(
        default_profile = "live",
        profiles = mapOf("live" to EngineProfileConfig(model = "gemini-3.8-flash", thinking_level = "low")),
      )
    val riviaBody =
      client.buildRiviaRequestBodyJson(
        engine = engine,
        profileName = "live",
        assembledSystemInstruction = "You are Rivia.",
        inputSteps = input,
        previousInteractionId = null,
        stream = true,
        tabletToolDefs = tools,
        includeToolsOnTurn = true,
      )
    val riviaToolNames = buildList {
      val arr = riviaBody.getJSONArray("tools")
      for (i in 0 until arr.length()) add(arr.getJSONObject(i).getString("name"))
    }
    assertEquals(tools.map { it.name }, riviaToolNames)
  }
}
