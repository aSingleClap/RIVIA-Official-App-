package com.example.network

import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.ceil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

// Phone app v93: plain HTTP client for Rivia's plug-and-play Apps routes on the tablet.
// Uses the app token (never an MCP tool, never logs or leaks the token). No retries, 10 s timeouts (30 s for the confirm POST).

data class AppSwitch(
  val id: String,
  val state: String,
) {
  val isOn: Boolean
    get() = state == "on" || state == "waiting" || state == "always_on"
}

data class AppGoogle(
  val needs: List<String>,
  val missing: List<String>,
)

data class AppTool(
  val name: String,
  val kind: String,
  val summary: String,
  val mode: Int,
  val budgetS: Int,
  val locked: Boolean = false,
)

data class AppInfo(
  val name: String,
  val label: String,
  val version: String,
  val description: String,
  val loaded: Boolean,
  val error: String?,
  val switch: AppSwitch,
  val remember: String,
  val google: AppGoogle,
  val tools: List<AppTool>,
)

data class AppsSnapshot(
  val apps: List<AppInfo>,
  val pendingCount: Int,
)

data class PendingAction(
  val id: String,
  val app: String,
  val label: String,
  val tool: String,
  val summary: String,
  val createdAt: Double,
  val expiresAt: Double,
)

data class DecideOutcome(
  val state: String,
  val resultSummary: String,
  val status: String = "",
  val scopes: List<String> = emptyList(),
)

data class GooglePermissionRequest(
  val app: String,
  val label: String,
  val scopes: List<String>,
)

sealed class AppsResult {
  data class Success(val snapshot: AppsSnapshot) : AppsResult()

  data class Failure(val message: String, val errorCode: String? = null) : AppsResult()
}

sealed class PendingActionsResult {
  data class Success(val pending: List<PendingAction>) : PendingActionsResult()

  data class Failure(val message: String, val errorCode: String? = null) : PendingActionsResult()
}

sealed class AppRememberResult {
  data class Success(val app: String, val remember: String) : AppRememberResult()

  data class Failure(val message: String, val errorCode: String? = null) : AppRememberResult()
}

sealed class DecideResult {
  data class Success(val outcome: DecideOutcome) : DecideResult()

  data class Failure(val message: String, val errorCode: String? = null) : DecideResult()
}

data class PendingBarState(
  val visible: List<PendingAction>,
  val overflowCount: Int,
) {
  val moreLabel: String?
    get() = if (overflowCount > 0) "+$overflowCount more" else null
}

object AppsDisplayHelpers {
  const val MAX_CHAT_PENDING_CARDS = 3
  const val LOCKED_TOOL_WORDING = "Locked until she levels up"
  const val GMAIL_READ_ONLY_WORDING =
    "Rivia can read your email. She can never send, delete or change it."

  fun toolKindLabel(kind: String): String =
    when (kind.trim().lowercase(Locale.US)) {
      "acts" -> "Changes"
      "reads" -> "Reads"
      else -> kind.trim().replaceFirstChar { it.uppercase(Locale.US) }.ifBlank { "Reads" }
    }

  fun toolModeWords(kind: String, mode: Int, locked: Boolean = false): String =
    if (locked && kind.trim().lowercase(Locale.US) == "acts") {
      LOCKED_TOOL_WORDING
    } else {
      when (mode) {
        2 -> "Does it and tells you"
        3 -> "Does it quietly"
        else -> if (kind.trim().lowercase(Locale.US) == "acts") "Asks first" else "Only when you ask"
      }
    }

  fun rememberChoiceLabel(remember: String): String =
    when (remember.trim().lowercase(Locale.US)) {
      "note" -> "Note only"
      "details" -> "Details"
      else -> "Nothing"
    }

  fun rememberChoiceExplanation(remember: String): String =
    when (remember.trim().lowercase(Locale.US)) {
      "note" -> "Saves a short note that she used this app, without the details."
      "details" -> "Saves what she checked or changed in her day log."
      else -> "Doesn't save anything from this app in her day log."
    }

  fun scopeToPlainWording(scope: String): String {
    val clean = scope.trim().trimEnd('/')
    val last = clean.substringAfterLast('/').ifBlank { clean }
    return when (last.lowercase(Locale.US)) {
      "calendar.events.owned", "calendar.events" -> "change your calendar"
      "calendar.events.readonly" -> "read your calendar"
      "gmail.readonly" -> "read your email"
      else -> if (last.isBlank()) "use Google" else "use $last"
    }
  }

  fun isGmailAppOrScope(appName: String, scopes: Collection<String>): Boolean {
    if (appName.trim().equals("gmail", ignoreCase = true)) return true
    if (scopes.isEmpty()) return false
    return scopes.all { scope ->
      scope.trim().trimEnd('/').substringAfterLast('/').equals("gmail.readonly", ignoreCase = true)
    }
  }

  fun googlePermissionPromptText(request: GooglePermissionRequest): String =
    if (isGmailAppOrScope(request.app, request.scopes)) {
      GMAIL_READ_ONLY_WORDING
    } else {
      "${request.label} needs your OK to ${scopesToPlainWording(request.scopes)}"
    }

  fun appCardGooglePermissionText(appName: String, missingScopes: Collection<String>): String =
    if (isGmailAppOrScope(appName, missingScopes)) {
      GMAIL_READ_ONLY_WORDING
    } else {
      "Needs your OK to ${scopesToPlainWording(missingScopes)}"
    }

  fun scopesToPlainWording(scopes: Collection<String>): String {
    val parts =
      scopes
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .map { scopeToPlainWording(it) }
        .distinct()
    return when (parts.size) {
      0 -> "use Google"
      1 -> parts[0]
      2 -> "${parts[0]} and ${parts[1]}"
      else -> parts.dropLast(1).joinToString(", ") + ", and " + parts.last()
    }
  }

  fun computePendingBarState(
    actions: List<PendingAction>,
    maxVisible: Int = MAX_CHAT_PENDING_CARDS,
  ): PendingBarState {
    val cap = maxVisible.coerceAtLeast(0)
    val visible = actions.take(cap)
    val overflow = (actions.size - visible.size).coerceAtLeast(0)
    return PendingBarState(visible = visible, overflowCount = overflow)
  }

  /** Minutes left until [expiresAtSeconds] (epoch seconds), rounded up; 0 once expired. */
  fun pendingExpiryMinutes(expiresAtSeconds: Double, nowMs: Long): Int {
    val remainingSeconds = expiresAtSeconds - (nowMs / 1000.0)
    if (remainingSeconds <= 0.0) return 0
    return ceil(remainingSeconds / 60.0).toInt().coerceAtLeast(1)
  }

  fun pendingExpiryText(expiresAtSeconds: Double, nowMs: Long): String {
    val mins = pendingExpiryMinutes(expiresAtSeconds, nowMs)
    return if (mins <= 0) "expiring now" else "expires in $mins min"
  }

  fun parseGooglePermissionRequest(
    json: JSONObject,
    knownLabelLookup: (String) -> String? = { null },
  ): GooglePermissionRequest? {
    if (json.optString("status", "").trim() != "needs_google_permission") return null
    val app = if (json.isNull("app")) "" else json.optString("app", "").trim()
    val scopesArr = json.optJSONArray("scopes")
    val scopes = buildList {
      if (scopesArr != null) {
        for (i in 0 until scopesArr.length()) {
          val s = if (scopesArr.isNull(i)) "" else scopesArr.optString(i, "").trim()
          if (s.isNotEmpty() && s !in this) add(s)
        }
      }
    }
    if (scopes.isEmpty()) return null
    val explicitLabel = if (json.isNull("label")) "" else json.optString("label", "").trim()
    val label =
      explicitLabel.ifBlank {
        knownLabelLookup(app)?.takeIf { it.isNotBlank() }
          ?: app
            .replace('_', ' ')
            .split(' ')
            .filter { it.isNotBlank() }
            .joinToString(" ") { w -> w.replaceFirstChar { it.uppercase(Locale.US) } }
            .ifBlank { "This app" }
      }
    return GooglePermissionRequest(app = app, label = label, scopes = scopes)
  }
}

class TabletAppsClient(
  private val httpClient: OkHttpClient = defaultHttpClient(),
) {
  companion object {
    const val NOT_INSTALLED_MESSAGE = "Apps aren't installed on the tablet yet."
    // A confirmed calendar change runs two Google calls on the tablet, so the confirm POST gets 30 s.
    const val CONFIRM_TIMEOUT_SECONDS = 30L
    const val CONFIRM_TIMEOUT_MESSAGE = "Didn't hear back. Check the Apps page"
    // Taint call before reading notifications waits at most 3 s (fail closed if tablet is unreachable).
    const val TAINT_TIMEOUT_SECONDS = 3L
    const val NOTIF_MAX_COUNT = 200
    const val NOTIF_MAX_APPS = 8
    const val NOTIF_MAX_APP_LABEL_CHARS = 40
    private val NOTIF_ALLOWED_LABEL_CHARS = Regex("""[^A-Za-z0-9 .&'-]""")
    private val MULTISPACE_RE = Regex("""\s+""")
    private const val WRONG_DOOR_FALLBACK = "This token isn't for the app door."
    private val JSON_MEDIA_TYPE = "application/json".toMediaType()

    private fun defaultHttpClient(): OkHttpClient =
      OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .callTimeout(10, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .build()

    fun buildAppsUrl(rawServerUrl: String): Result<String> =
      TabletDoors.url(rawServerUrl, TabletDoors.Screens.APPS)

    fun buildPendingUrl(rawServerUrl: String): Result<String> =
      TabletDoors.url(rawServerUrl, TabletDoors.Screens.APPS_PENDING)

    fun buildSettingsUrl(rawServerUrl: String): Result<String> =
      TabletDoors.url(rawServerUrl, TabletDoors.Settings.APPS)

    fun buildConfirmUrl(rawServerUrl: String): Result<String> =
      TabletDoors.url(rawServerUrl, TabletDoors.Settings.APPS_CONFIRM)

    fun buildTaintUrl(rawServerUrl: String): Result<String> =
      TabletDoors.url(rawServerUrl, TabletDoors.Settings.APPS_TAINT)

    fun buildNotificationsNoteUrl(rawServerUrl: String): Result<String> =
      TabletDoors.url(rawServerUrl, TabletDoors.Turn.NOTIFICATIONS_NOTE)

    fun rememberBody(app: String, remember: String): JSONObject =
      JSONObject().put("app", app).put("remember", remember)

    fun decideBody(id: String, decision: String): JSONObject =
      JSONObject().put("id", id).put("decision", decision)

    fun taintBody(source: String = "notification"): JSONObject =
      JSONObject().put("source", source)

    /**
     * Cleans app labels for the tablet's notifications_note route: only [A-Za-z0-9 .&'-], 1..40
     * chars, deduplicated, at most 8 labels. Never includes notification text or sender names.
     */
    fun sanitizeNotificationAppLabels(rawLabels: Collection<String>): List<String> {
      val out = LinkedHashSet<String>()
      for (raw in rawLabels) {
        if (out.size >= NOTIF_MAX_APPS) break
        val stripped = NOTIF_ALLOWED_LABEL_CHARS.replace(raw, " ")
        val collapsed = MULTISPACE_RE.replace(stripped, " ").trim().take(NOTIF_MAX_APP_LABEL_CHARS).trim()
        if (collapsed.isNotEmpty()) {
          out.add(collapsed)
        }
      }
      return out.toList()
    }

    fun notificationsNoteBody(
      count: Int,
      appLabels: Collection<String>,
      atMs: Long,
    ): JSONObject {
      val appsArr = JSONArray()
      sanitizeNotificationAppLabels(appLabels).forEach { appsArr.put(it) }
      return JSONObject()
        .put("count", count.coerceIn(0, NOTIF_MAX_COUNT))
        .put("apps", appsArr)
        .put("at", atMs.coerceAtLeast(0L))
    }

    private fun str(o: JSONObject?, key: String): String =
      if (o == null || !o.has(key) || o.isNull(key)) "" else o.optString(key, "")

    private fun num(o: JSONObject?, key: String): Double {
      if (o == null || !o.has(key) || o.isNull(key)) return 0.0
      val v = o.optDouble(key, 0.0)
      return if (v.isNaN()) 0.0 else v
    }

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

    /** Parses the tablet's screens/apps JSON payload. Unknown fields are ignored. */
    fun parseApps(obj: JSONObject): AppsSnapshot {
      val apps =
        objects(obj.optJSONArray("apps")).mapNotNull { a ->
          val name = str(a, "name").trim()
          if (name.isEmpty()) return@mapNotNull null
          val sw = a.optJSONObject("switch")
          val g = a.optJSONObject("google")
          val tools =
            objects(a.optJSONArray("tools")).mapNotNull { t ->
              val tname = str(t, "name").trim()
              if (tname.isEmpty()) null
              else
                AppTool(
                  name = tname,
                  kind = str(t, "kind").trim().ifBlank { "reads" },
                  summary = str(t, "summary").trim(),
                  mode = t.optInt("mode", 1),
                  budgetS = t.optInt("budget_s", 0),
                  locked = t.optBoolean("locked", false),
                )
            }
          AppInfo(
            name = name,
            label = str(a, "label").trim().ifBlank { name },
            version = str(a, "version").trim(),
            description = str(a, "description").trim(),
            loaded = a.optBoolean("loaded", false),
            error = str(a, "error").trim().ifBlank { null },
            switch =
              AppSwitch(
                id = str(sw, "id").trim().ifBlank { "app.$name" },
                state = str(sw, "state").trim().ifBlank { "off" },
              ),
            remember = str(a, "remember").trim().ifBlank { "none" },
            google =
              AppGoogle(
                needs = strings(g?.optJSONArray("needs")),
                missing = strings(g?.optJSONArray("missing")),
              ),
            tools = tools,
          )
        }
      return AppsSnapshot(
        apps = apps,
        pendingCount = obj.optInt("pending_count", 0),
      )
    }

    /** Parses the tablet's screens/apps/pending JSON payload. */
    fun parsePending(obj: JSONObject): List<PendingAction> =
      objects(obj.optJSONArray("pending")).mapNotNull { p ->
        val id = str(p, "id").trim()
        if (id.isEmpty()) return@mapNotNull null
        val app = str(p, "app").trim()
        PendingAction(
          id = id,
          app = app,
          label = str(p, "label").trim().ifBlank { app },
          tool = str(p, "tool").trim(),
          summary = str(p, "summary").trim(),
          createdAt = num(p, "created_at"),
          expiresAt = num(p, "expires_at"),
        )
      }
  }

  suspend fun getApps(serverUrl: String, appToken: String): AppsResult =
    withContext(Dispatchers.IO) {
      val url =
        buildAppsUrl(serverUrl).getOrElse { err ->
          return@withContext AppsResult.Failure(err.message ?: TabletDoors.URL_RULE)
        }
      val cleanToken = TabletMcpClient.normalizeAppToken(appToken)
      if (cleanToken.isBlank()) return@withContext AppsResult.Failure("Sign in first")
      val request =
        Request.Builder().url(url).header("Authorization", "Bearer $cleanToken").get().build()
      try {
        httpClient.newCall(request).execute().use { resp ->
          val parsed = parse(resp.body?.string().orEmpty())
          if (resp.code != 200) {
            val (msg, code) = failure(resp.code, parsed, cleanToken)
            return@withContext AppsResult.Failure(msg, code)
          }
          if (parsed == null || !parsed.optBoolean("ok", false)) {
            val (msg, code) = okFalseFailure(parsed, cleanToken)
            return@withContext AppsResult.Failure(msg, code)
          }
          AppsResult.Success(parseApps(parsed))
        }
      } catch (_: SocketTimeoutException) {
        AppsResult.Failure("Tablet didn't answer", "timeout")
      } catch (_: InterruptedIOException) {
        AppsResult.Failure("Tablet didn't answer", "timeout")
      } catch (_: IOException) {
        AppsResult.Failure("Couldn't reach the tablet", "network_error")
      }
    }

  suspend fun getPending(serverUrl: String, appToken: String): PendingActionsResult =
    withContext(Dispatchers.IO) {
      val url =
        buildPendingUrl(serverUrl).getOrElse { err ->
          return@withContext PendingActionsResult.Failure(err.message ?: TabletDoors.URL_RULE)
        }
      val cleanToken = TabletMcpClient.normalizeAppToken(appToken)
      if (cleanToken.isBlank()) return@withContext PendingActionsResult.Failure("Sign in first")
      val request =
        Request.Builder().url(url).header("Authorization", "Bearer $cleanToken").get().build()
      try {
        httpClient.newCall(request).execute().use { resp ->
          val parsed = parse(resp.body?.string().orEmpty())
          if (resp.code != 200) {
            val (msg, code) = failure(resp.code, parsed, cleanToken)
            return@withContext PendingActionsResult.Failure(msg, code)
          }
          if (parsed == null || !parsed.optBoolean("ok", false)) {
            val (msg, code) = okFalseFailure(parsed, cleanToken)
            return@withContext PendingActionsResult.Failure(msg, code)
          }
          PendingActionsResult.Success(parsePending(parsed))
        }
      } catch (_: SocketTimeoutException) {
        PendingActionsResult.Failure("Tablet didn't answer", "timeout")
      } catch (_: InterruptedIOException) {
        PendingActionsResult.Failure("Tablet didn't answer", "timeout")
      } catch (_: IOException) {
        PendingActionsResult.Failure("Couldn't reach the tablet", "network_error")
      }
    }

  suspend fun setRemember(serverUrl: String, appToken: String, app: String, remember: String): AppRememberResult =
    withContext(Dispatchers.IO) {
      val url =
        buildSettingsUrl(serverUrl).getOrElse { err ->
          return@withContext AppRememberResult.Failure(err.message ?: TabletDoors.URL_RULE)
        }
      val cleanToken = TabletMcpClient.normalizeAppToken(appToken)
      if (cleanToken.isBlank()) return@withContext AppRememberResult.Failure("Sign in first")
      val body = rememberBody(app, remember)
      val request =
        Request.Builder()
          .url(url)
          .header("Authorization", "Bearer $cleanToken")
          .post(body.toString().toRequestBody(JSON_MEDIA_TYPE))
          .build()
      try {
        httpClient.newCall(request).execute().use { resp ->
          val parsed = parse(resp.body?.string().orEmpty())
          if (resp.code != 200) {
            val (msg, code) =
              if (resp.code == 404 && parsed?.optString("code")?.trim() == "unknown_app") {
                val err = sanitize(str(parsed, "error").trim(), cleanToken)
                err.ifBlank { "That app isn't loaded on the tablet." } to "unknown_app"
              } else {
                failure(resp.code, parsed, cleanToken)
              }
            return@withContext AppRememberResult.Failure(msg, code)
          }
          if (parsed == null || !parsed.optBoolean("ok", false)) {
            val (msg, code) = okFalseFailure(parsed, cleanToken)
            return@withContext AppRememberResult.Failure(msg, code)
          }
          AppRememberResult.Success(
            app = str(parsed, "app").trim().ifBlank { app },
            remember = str(parsed, "remember").trim().ifBlank { remember },
          )
        }
      } catch (_: SocketTimeoutException) {
        AppRememberResult.Failure("Tablet didn't answer", "timeout")
      } catch (_: InterruptedIOException) {
        AppRememberResult.Failure("Tablet didn't answer", "timeout")
      } catch (_: IOException) {
        AppRememberResult.Failure("Couldn't reach the tablet", "network_error")
      }
    }

  suspend fun decide(serverUrl: String, appToken: String, id: String, decision: String): DecideResult =
    withContext(Dispatchers.IO) {
      val url =
        buildConfirmUrl(serverUrl).getOrElse { err ->
          return@withContext DecideResult.Failure(err.message ?: TabletDoors.URL_RULE)
        }
      val cleanToken = TabletMcpClient.normalizeAppToken(appToken)
      if (cleanToken.isBlank()) return@withContext DecideResult.Failure("Sign in first")
      val body = decideBody(id, decision)
      val request =
        Request.Builder()
          .url(url)
          .header("Authorization", "Bearer $cleanToken")
          .post(body.toString().toRequestBody(JSON_MEDIA_TYPE))
          .build()
      val confirmClient =
        httpClient.newBuilder()
          .readTimeout(CONFIRM_TIMEOUT_SECONDS, TimeUnit.SECONDS)
          .callTimeout(CONFIRM_TIMEOUT_SECONDS, TimeUnit.SECONDS)
          .build()
      try {
        confirmClient.newCall(request).execute().use { resp ->
          val parsed = parse(resp.body?.string().orEmpty())
          if (resp.code != 200) {
            val (msg, code) = decideFailure(resp.code, parsed, cleanToken)
            return@withContext DecideResult.Failure(msg, code)
          }
          if (parsed == null || !parsed.optBoolean("ok", false)) {
            val (msg, code) = okFalseFailure(parsed, cleanToken)
            return@withContext DecideResult.Failure(msg, code)
          }
          DecideResult.Success(
            DecideOutcome(
              state = str(parsed, "state").trim(),
              resultSummary = str(parsed, "result_summary").trim(),
              status = str(parsed, "status").trim(),
              scopes =
                parsed.optJSONArray("scopes")?.let { arr ->
                  buildList {
                    for (i in 0 until arr.length()) {
                      val v = if (arr.isNull(i)) "" else arr.optString(i, "").trim()
                      if (v.isNotEmpty() && v !in this) add(v)
                    }
                  }
                } ?: emptyList(),
            )
          )
        }
      } catch (_: SocketTimeoutException) {
        DecideResult.Failure(CONFIRM_TIMEOUT_MESSAGE, "timeout")
      } catch (_: InterruptedIOException) {
        DecideResult.Failure(CONFIRM_TIMEOUT_MESSAGE, "timeout")
      } catch (_: IOException) {
        DecideResult.Failure("Couldn't reach the tablet", "network_error")
      }
    }

  /**
   * Starts the tablet's 10-minute outside-text taint window before notification text reaches
   * Gemini. Waits up to 3 s; returns true ONLY on HTTP 200 with ok=true (fail closed).
   */
  suspend fun postTaint(
    serverUrl: String,
    appToken: String,
    source: String = "notification",
  ): Boolean =
    withContext(Dispatchers.IO) {
      val url = buildTaintUrl(serverUrl).getOrElse { return@withContext false }
      val cleanToken = TabletMcpClient.normalizeAppToken(appToken)
      if (cleanToken.isBlank()) return@withContext false
      val body = taintBody(source)
      val request =
        Request.Builder()
          .url(url)
          .header("Authorization", "Bearer $cleanToken")
          .post(body.toString().toRequestBody(JSON_MEDIA_TYPE))
          .header("Content-Type", "application/json")
          .build()
      val taintClient =
        httpClient.newBuilder()
          .connectTimeout(TAINT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
          .readTimeout(TAINT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
          .callTimeout(TAINT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
          .build()
      try {
        taintClient.newCall(request).execute().use { resp ->
          if (resp.code != 200) return@withContext false
          val parsed = parse(resp.body?.string().orEmpty())
          parsed != null && parsed.optBoolean("ok", false)
        }
      } catch (_: Throwable) {
        false
      }
    }

  /** Outbox delivery for a saved notifications_note body (count, app labels, and timestamp only). */
  suspend fun sendNotificationsNoteJson(
    serverUrl: String,
    appToken: String,
    bodyJson: String,
  ): OutboxSendResult =
    withContext(Dispatchers.IO) {
      val url =
        buildNotificationsNoteUrl(serverUrl).getOrElse {
          return@withContext OutboxSendResult.RetryableError("invalid_url")
        }
      val cleanToken = TabletMcpClient.normalizeAppToken(appToken)
      if (cleanToken.isBlank()) return@withContext OutboxSendResult.Unauthorized
      val request =
        Request.Builder()
          .url(url)
          .header("Authorization", "Bearer $cleanToken")
          .post(bodyJson.toRequestBody(JSON_MEDIA_TYPE))
          .header("Content-Type", "application/json")
          .build()
      try {
        httpClient.newCall(request).execute().use { resp ->
          TabletOutbox.classifyHttpStatus(resp.code)
        }
      } catch (_: SocketTimeoutException) {
        OutboxSendResult.RetryableError("timeout")
      } catch (_: InterruptedIOException) {
        OutboxSendResult.RetryableError("timeout")
      } catch (_: IOException) {
        OutboxSendResult.RetryableError("network_error")
      }
    }

  private fun decideFailure(status: Int, parsed: JSONObject?, cleanToken: String): Pair<String, String> {
    val bodyCode = str(parsed, "code").trim()
    if (status == 409) {
      return when (bodyCode) {
        "already_decided" -> "That request was already decided." to "already_decided"
        "expired" -> "That request expired." to "expired"
        "switched_off" -> "That app is switched off right now." to "switched_off"
        else -> failure(status, parsed, cleanToken)
      }
    }
    if (status == 404 && bodyCode == "not_found") {
      return "That request is no longer waiting." to "not_found"
    }
    return failure(status, parsed, cleanToken)
  }

  private fun okFalseFailure(parsed: JSONObject?, cleanToken: String): Pair<String, String?> {
    if (parsed != null && parsed.opt("ok") == false && !parsed.isNull("error")) {
      val err = sanitize(parsed.optString("error", "").trim(), cleanToken)
      val code = parsed.optString("code", "").trim().ifBlank { null }
      if (err.isNotEmpty()) return err to code
    }
    return NOT_INSTALLED_MESSAGE to null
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
