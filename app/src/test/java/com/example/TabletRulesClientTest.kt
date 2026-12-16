package com.example

import com.example.network.RulesResult
import com.example.network.TabletRulesClient
import java.net.SocketTimeoutException
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class TabletRulesClientTest {
  private val serverUrl = "https://mcp.rivia.observer/rivia/v1/mcp"
  private val appToken = "test-rules-token-5678"

  private fun jsonResponse(chain: Interceptor.Chain, code: Int, body: String): Response =
    Response.Builder()
      .request(chain.request())
      .protocol(Protocol.HTTP_1_1)
      .code(code)
      .message(if (code == 200) "OK" else "ERR")
      .body(body.toResponseBody("application/json".toMediaType()))
      .build()

  private fun clientWith(handler: (Interceptor.Chain) -> Response): TabletRulesClient =
    TabletRulesClient(
      OkHttpClient.Builder()
        .addInterceptor(Interceptor { chain -> handler(chain) })
        .build()
    )

  private fun readBody(chain: Interceptor.Chain): String {
    val buf = Buffer()
    chain.request().body?.writeTo(buf)
    return buf.readUtf8()
  }

  private fun keysOf(obj: JSONObject): Set<String> {
    val out = mutableSetOf<String>()
    val iter = obj.keys()
    while (iter.hasNext()) out.add(iter.next())
    return out
  }

  @Test
  fun parseOverview_keepsTabletOrder() {
    val body =
      JSONObject(
        """
        {
          "ok": true,
          "plugins": [
            {"plugin": "rivia", "hard": 1, "soft": 2, "pending": 0},
            {"plugin": "gmail", "hard": 3, "soft": 1, "pending": 2}
          ]
        }
        """.trimIndent()
      )

    val list = TabletRulesClient.parseOverview(body)
    assertEquals(2, list.size)
    assertEquals("rivia", list[0].plugin)
    assertEquals(1, list[0].hard)
    assertEquals(2, list[0].soft)
    assertEquals(0, list[0].pending)
    assertEquals("gmail", list[1].plugin)
    assertEquals(3, list[1].hard)
    assertEquals(1, list[1].soft)
    assertEquals(2, list[1].pending)
  }

  @Test
  fun parsePlugin_readsHardSoftAndSuggestionAndIgnoresLog() {
    val body =
      JSONObject(
        """
        {
          "ok": true,
          "plugin": "gmail",
          "rules": [
            {
              "id": 10,
              "kind": "hard",
              "text": "Never delete mail",
              "check": {"type": "forbid_tool", "tool": "gmail_delete"},
              "source": "jordan",
              "active": true,
              "extra_ignored": 123
            },
            {
              "id": 11,
              "kind": "soft",
              "text": "Keep replies brief",
              "check": null,
              "source": "suggestion",
              "active": false
            }
          ],
          "suggestions": [
            {
              "id": 4,
              "kind": "hard",
              "text": "Ask before sending",
              "check": {"type": "needs_confirm", "tool": "gmail_send"},
              "why": "You paused before sending yesterday.",
              "created_at": 1765400000
            }
          ],
          "log": [{"event": "added", "id": 10}]
        }
        """.trimIndent()
      )

    val parsed = TabletRulesClient.parsePlugin(body)
    assertEquals("gmail", parsed.plugin)
    assertEquals(2, parsed.rules.size)
    assertEquals(1, parsed.suggestions.size)

    val hard = parsed.rules[0]
    assertEquals(10, hard.id)
    assertEquals("hard", hard.kind)
    assertEquals("Never delete mail", hard.text)
    assertEquals("forbid_tool", hard.check?.optString("type"))
    assertEquals("jordan", hard.source)
    assertTrue(hard.active)

    val soft = parsed.rules[1]
    assertEquals(11, soft.id)
    assertEquals("soft", soft.kind)
    assertEquals("Keep replies brief", soft.text)
    assertNull(soft.check)
    assertEquals("suggestion", soft.source)
    assertFalse(soft.active)

    val suggestion = parsed.suggestions[0]
    assertEquals(4, suggestion.id)
    assertEquals("hard", suggestion.kind)
    assertEquals("Ask before sending", suggestion.text)
    assertEquals("needs_confirm", suggestion.check?.optString("type"))
    assertEquals("You paused before sending yesterday.", suggestion.why)
  }

  @Test
  fun getPlugin_sendsPluginAsQueryParameter() = runBlocking {
    var capturedUrl = ""
    var capturedAuth: String? = null
    val client =
      clientWith { chain ->
        capturedUrl = chain.request().url.toString()
        capturedAuth = chain.request().header("Authorization")
        jsonResponse(chain, 200, """{"ok": true, "plugin": "gmail", "rules": [], "suggestions": []}""")
      }

    val res = client.getPlugin(serverUrl, "  $appToken\n", "gmail")
    assertTrue(res is RulesResult.Success)
    assertTrue(capturedUrl.endsWith("/phone/v1/screens/plugin_rules?plugin=gmail"))
    assertEquals("Bearer $appToken", capturedAuth)
  }

  @Test
  fun postRequests_sendExactJsonBodiesAndPaths() = runBlocking {
    val calls = mutableListOf<Pair<String, JSONObject>>()
    val client =
      clientWith { chain ->
        calls.add(chain.request().url.encodedPath to JSONObject(readBody(chain)))
        jsonResponse(chain, 200, """{"ok": true}""")
      }

    assertTrue(client.addSoft(serverUrl, appToken, "gmail", "Be concise") is RulesResult.Success)
    val check = JSONObject().put("type", "forbid_tool").put("tool", "gmail_delete")
    assertTrue(client.addHard(serverUrl, appToken, "gmail", "Never delete", check) is RulesResult.Success)
    assertTrue(client.setActive(serverUrl, appToken, "gmail", 7, false) is RulesResult.Success)
    assertTrue(client.delete(serverUrl, appToken, "gmail", 7) is RulesResult.Success)
    assertTrue(client.decide(serverUrl, appToken, "gmail", 3, true) is RulesResult.Success)

    assertEquals(5, calls.size)

    // addSoft
    assertEquals("/phone/v1/settings/plugin_rules", calls[0].first)
    assertEquals(setOf("action", "plugin", "kind", "text"), keysOf(calls[0].second))
    assertEquals("add", calls[0].second.getString("action"))
    assertEquals("gmail", calls[0].second.getString("plugin"))
    assertEquals("soft", calls[0].second.getString("kind"))
    assertEquals("Be concise", calls[0].second.getString("text"))

    // addHard
    assertEquals("/phone/v1/settings/plugin_rules", calls[1].first)
    assertEquals(setOf("action", "plugin", "kind", "text", "check"), keysOf(calls[1].second))
    assertEquals("add", calls[1].second.getString("action"))
    assertEquals("gmail", calls[1].second.getString("plugin"))
    assertEquals("hard", calls[1].second.getString("kind"))
    assertEquals("Never delete", calls[1].second.getString("text"))
    assertEquals("forbid_tool", calls[1].second.getJSONObject("check").getString("type"))
    assertEquals("gmail_delete", calls[1].second.getJSONObject("check").getString("tool"))

    // setActive(false)
    assertEquals("/phone/v1/settings/plugin_rules", calls[2].first)
    assertEquals(setOf("action", "plugin", "id"), keysOf(calls[2].second))
    assertEquals("disable", calls[2].second.getString("action"))
    assertEquals("gmail", calls[2].second.getString("plugin"))
    assertEquals(7, calls[2].second.getInt("id"))

    // delete
    assertEquals("/phone/v1/settings/plugin_rules", calls[3].first)
    assertEquals(setOf("action", "plugin", "id"), keysOf(calls[3].second))
    assertEquals("delete", calls[3].second.getString("action"))
    assertEquals("gmail", calls[3].second.getString("plugin"))
    assertEquals(7, calls[3].second.getInt("id"))

    // decide(true)
    assertEquals("/phone/v1/settings/plugin_rules/suggestion", calls[4].first)
    assertEquals(setOf("plugin", "id", "decision"), keysOf(calls[4].second))
    assertEquals("gmail", calls[4].second.getString("plugin"))
    assertEquals(3, calls[4].second.getInt("id"))
    assertEquals("accept", calls[4].second.getString("decision"))
  }

  @Test
  fun errorHandling_maps404Variants401AndTimeout() = runBlocking {
    // 404 {"error":"not_found"} -> not_installed
    val c404Missing = clientWith { chain -> jsonResponse(chain, 404, """{"error":"not_found"}""") }
    val r404Missing = c404Missing.getOverview(serverUrl, appToken) as RulesResult.Failure
    assertEquals(TabletRulesClient.NOT_INSTALLED_CODE, r404Missing.errorCode)
    assertEquals(TabletRulesClient.NOT_INSTALLED_MESSAGE, r404Missing.message)

    // 404 unknown_plugin -> tablet error and code
    val c404Unknown =
      clientWith { chain ->
        jsonResponse(chain, 404, """{"ok":false,"code":"unknown_plugin","error":"unknown plugin 'x'"}""")
      }
    val r404Unknown = c404Unknown.getPlugin(serverUrl, appToken, "x") as RulesResult.Failure
    assertEquals("unknown_plugin", r404Unknown.errorCode)
    assertEquals("unknown plugin 'x'", r404Unknown.message)

    // 401
    val c401 = clientWith { chain -> jsonResponse(chain, 401, """{"ok":false}""") }
    val r401 = c401.getOverview(serverUrl, appToken) as RulesResult.Failure
    assertEquals("http_401", r401.errorCode)
    assertEquals("Signed out, sign in again", r401.message)

    // timeout
    val cTimeout = clientWith { throw SocketTimeoutException("timed out") }
    val rTimeout = cTimeout.getOverview(serverUrl, appToken) as RulesResult.Failure
    assertEquals("timeout", rTimeout.errorCode)
    assertEquals("Tablet didn't answer", rTimeout.message)
  }

  @Test
  fun checkInWords_formatsAllSixCheckTypesAndFallbacks() {
    assertEquals("", TabletRulesClient.checkInWords(null))

    assertEquals(
      "Never use gmail_delete.",
      TabletRulesClient.checkInWords(JSONObject().put("type", "forbid_tool").put("tool", "gmail_delete")),
    )

    assertEquals(
      "Don't use gmail_send, calendar_add from 22:00 to 07:00 (New York time).",
      TabletRulesClient.checkInWords(
        JSONObject()
          .put("type", "quiet_hours")
          .put("tools", JSONArray(listOf("gmail_send", "calendar_add")))
          .put("start", "22:00")
          .put("end", "07:00")
      ),
    )

    assertEquals(
      "Use gmail_send at most 3 times a day.",
      TabletRulesClient.checkInWords(
        JSONObject().put("type", "max_per_day").put("tool", "gmail_send").put("n", 3)
      ),
    )

    assertEquals(
      "Ask before gmail_send runs.",
      TabletRulesClient.checkInWords(JSONObject().put("type", "needs_confirm").put("tool", "gmail_send")),
    )

    assertEquals(
      "Don't use gmail_send when to is boss@example.com or hr@example.com.",
      TabletRulesClient.checkInWords(
        JSONObject()
          .put("type", "forbid_arg")
          .put("tool", "gmail_send")
          .put("arg", "to")
          .put("equals", JSONArray(listOf("boss@example.com", "hr@example.com")))
      ),
    )

    assertEquals(
      "Don't use gmail_send when subject contains urgent or confidential.",
      TabletRulesClient.checkInWords(
        JSONObject()
          .put("type", "forbid_arg")
          .put("tool", "gmail_send")
          .put("arg", "subject")
          .put("contains", JSONArray(listOf("urgent", "confidential")))
      ),
    )

    assertEquals(
      "Use maps_search only when you ask for it.",
      TabletRulesClient.checkInWords(
        JSONObject().put("type", "only_when_asked").put("tool", "maps_search")
      ),
    )

    assertEquals(
      "Checked by the tablet.",
      TabletRulesClient.checkInWords(JSONObject().put("type", "future_check")),
    )
  }
}
