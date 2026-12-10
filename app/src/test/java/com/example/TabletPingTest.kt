package com.example

import com.example.network.AppraisalResult
import com.example.network.PingInfo
import com.example.network.PingResult
import com.example.network.TabletAppraisalClient
import com.example.network.TabletDoors
import com.example.network.TabletPingClient
import com.example.ui.screens.AppraisalCardState
import java.io.IOException
import java.net.SocketTimeoutException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

// Refactor piece 5, pass 2: GET /phone/v1/ping parsing, 401/unreachable handling, and route-aware layer cards.
@RunWith(RobolectricTestRunner::class)
class TabletPingTest {
  private val serverUrl = "https://mcp.rivia.observer/rivia/v1/mcp"
  private val appToken = "test-app-token"

  private fun clientWithInterceptor(handler: (Interceptor.Chain) -> Response): TabletPingClient =
    TabletPingClient(
      OkHttpClient.Builder()
        .addInterceptor(Interceptor { chain -> handler(chain) })
        .build()
    )

  private fun jsonResponse(chain: Interceptor.Chain, code: Int, body: String): Response =
    Response.Builder()
      .request(chain.request())
      .protocol(Protocol.HTTP_1_1)
      .code(code)
      .message(if (code == 200) "OK" else "ERR")
      .body(body.toResponseBody("application/json".toMediaType()))
      .build()

  @Test
  fun buildUrl_usesPhoneDoorPing() {
    assertEquals(
      "https://mcp.rivia.observer/phone/v1/ping",
      TabletPingClient.buildUrl(serverUrl).getOrThrow(),
    )
    assertEquals(
      "https://mcp.rivia.observer/phone/v1/ping",
      TabletPingClient.buildUrl("https://mcp.rivia.observer/app/mcp").getOrThrow(),
    )
  }

  @Test
  fun parsePing_fullAnswer() {
    val json =
      JSONObject(
        """
        {
          "ok": true,
          "server": "a1b2c3d",
          "started_at": 1765000000000,
          "switches": {"l3": true, "l6.words": false, "l9": true},
          "routes": ["/phone/v1/ping", "/phone/v1/screens/trust", "/phone/v1/screens/appraisal", ""],
          "late_copy_min": 45,
          "tools_version": "a1b2c3d4e5f6",
          "tool_budgets": {"check_myself": 10, "my_tools": 5, "my_recent_tool_use": 5}
        }
        """.trimIndent()
      )
    val info = TabletPingClient.parsePing(json)
    assertNotNull(info)
    assertEquals("a1b2c3d4e5f6", info!!.toolsVersion)
    assertEquals(mapOf("check_myself" to 10, "my_tools" to 5, "my_recent_tool_use" to 5), info.toolBudgets)
    assertEquals(10, info.budgetSecondsFor("check_myself"))
    assertEquals(TabletPingClient.DEFAULT_TOOL_BUDGET_S, info.budgetSecondsFor("unknown_tool"))
    assertEquals("a1b2c3d", info.server)
    assertEquals(1765000000000L, info.startedAt)
    assertEquals(mapOf("l3" to true, "l6.words" to false, "l9" to true), info.switches)
    assertEquals(
      setOf(TabletDoors.PING, TabletDoors.Screens.TRUST, TabletDoors.Screens.APPRAISAL),
      info.routes,
    )
    assertEquals(45, info.lateCopyMin)
    assertTrue(info.hasRoute(TabletDoors.Screens.TRUST))
    assertFalse(info.hasRoute(TabletDoors.Screens.READING))
  }

  @Test
  fun parsePing_missingFields_usesSafeDefaults() {
    val minimal = TabletPingClient.parsePing(JSONObject("""{"ok": true}"""))
    assertNotNull(minimal)
    assertEquals("", minimal!!.server)
    assertEquals(0L, minimal.startedAt)
    assertEquals(emptyMap<String, Boolean>(), minimal.switches)
    assertEquals(emptySet<String>(), minimal.routes)
    assertEquals(TabletPingClient.DEFAULT_LATE_COPY_MIN, minimal.lateCopyMin)
    assertNull(minimal.toolsVersion)
    assertEquals(emptyMap<String, Int>(), minimal.toolBudgets)
    assertEquals(30, minimal.budgetSecondsFor("check_myself"))

    val withNulls =
      TabletPingClient.parsePing(
        JSONObject(
          """{"ok": true, "server": null, "started_at": null, "switches": null, "routes": null, "late_copy_min": null, "tools_version": null, "tool_budgets": null}"""
        )
      )
    assertNotNull(withNulls)
    assertEquals("", withNulls!!.server)
    assertEquals(0L, withNulls.startedAt)
    assertEquals(emptyMap<String, Boolean>(), withNulls.switches)
    assertEquals(emptySet<String>(), withNulls.routes)
    assertEquals(TabletPingClient.DEFAULT_LATE_COPY_MIN, withNulls.lateCopyMin)
    assertNull(withNulls.toolsVersion)
    assertEquals(emptyMap<String, Int>(), withNulls.toolBudgets)

    assertNull(TabletPingClient.parsePing(JSONObject("""{"ok": false}""")))
    assertNull(TabletPingClient.parsePing(JSONObject("""{}""")))
  }

  @Test
  fun ping_401_callsSignOutAndReturnsNull() = runBlocking {
    var requestedUrl = ""
    var authHeader = ""
    val client =
      clientWithInterceptor { chain ->
        requestedUrl = chain.request().url.toString()
        authHeader = chain.request().header("Authorization").orEmpty()
        jsonResponse(chain, 401, """{"ok": false, "error": "unauthorized"}""")
      }

    var signedOut = false
    assertEquals(PingResult.Unauthorized, client.pingWithStatus(serverUrl, appToken))
    val info = client.ping(serverUrl, appToken, onUnauthorized = { signedOut = true })
    assertNull(info)
    assertTrue(signedOut)
    assertEquals("https://mcp.rivia.observer/phone/v1/ping", requestedUrl)
    assertEquals("Bearer $appToken", authHeader)
  }

  @Test
  fun ping_unreachableOrError_returnsNullWithoutSignOut() = runBlocking {
    val networkClient = clientWithInterceptor { throw IOException("offline") }
    val timeoutClient = clientWithInterceptor { throw SocketTimeoutException("timed out") }
    val error500Client = clientWithInterceptor { chain -> jsonResponse(chain, 500, """{"ok": false}""") }
    val notFoundClient = clientWithInterceptor { chain -> jsonResponse(chain, 404, """not found""") }

    var signedOut = false
    for (c in listOf(networkClient, timeoutClient, error500Client, notFoundClient)) {
      assertEquals(PingResult.Unreachable, c.pingWithStatus(serverUrl, appToken))
      assertNull(c.ping(serverUrl, appToken, onUnauthorized = { signedOut = true }))
    }
    assertFalse(signedOut)
  }

  @Test
  fun card_skipsCallWhenPingOmitsRoute_andCallsWhenPingNullOrListsRoute() = runBlocking {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    var currentPing: PingInfo? =
      PingInfo(
        server = "abc1234",
        startedAt = 1765000000000L,
        switches = emptyMap(),
        routes = setOf("/phone/v1/ping", "/phone/v1/trust"),
        lateCopyMin = 30,
      )
    var fetchCalls = 0
    val card =
      AppraisalCardState(
        scope = scope,
        pingProvider = { currentPing },
        fetch = {
          fetchCalls++
          AppraisalResult.Failure(TabletAppraisalClient.NOT_INSTALLED_MESSAGE, "http_404")
        },
        onUnauthorized = {},
      )

    // Route not listed in ping -> shows existing "isn't installed" text without calling the route.
    card.load()
    assertEquals(0, fetchCalls)
    assertEquals(TabletAppraisalClient.NOT_INSTALLED_MESSAGE, card.message)

    // Ping is null -> falls back to calling the route (404/405 fallback).
    currentPing = null
    card.load()
    assertEquals(1, fetchCalls)
    assertEquals(TabletAppraisalClient.NOT_INSTALLED_MESSAGE, card.message)

    // Route IS listed in ping -> calls the route.
    currentPing =
      PingInfo(
        server = "abc1234",
        startedAt = 1765000000000L,
        switches = emptyMap(),
        routes = setOf(TabletDoors.PING, TabletDoors.Screens.APPRAISAL),
        lateCopyMin = 30,
      )
    card.load()
    assertEquals(2, fetchCalls)
  }

  @Test
  fun formatTabletLine_formatsReachableAndUnreachable() {
    assertEquals("Tablet: not reachable", TabletPingClient.formatTabletLine(null))
    val line =
      TabletPingClient.formatTabletLine(
        PingInfo(
          server = "abc1234",
          startedAt = 1765000000000L,
          switches = emptyMap(),
          routes = emptySet(),
          lateCopyMin = 30,
        )
      )
    assertTrue(line.startsWith("Tablet: abc1234 · up since "))
  }
}
