package com.example.network

import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

// Phone app v98: plain HTTP client for Rivia's per-plugin rules routes on the tablet.
// Uses the app token (never an MCP tool, never logs or leaks the token). No retries, 10 s timeouts.

data class PluginRuleCount(val plugin: String, val hard: Int, val soft: Int, val pending: Int)

data class PluginRule(
  val id: Int,
  val kind: String,
  val text: String,
  val check: JSONObject?,
  val source: String,
  val active: Boolean,
)

data class RuleSuggestion(
  val id: Int,
  val kind: String,
  val text: String,
  val check: JSONObject?,
  val why: String,
)

data class PluginRules(
  val plugin: String,
  val rules: List<PluginRule>,
  val suggestions: List<RuleSuggestion>,
)

sealed class RulesResult<out T> {
  data class Success<T>(val value: T) : RulesResult<T>()

  data class Failure(val message: String, val errorCode: String? = null) : RulesResult<Nothing>()
}

class TabletRulesClient(
  private val httpClient: OkHttpClient = defaultHttpClient(),
) {
  companion object {
    const val NOT_INSTALLED_MESSAGE = "Rules aren't installed on the tablet yet."
    const val NOT_INSTALLED_CODE = "not_installed"
    private const val WRONG_DOOR_FALLBACK = "This token isn't for the app door."
    private const val MAX_BODY_BYTES = 4096
    private val JSON_MEDIA_TYPE = "application/json".toMediaType()

    private fun defaultHttpClient(): OkHttpClient =
      OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .callTimeout(10, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .build()

    private fun str(o: JSONObject?, key: String): String =
      if (o == null || !o.has(key) || o.isNull(key)) "" else o.optString(key, "")

    private fun strings(arr: JSONArray?): List<String> = buildList {
      if (arr == null) return@buildList
      for (i in 0 until arr.length()) {
        if (!arr.isNull(i)) {
          val s = arr.optString(i, "").trim()
          if (s.isNotEmpty()) add(s)
        }
      }
    }

    private fun objects(arr: JSONArray?): List<JSONObject> = buildList {
      if (arr == null) return@buildList
      for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { add(it) }
    }

    fun parseOverview(obj: JSONObject): List<PluginRuleCount> =
      objects(obj.optJSONArray("plugins")).mapNotNull { item ->
        val plugin = str(item, "plugin").trim()
        if (plugin.isEmpty()) return@mapNotNull null
        PluginRuleCount(
          plugin = plugin,
          hard = item.optInt("hard", 0),
          soft = item.optInt("soft", 0),
          pending = item.optInt("pending", 0),
        )
      }

    fun parsePlugin(obj: JSONObject): PluginRules {
      val plugin = str(obj, "plugin").trim()
      val rules =
        objects(obj.optJSONArray("rules")).mapNotNull { item ->
          if (!item.has("id") || item.isNull("id")) return@mapNotNull null
          PluginRule(
            id = item.optInt("id", 0),
            kind = str(item, "kind").trim(),
            text = str(item, "text").trim(),
            check = item.optJSONObject("check"),
            source = str(item, "source").trim(),
            active = item.optBoolean("active", true),
          )
        }
      val suggestions =
        objects(obj.optJSONArray("suggestions")).mapNotNull { item ->
          if (!item.has("id") || item.isNull("id")) return@mapNotNull null
          RuleSuggestion(
            id = item.optInt("id", 0),
            kind = str(item, "kind").trim(),
            text = str(item, "text").trim(),
            check = item.optJSONObject("check"),
            why = str(item, "why").trim(),
          )
        }
      return PluginRules(
        plugin = plugin,
        rules = rules,
        suggestions = suggestions,
      )
    }

    fun checkInWords(check: JSONObject?): String {
      if (check == null) return ""
      return when (str(check, "type").trim()) {
        "forbid_tool" -> "Never use ${str(check, "tool").trim()}."
        "quiet_hours" -> {
          val tools = strings(check.optJSONArray("tools")).joinToString(", ")
          val start = str(check, "start").trim()
          val end = str(check, "end").trim()
          "Don't use $tools from $start to $end (New York time)."
        }
        "max_per_day" -> "Use ${str(check, "tool").trim()} at most ${check.optInt("n", 0)} times a day."
        "needs_confirm" -> "Ask before ${str(check, "tool").trim()} runs."
        "forbid_arg" -> {
          val tool = str(check, "tool").trim()
          val arg = str(check, "arg").trim()
          val equalsArr = check.optJSONArray("equals")
          val containsArr = check.optJSONArray("contains")
          when {
            equalsArr != null ->
              "Don't use $tool when $arg is ${strings(equalsArr).joinToString(" or ")}."
            containsArr != null ->
              "Don't use $tool when $arg contains ${strings(containsArr).joinToString(" or ")}."
            else -> "Checked by the tablet."
          }
        }
        "only_when_asked" -> "Use ${str(check, "tool").trim()} only when you ask for it."
        else -> "Checked by the tablet."
      }
    }
  }

  suspend fun getOverview(serverUrl: String, appToken: String): RulesResult<List<PluginRuleCount>> =
    withContext(Dispatchers.IO) {
      val cleanToken = TabletMcpClient.normalizeAppToken(appToken)
      if (cleanToken.isBlank()) return@withContext RulesResult.Failure("Sign in first")
      val url =
        TabletDoors.url(serverUrl, TabletDoors.Screens.PLUGIN_RULES).getOrElse { err ->
          return@withContext RulesResult.Failure(err.message ?: TabletDoors.URL_RULE)
        }
      val request =
        Request.Builder().url(url).header("Authorization", "Bearer $cleanToken").get().build()
      execute(request, cleanToken) { parseOverview(it) }
    }

  suspend fun getPlugin(serverUrl: String, appToken: String, plugin: String): RulesResult<PluginRules> =
    withContext(Dispatchers.IO) {
      val cleanToken = TabletMcpClient.normalizeAppToken(appToken)
      if (cleanToken.isBlank()) return@withContext RulesResult.Failure("Sign in first")
      val baseUrl =
        TabletDoors.url(serverUrl, TabletDoors.Screens.PLUGIN_RULES).getOrElse { err ->
          return@withContext RulesResult.Failure(err.message ?: TabletDoors.URL_RULE)
        }
      val httpUrl =
        baseUrl.toHttpUrl().newBuilder().addQueryParameter("plugin", plugin).build()
      val request =
        Request.Builder().url(httpUrl).header("Authorization", "Bearer $cleanToken").get().build()
      execute(request, cleanToken) { parsePlugin(it) }
    }

  suspend fun addSoft(serverUrl: String, appToken: String, plugin: String, text: String): RulesResult<Unit> =
    postSettings(
      serverUrl = serverUrl,
      appToken = appToken,
      path = TabletDoors.Settings.PLUGIN_RULES,
      body =
        JSONObject()
          .put("action", "add")
          .put("plugin", plugin)
          .put("kind", "soft")
          .put("text", text),
    )

  suspend fun addHard(
    serverUrl: String,
    appToken: String,
    plugin: String,
    text: String,
    check: JSONObject,
  ): RulesResult<Unit> =
    postSettings(
      serverUrl = serverUrl,
      appToken = appToken,
      path = TabletDoors.Settings.PLUGIN_RULES,
      body =
        JSONObject()
          .put("action", "add")
          .put("plugin", plugin)
          .put("kind", "hard")
          .put("text", text)
          .put("check", check),
    )

  suspend fun editText(
    serverUrl: String,
    appToken: String,
    plugin: String,
    id: Int,
    text: String,
  ): RulesResult<Unit> =
    postSettings(
      serverUrl = serverUrl,
      appToken = appToken,
      path = TabletDoors.Settings.PLUGIN_RULES,
      body =
        JSONObject()
          .put("action", "edit")
          .put("plugin", plugin)
          .put("id", id)
          .put("text", text),
    )

  suspend fun setActive(
    serverUrl: String,
    appToken: String,
    plugin: String,
    id: Int,
    on: Boolean,
  ): RulesResult<Unit> =
    postSettings(
      serverUrl = serverUrl,
      appToken = appToken,
      path = TabletDoors.Settings.PLUGIN_RULES,
      body =
        JSONObject()
          .put("action", if (on) "enable" else "disable")
          .put("plugin", plugin)
          .put("id", id),
    )

  suspend fun delete(
    serverUrl: String,
    appToken: String,
    plugin: String,
    id: Int,
  ): RulesResult<Unit> =
    postSettings(
      serverUrl = serverUrl,
      appToken = appToken,
      path = TabletDoors.Settings.PLUGIN_RULES,
      body =
        JSONObject()
          .put("action", "delete")
          .put("plugin", plugin)
          .put("id", id),
    )

  suspend fun decide(
    serverUrl: String,
    appToken: String,
    plugin: String,
    id: Int,
    accept: Boolean,
  ): RulesResult<Unit> =
    postSettings(
      serverUrl = serverUrl,
      appToken = appToken,
      path = TabletDoors.Settings.PLUGIN_RULES_SUGGESTION,
      body =
        JSONObject()
          .put("plugin", plugin)
          .put("id", id)
          .put("decision", if (accept) "accept" else "decline"),
    )

  private suspend fun postSettings(
    serverUrl: String,
    appToken: String,
    path: String,
    body: JSONObject,
  ): RulesResult<Unit> =
    withContext(Dispatchers.IO) {
      val cleanToken = TabletMcpClient.normalizeAppToken(appToken)
      if (cleanToken.isBlank()) return@withContext RulesResult.Failure("Sign in first")
      val url =
        TabletDoors.url(serverUrl, path).getOrElse { err ->
          return@withContext RulesResult.Failure(err.message ?: TabletDoors.URL_RULE)
        }
      val serialized = body.toString()
      val bytes = serialized.toByteArray(Charsets.UTF_8)
      if (bytes.size >= MAX_BODY_BYTES) {
        return@withContext RulesResult.Failure("That rule is too long to send.", "body_too_large")
      }
      val request =
        Request.Builder()
          .url(url)
          .header("Authorization", "Bearer $cleanToken")
          .post(bytes.toRequestBody(JSON_MEDIA_TYPE))
          .build()
      execute(request, cleanToken) { Unit }
    }

  private fun <T> execute(
    request: Request,
    cleanToken: String,
    mapper: (JSONObject) -> T,
  ): RulesResult<T> {
    return try {
      httpClient.newCall(request).execute().use { resp ->
        val parsed = parse(resp.body?.string().orEmpty())
        if (resp.code != 200) {
          val (msg, code) = failure(resp.code, parsed, cleanToken)
          return RulesResult.Failure(msg, code)
        }
        if (parsed == null || !parsed.optBoolean("ok", false)) {
          return RulesResult.Failure(NOT_INSTALLED_MESSAGE, NOT_INSTALLED_CODE)
        }
        RulesResult.Success(mapper(parsed))
      }
    } catch (_: SocketTimeoutException) {
      RulesResult.Failure("Tablet didn't answer", "timeout")
    } catch (_: InterruptedIOException) {
      RulesResult.Failure("Tablet didn't answer", "timeout")
    } catch (_: IOException) {
      RulesResult.Failure("Couldn't reach the tablet", "network_error")
    }
  }

  private fun failure(status: Int, parsed: JSONObject?, cleanToken: String): Pair<String, String> {
    if (status == 401) return "Signed out, sign in again" to "http_401"
    if (status == 405 || (status == 404 && str(parsed, "code").trim() != "unknown_plugin")) {
      return NOT_INSTALLED_MESSAGE to NOT_INSTALLED_CODE
    }
    if (parsed != null && parsed.opt("ok") == false && !parsed.isNull("error")) {
      val err = sanitize(parsed.optString("error", "").trim(), cleanToken)
      val code = str(parsed, "code").trim()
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
