package com.example

import android.content.Context
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import com.example.network.AppRememberResult
import com.example.network.AppsDisplayHelpers
import com.example.network.AppsResult
import com.example.network.DecideResult
import com.example.network.GooglePermissionRequest
import com.example.network.GoogleRiviaAuthHelper
import com.example.network.OutboxSendResult
import com.example.network.PendingAction
import com.example.network.PendingActionsResult
import com.example.network.TabletAppsClient
import java.io.IOException
import java.lang.reflect.Proxy
import java.net.SocketTimeoutException
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class TabletAppsTest {
  private val serverUrl = "https://mcp.rivia.observer/rivia/v1/mcp"
  private val appToken = "test-apps-token-1234"

  private fun jsonResponse(chain: Interceptor.Chain, code: Int, body: String): Response =
    Response.Builder()
      .request(chain.request())
      .protocol(Protocol.HTTP_1_1)
      .code(code)
      .message(if (code == 200) "OK" else "ERR")
      .body(body.toResponseBody("application/json".toMediaType()))
      .build()

  private fun clientWith(handler: (Interceptor.Chain) -> Response): TabletAppsClient =
    TabletAppsClient(
      OkHttpClient.Builder()
        .addInterceptor(Interceptor { chain -> handler(chain) })
        .build()
    )

  private fun readBody(chain: Interceptor.Chain): String {
    val buf = Buffer()
    chain.request().body?.writeTo(buf)
    return buf.readUtf8()
  }

  @Test
  fun parseApps_readsRealTabletPayloadShape() {
    // Shape matches tablet/core/rivia_apps.py screen_view() and tablet/tests/test_apps_plumbing.py.
    val sample =
      JSONObject(
        """
        {
          "ok": true,
          "apps": [
            {
              "name": "hello",
              "label": "Hello",
              "version": "0.1.0",
              "description": "Sample test app",
              "loaded": true,
              "error": null,
              "switch": {"id": "app.hello", "state": "on"},
              "remember": "details",
              "google": {
                "needs": ["https://www.googleapis.com/auth/calendar.events.owned"],
                "missing": ["https://www.googleapis.com/auth/calendar.events.owned"]
              },
              "tools": [
                {
                  "name": "hello_peek",
                  "kind": "reads",
                  "summary": "Check sample marks",
                  "mode": 1,
                  "budget_s": 5
                },
                {
                  "name": "hello_mark",
                  "kind": "acts",
                  "summary": "Add a sample mark",
                  "mode": 1,
                  "budget_s": 5
                }
              ]
            },
            {
              "name": "broken_demo",
              "label": "Broken Demo",
              "version": "0.1.0",
              "description": "Did not load",
              "loaded": false,
              "error": "ValueError: missing manifest key",
              "switch": {"id": "app.broken_demo", "state": "off"},
              "remember": "none",
              "google": {"needs": [], "missing": []},
              "tools": []
            }
          ],
          "pending_count": 1
        }
        """.trimIndent()
      )

    val snap = TabletAppsClient.parseApps(sample)
    assertEquals(1, snap.pendingCount)
    assertEquals(2, snap.apps.size)

    val hello = snap.apps[0]
    assertEquals("hello", hello.name)
    assertEquals("Hello", hello.label)
    assertEquals("0.1.0", hello.version)
    assertEquals("Sample test app", hello.description)
    assertTrue(hello.loaded)
    assertNull(hello.error)
    assertEquals("app.hello", hello.switch.id)
    assertEquals("on", hello.switch.state)
    assertTrue(hello.switch.isOn)
    assertEquals("details", hello.remember)
    assertEquals(listOf("https://www.googleapis.com/auth/calendar.events.owned"), hello.google.needs)
    assertEquals(listOf("https://www.googleapis.com/auth/calendar.events.owned"), hello.google.missing)
    assertEquals(2, hello.tools.size)
    assertEquals("hello_peek", hello.tools[0].name)
    assertEquals("reads", hello.tools[0].kind)
    assertEquals("Check sample marks", hello.tools[0].summary)
    assertEquals(1, hello.tools[0].mode)
    assertEquals(5, hello.tools[0].budgetS)
    assertEquals("acts", hello.tools[1].kind)

    val broken = snap.apps[1]
    assertFalse(broken.loaded)
    assertEquals("ValueError: missing manifest key", broken.error)
    assertFalse(broken.switch.isOn)
    assertTrue(broken.tools.isEmpty())
  }

  @Test
  fun parsePending_readsRealTabletPendingShape() {
    val sample =
      JSONObject(
        """
        {
          "ok": true,
          "pending": [
            {
              "id": "0123456789abcdef",
              "app": "hello",
              "label": "Hello",
              "tool": "hello_mark",
              "summary": "Add hello mark 'sample-note'",
              "created_at": 1765400000.0,
              "expires_at": 1765400600.0
            }
          ]
        }
        """.trimIndent()
      )
    val items = TabletAppsClient.parsePending(sample)
    assertEquals(1, items.size)
    val item = items[0]
    assertEquals("0123456789abcdef", item.id)
    assertEquals("hello", item.app)
    assertEquals("Hello", item.label)
    assertEquals("hello_mark", item.tool)
    assertEquals("Add hello mark 'sample-note'", item.summary)
    assertEquals(1765400000.0, item.createdAt, 0.001)
    assertEquals(1765400600.0, item.expiresAt, 0.001)
  }

  @Test
  fun bodyBuilders_andHttpRequests_sendExpectedJsonAndAuth() = runBlocking {
    val remBody = TabletAppsClient.rememberBody("calendar", "note")
    assertEquals("calendar", remBody.getString("app"))
    assertEquals("note", remBody.getString("remember"))

    val decBody = TabletAppsClient.decideBody("abcd1234", "confirm")
    assertEquals("abcd1234", decBody.getString("id"))
    assertEquals("confirm", decBody.getString("decision"))

    var capturedAuth: String? = null
    var capturedBody = ""
    val client =
      clientWith { chain ->
        capturedAuth = chain.request().header("Authorization")
        capturedBody = readBody(chain)
        when (chain.request().url.encodedPath) {
          "/phone/v1/settings/apps" ->
            jsonResponse(chain, 200, """{"ok": true, "app": "calendar", "remember": "note", "changes": []}""")
          "/phone/v1/settings/apps/confirm" ->
            jsonResponse(
              chain,
              200,
              """{"ok": true, "state": "confirmed", "result_summary": "Added sample event."}""",
            )
          else -> jsonResponse(chain, 404, "Not Found")
        }
      }

    val remRes = client.setRemember(serverUrl, "  $appToken\n", "calendar", "note")
    assertTrue(remRes is AppRememberResult.Success)
    assertEquals("Bearer $appToken", capturedAuth)
    assertEquals("note", JSONObject(capturedBody).getString("remember"))

    val decRes = client.decide(serverUrl, appToken, "abcd1234", "confirm")
    assertTrue(decRes is DecideResult.Success)
    decRes as DecideResult.Success
    assertEquals("confirmed", decRes.outcome.state)
    assertEquals("Added sample event.", decRes.outcome.resultSummary)
    assertEquals("confirm", JSONObject(capturedBody).getString("decision"))
  }

  @Test
  fun client_maps401_404_409_timeout_network_andRedactsToken() = runBlocking {
    // 401
    val c401 = clientWith { chain -> jsonResponse(chain, 401, """{"ok": false}""") }
    val r401 = c401.getApps(serverUrl, appToken) as AppsResult.Failure
    assertEquals("http_401", r401.errorCode)
    assertEquals("Signed out, sign in again", r401.message)

    // 404 route missing
    val c404Route = clientWith { chain -> jsonResponse(chain, 404, "Not Found") }
    val r404Route = c404Route.getPending(serverUrl, appToken) as PendingActionsResult.Failure
    assertEquals("http_404", r404Route.errorCode)
    assertEquals(TabletAppsClient.NOT_INSTALLED_MESSAGE, r404Route.message)

    // 404 not_found on decide
    val c404NotFound =
      clientWith { chain ->
        jsonResponse(chain, 404, """{"ok": false, "code": "not_found", "error": "no such pending action"}""")
      }
    val r404Dec = c404NotFound.decide(serverUrl, appToken, "missing", "confirm") as DecideResult.Failure
    assertEquals("not_found", r404Dec.errorCode)
    assertTrue(r404Dec.message.isNotBlank())
    assertFalse(r404Dec.message.contains("not_found"))

    // 409 already_decided & expired on decide
    val c409Already =
      clientWith { chain ->
        jsonResponse(chain, 409, """{"ok": false, "code": "already_decided", "error": "action already confirmed"}""")
      }
    val r409Already = c409Already.decide(serverUrl, appToken, "id1", "confirm") as DecideResult.Failure
    assertEquals("already_decided", r409Already.errorCode)
    assertEquals("That request was already decided.", r409Already.message)

    val c409Expired =
      clientWith { chain ->
        jsonResponse(chain, 409, """{"ok": false, "code": "expired", "error": "action has expired"}""")
      }
    val r409Expired = c409Expired.decide(serverUrl, appToken, "id2", "confirm") as DecideResult.Failure
    assertEquals("expired", r409Expired.errorCode)
    assertEquals("That request expired.", r409Expired.message)

    // Token redaction on error body
    val cLeak =
      clientWith { chain ->
        jsonResponse(chain, 500, """{"ok": false, "code": "internal", "error": "bad token $appToken"}""")
      }
    val rLeak = cLeak.getApps(serverUrl, appToken) as AppsResult.Failure
    assertFalse(rLeak.message.contains(appToken))
    assertTrue(rLeak.message.contains("[REDACTED]"))

    // Timeout and network error
    val cTimeout = clientWith { throw SocketTimeoutException("timed out") }
    val rTimeout = cTimeout.getApps(serverUrl, appToken) as AppsResult.Failure
    assertEquals("timeout", rTimeout.errorCode)
    assertEquals("Tablet didn't answer", rTimeout.message)

    val cDecTimeout = clientWith { throw SocketTimeoutException("timed out") }
    val rDecTimeout = cDecTimeout.decide(serverUrl, appToken, "id4", "confirm") as DecideResult.Failure
    assertEquals("timeout", rDecTimeout.errorCode)
    assertEquals("Didn't hear back. Check the Apps page", rDecTimeout.message)

    val cNet = clientWith { throw IOException("offline") }
    val rNet = cNet.decide(serverUrl, appToken, "id3", "decline") as DecideResult.Failure
    assertEquals("network_error", rNet.errorCode)
    assertEquals("Couldn't reach the tablet", rNet.message)
  }

  @Test
  fun decide_usesThirtySecondTimeouts_whileOtherCallsKeepTen() = runBlocking {
    var decideReadMs = -1
    var decideCallMs = -1L
    var otherReadMs = -1
    val client =
      clientWith { chain ->
        if (chain.request().url.encodedPath.endsWith("/apps/confirm")) {
          decideReadMs = chain.readTimeoutMillis()
          decideCallMs = chain.call().timeout().timeoutNanos() / 1_000_000L
          jsonResponse(chain, 200, """{"ok": true, "state": "done", "result_summary": "ok"}""")
        } else {
          otherReadMs = chain.readTimeoutMillis()
          jsonResponse(chain, 200, """{"ok": true, "apps": []}""")
        }
      }
    client.decide(serverUrl, appToken, "abcd1234", "confirm")
    client.getApps(serverUrl, appToken)
    assertEquals(30_000, decideReadMs)
    assertEquals(30_000L, decideCallMs)
    assertEquals(10_000, otherReadMs)
  }

  @Test
  fun googleAuthHelper_baseAndExtraScopes_deduplicated_andStoreRoundTripsAndSurvivesBrokenPref() {
    val baseReq = GoogleRiviaAuthHelper.buildAuthorizationRequest()
    val baseUris = baseReq.requestedScopes.map { it.scopeUri }
    assertEquals(GoogleRiviaAuthHelper.BASE_SCOPES, baseUris)
    assertTrue(baseReq.isOfflineAccessRequested)
    assertEquals(GoogleRiviaAuthHelper.WEB_CLIENT_ID, baseReq.serverClientId)

    val writeScope = "https://www.googleapis.com/auth/calendar.events.owned"
    val extraReq =
      GoogleRiviaAuthHelper.buildAuthorizationRequest(
        listOf(
          "  $writeScope  ",
          writeScope,
          "https://www.googleapis.com/auth/drive.file", // duplicate of base
          "   ",
        )
      )
    val extraUris = extraReq.requestedScopes.map { it.scopeUri }
    assertEquals(GoogleRiviaAuthHelper.BASE_SCOPES + writeScope, extraUris)
    assertTrue(extraReq.isOfflineAccessRequested)

    // SharedPreferences store round-trip
    val context = ApplicationProvider.getApplicationContext<Context>()
    val prefs = context.getSharedPreferences(GoogleRiviaAuthHelper.EXTRA_SCOPES_PREFS, Context.MODE_PRIVATE)
    prefs.edit().clear().commit()

    assertTrue(GoogleRiviaAuthHelper.loadRememberedExtraScopes(context).isEmpty())
    val saved =
      GoogleRiviaAuthHelper.rememberExtraScopes(
        context,
        listOf(writeScope, "https://www.googleapis.com/auth/drive.file", "  "),
      )
    assertEquals(setOf(writeScope), saved)
    assertEquals(setOf(writeScope), GoogleRiviaAuthHelper.loadRememberedExtraScopes(context))

    // Survives corrupt/wrong-type value in SharedPreferences
    prefs.edit().clear().putInt("scopes", 999).commit()
    assertTrue(GoogleRiviaAuthHelper.loadRememberedExtraScopes(context).isEmpty())
    val recovered = GoogleRiviaAuthHelper.rememberExtraScopes(context, listOf(writeScope))
    assertEquals(setOf(writeScope), recovered)

    // Survives a throwing SharedPreferences implementation
    val throwingPrefs =
      Proxy.newProxyInstance(
        SharedPreferences::class.java.classLoader,
        arrayOf(SharedPreferences::class.java),
      ) { _, _, _ -> throw RuntimeException("broken prefs") } as SharedPreferences
    assertTrue(GoogleRiviaAuthHelper.loadRememberedExtraScopes(throwingPrefs).isEmpty())
    assertTrue(GoogleRiviaAuthHelper.rememberExtraScopes(throwingPrefs, listOf(writeScope)).isEmpty())
  }

  @Test
  fun wordingAndLevelHelpers_formatModesScopesAndPermissionRequests() {
    assertEquals("Reads", AppsDisplayHelpers.toolKindLabel("reads"))
    assertEquals("Changes", AppsDisplayHelpers.toolKindLabel("acts"))

    assertEquals("Asks first", AppsDisplayHelpers.toolModeWords("acts", 1))
    assertEquals("Only when you ask", AppsDisplayHelpers.toolModeWords("reads", 1))
    assertEquals("Does it and tells you", AppsDisplayHelpers.toolModeWords("acts", 2))
    assertEquals("Does it and tells you", AppsDisplayHelpers.toolModeWords("reads", 2))
    assertEquals("Does it quietly", AppsDisplayHelpers.toolModeWords("acts", 3))
    assertEquals("Does it quietly", AppsDisplayHelpers.toolModeWords("reads", 3))

    assertEquals(
      "change your calendar",
      AppsDisplayHelpers.scopeToPlainWording("https://www.googleapis.com/auth/calendar.events.owned"),
    )
    assertEquals(
      "change your calendar",
      AppsDisplayHelpers.scopeToPlainWording("https://www.googleapis.com/auth/calendar.events"),
    )
    assertEquals(
      "use tasks",
      AppsDisplayHelpers.scopeToPlainWording("https://www.googleapis.com/auth/tasks"),
    )
    assertEquals(
      "change your calendar",
      AppsDisplayHelpers.scopesToPlainWording(
        listOf(
          "https://www.googleapis.com/auth/calendar.events.owned",
          "https://www.googleapis.com/auth/calendar.events",
        )
      ),
    )
    assertEquals(
      "change your calendar and use tasks",
      AppsDisplayHelpers.scopesToPlainWording(
        listOf(
          "https://www.googleapis.com/auth/calendar.events.owned",
          "https://www.googleapis.com/auth/tasks",
        )
      ),
    )

    assertTrue(AppsDisplayHelpers.rememberChoiceExplanation("none").isNotBlank())
    assertTrue(AppsDisplayHelpers.rememberChoiceExplanation("note").isNotBlank())
    assertTrue(AppsDisplayHelpers.rememberChoiceExplanation("details").isNotBlank())

    val permReq =
      AppsDisplayHelpers.parseGooglePermissionRequest(
        JSONObject(
          """{"ok": true, "status": "needs_google_permission", "app": "google_calendar", "scopes": ["https://www.googleapis.com/auth/calendar.events.owned"]}"""
        )
      )
    assertEquals("google_calendar", permReq?.app)
    assertEquals("Google Calendar", permReq?.label)
    assertEquals(listOf("https://www.googleapis.com/auth/calendar.events.owned"), permReq?.scopes)
    assertNull(AppsDisplayHelpers.parseGooglePermissionRequest(JSONObject("""{"ok": true, "status": "ok"}""")))
  }

  @Test
  fun pendingBarStateHelper_capsAtThreeWithOverflow_andComputesExpiryMinutes() {
    fun action(i: Int) =
      PendingAction(
        id = "id_$i",
        app = "calendar",
        label = "Calendar",
        tool = "calendar_add",
        summary = "Action $i",
        createdAt = 1000.0,
        expiresAt = 1600.0,
      )

    val empty = AppsDisplayHelpers.computePendingBarState(emptyList())
    assertTrue(empty.visible.isEmpty())
    assertEquals(0, empty.overflowCount)
    assertNull(empty.moreLabel)

    val three = AppsDisplayHelpers.computePendingBarState((1..3).map { action(it) })
    assertEquals(3, three.visible.size)
    assertEquals(0, three.overflowCount)
    assertNull(three.moreLabel)

    val five = AppsDisplayHelpers.computePendingBarState((1..5).map { action(it) })
    assertEquals(listOf("id_1", "id_2", "id_3"), five.visible.map { it.id })
    assertEquals(2, five.overflowCount)
    assertEquals("+2 more", five.moreLabel)

    // Expiry minutes (expiresAt is epoch seconds, nowMs is epoch ms)
    val nowMs = 1_000_000L // 1000.0 s
    assertEquals(10, AppsDisplayHelpers.pendingExpiryMinutes(1600.0, nowMs))
    assertEquals("expires in 10 min", AppsDisplayHelpers.pendingExpiryText(1600.0, nowMs))
    assertEquals(2, AppsDisplayHelpers.pendingExpiryMinutes(1061.0, nowMs))
    assertEquals("expires in 2 min", AppsDisplayHelpers.pendingExpiryText(1061.0, nowMs))
    assertEquals(1, AppsDisplayHelpers.pendingExpiryMinutes(1030.0, nowMs))
    assertEquals("expires in 1 min", AppsDisplayHelpers.pendingExpiryText(1030.0, nowMs))
    assertEquals(0, AppsDisplayHelpers.pendingExpiryMinutes(1000.0, nowMs))
    assertEquals("expiring now", AppsDisplayHelpers.pendingExpiryText(990.0, nowMs))
  }

  @Test
  fun decide_parsesNeedsGooglePermissionStatusAndScopes() = runBlocking {
    val client =
      clientWith { chain ->
        jsonResponse(
          chain,
          200,
          """{"ok": true, "state": "pending", "status": "needs_google_permission", "app": "google_calendar", "scopes": ["https://www.googleapis.com/auth/calendar.events.owned", "https://www.googleapis.com/auth/calendar.events.owned", ""]}""",
        )
      }
    val res = client.decide(serverUrl, appToken, "abcd1234", "confirm") as DecideResult.Success
    assertEquals("needs_google_permission", res.outcome.status)
    assertEquals(listOf("https://www.googleapis.com/auth/calendar.events.owned"), res.outcome.scopes)
  }

  @Test
  fun decide_withoutStatus_hasEmptyStatusAndScopes() = runBlocking {
    val client =
      clientWith { chain ->
        jsonResponse(chain, 200, """{"ok": true, "state": "confirmed", "result_summary": "Added."}""")
      }
    val res = client.decide(serverUrl, appToken, "abcd1234", "confirm") as DecideResult.Success
    assertEquals("", res.outcome.status)
    assertTrue(res.outcome.scopes.isEmpty())
  }

  @Test
  fun pendingExtraScopes_roundTripAndClear() {
    val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
    GoogleRiviaAuthHelper.clearPendingExtraScopes(ctx)
    assertTrue(GoogleRiviaAuthHelper.loadPendingExtraScopes(ctx).isEmpty())
    GoogleRiviaAuthHelper.savePendingExtraScopes(
      ctx,
      listOf(" https://www.googleapis.com/auth/calendar.events.owned ", "https://www.googleapis.com/auth/calendar.events.owned"),
    )
    assertEquals(
      listOf("https://www.googleapis.com/auth/calendar.events.owned"),
      GoogleRiviaAuthHelper.loadPendingExtraScopes(ctx),
    )
    GoogleRiviaAuthHelper.clearPendingExtraScopes(ctx)
    assertTrue(GoogleRiviaAuthHelper.loadPendingExtraScopes(ctx).isEmpty())
  }

  @Test
  fun lockedActingTool_andGmailReadOnlyWording_v97() {
    val sample =
      JSONObject(
        """
        {
          "ok": true,
          "apps": [
            {
              "name": "calendar",
              "label": "Calendar",
              "version": "1.1.0",
              "description": "Calendar",
              "loaded": true,
              "error": null,
              "switch": {"id": "app.calendar", "state": "on"},
              "remember": "details",
              "google": {"needs": [], "missing": []},
              "tools": [
                {"name": "calendar_list_events", "kind": "reads", "summary": "read calendar", "mode": 1, "locked": false, "budget_s": 15},
                {"name": "calendar_add_event", "kind": "acts", "summary": "add event", "mode": 0, "locked": true, "budget_s": 20},
                {"name": "calendar_change_event", "kind": "acts", "summary": "change event", "mode": 1, "locked": false, "budget_s": 20}
              ]
            }
          ],
          "pending_count": 0
        }
        """.trimIndent()
      )
    val tools = TabletAppsClient.parseApps(sample).apps.single().tools
    assertFalse(tools[0].locked)
    assertTrue(tools[1].locked)
    assertFalse(tools[2].locked)

    assertEquals("Locked until she levels up", AppsDisplayHelpers.toolModeWords("acts", 0, locked = true))
    assertEquals("Locked until she levels up", AppsDisplayHelpers.toolModeWords("acts", 1, locked = true))
    assertEquals("Asks first", AppsDisplayHelpers.toolModeWords("acts", 1, locked = false))
    assertEquals("Only when you ask", AppsDisplayHelpers.toolModeWords("reads", 1, locked = true))

    val gmailScope = "https://www.googleapis.com/auth/gmail.readonly"
    val gmailPrompt =
      AppsDisplayHelpers.googlePermissionPromptText(
        GooglePermissionRequest(app = "gmail", label = "Gmail", scopes = listOf(gmailScope))
      )
    assertEquals(
      "Rivia can read your email. She can never send, delete or change it.",
      gmailPrompt,
    )
    assertEquals(
      "Rivia can read your email. She can never send, delete or change it.",
      AppsDisplayHelpers.appCardGooglePermissionText("gmail", listOf(gmailScope)),
    )
    assertEquals(
      "Rivia can read your email. She can never send, delete or change it.",
      AppsDisplayHelpers.appCardGooglePermissionText("other", listOf(gmailScope)),
    )

    val calPrompt =
      AppsDisplayHelpers.googlePermissionPromptText(
        GooglePermissionRequest(
          app = "calendar",
          label = "Calendar",
          scopes = listOf("https://www.googleapis.com/auth/calendar.events.owned"),
        )
      )
    assertEquals("Calendar needs your OK to change your calendar", calPrompt)
    assertEquals(
      "Needs your OK to change your calendar",
      AppsDisplayHelpers.appCardGooglePermissionText(
        "calendar",
        listOf("https://www.googleapis.com/auth/calendar.events.owned"),
      ),
    )
  }

  @Test
  fun postTaint_usesThreeSecondTimeout_andFailsClosedOnError() = runBlocking {
    var capturedReadMs = -1
    var capturedCallMs = -1L
    var capturedBody = ""
    var capturedPath = ""
    val okClient =
      clientWith { chain ->
        capturedReadMs = chain.readTimeoutMillis()
        capturedCallMs = chain.call().timeout().timeoutNanos() / 1_000_000L
        capturedBody = readBody(chain)
        capturedPath = chain.request().url.encodedPath
        jsonResponse(chain, 200, """{"ok": true, "tainted": true, "source": "notification"}""")
      }
    assertTrue(okClient.postTaint(serverUrl, appToken, "notification"))
    assertEquals("/phone/v1/settings/apps/taint", capturedPath)
    assertEquals("notification", JSONObject(capturedBody).getString("source"))
    assertEquals(3_000, capturedReadMs)
    assertEquals(3_000L, capturedCallMs)

    val errClient = clientWith { chain -> jsonResponse(chain, 500, """{"ok": false}""") }
    assertFalse(errClient.postTaint(serverUrl, appToken, "notification"))

    val timeoutClient = clientWith { throw SocketTimeoutException("slow tablet") }
    assertFalse(timeoutClient.postTaint(serverUrl, appToken, "notification"))
  }

  @Test
  fun notificationsNoteBody_sanitizesLabels_andSendClassifiesStatus() = runBlocking {
    val body =
      TabletAppsClient.notificationsNoteBody(
        count = 250,
        appLabels =
          listOf(
            "Messages (Beta)",
            "Messages (Beta)",
            "AT&T",
            "!!!",
            "App Three",
            "App Four",
            "App Five",
            "App Six",
            "App Seven",
            "App Eight",
            "App Nine",
            "App Ten",
          ),
        atMs = 1_765_500_000_000L,
      )
    assertEquals(200, body.getInt("count"))
    assertEquals(1_765_500_000_000L, body.getLong("at"))
    val appsArr = body.getJSONArray("apps")
    assertEquals(8, appsArr.length())
    assertEquals("Messages Beta", appsArr.getString(0))
    assertEquals("AT&T", appsArr.getString(1))

    var capturedPath = ""
    val client =
      clientWith { chain ->
        capturedPath = chain.request().url.encodedPath
        jsonResponse(chain, 200, """{"ok": true, "tainted": true, "logged": true}""")
      }
    val res = client.sendNotificationsNoteJson(serverUrl, appToken, body.toString())
    assertTrue(res is OutboxSendResult.Ok)
    assertEquals("/phone/v1/turn/notifications_note", capturedPath)
  }
}
