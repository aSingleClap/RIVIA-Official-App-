package com.example.network

import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

/**
 * Refactor piece 5 (pass 2): the tablet's answer from GET /phone/v1/ping.
 */
data class PingInfo(
  val server: String,
  val startedAt: Long,
  val switches: Map<String, Boolean>,
  val routes: Set<String>,
  val lateCopyMin: Int,
) {
  fun hasRoute(path: String): Boolean = path in routes
}

sealed class PingResult {
  data class Success(val info: PingInfo) : PingResult()

  object Unauthorized : PingResult()

  object Unreachable : PingResult()
}

/**
 * Plain HTTP client for GET /phone/v1/ping on the tablet (5 s timeout, app token, never logs the token).
 */
class TabletPingClient(
  private val httpClient: OkHttpClient = defaultHttpClient(),
) {
  companion object {
    const val DEFAULT_LATE_COPY_MIN = 30

    fun buildUrl(rawServerUrl: String): Result<String> =
      TabletMcpClient.validateServerUrl(rawServerUrl).map { TabletDoors.origin(it) + "/phone/v1/ping" }

    /**
     * Parses GET /phone/v1/ping JSON into PingInfo, or null when ok is not true.
     * Tolerates missing or null optional fields.
     */
    fun parsePing(obj: JSONObject): PingInfo? {
      if (!obj.optBoolean("ok", false)) return null
      val server = if (obj.isNull("server")) "" else obj.optString("server", "").trim()
      val startedAt =
        if (obj.has("started_at") && !obj.isNull("started_at")) obj.optLong("started_at", 0L) else 0L
      val switches = buildMap {
        val swObj = if (obj.isNull("switches")) null else obj.optJSONObject("switches")
        swObj?.keys()?.forEach { k ->
          if (!swObj.isNull(k) && swObj.opt(k) is Boolean) {
            put(k, swObj.optBoolean(k))
          }
        }
      }
      val routes = buildSet {
        val arr = if (obj.isNull("routes")) null else obj.optJSONArray("routes")
        if (arr != null) {
          for (i in 0 until arr.length()) {
            val r = if (arr.isNull(i)) "" else arr.optString(i, "").trim()
            if (r.isNotBlank()) add(r)
          }
        }
      }
      val lateCopyMin =
        if (obj.has("late_copy_min") && !obj.isNull("late_copy_min")) {
          obj.optInt("late_copy_min", DEFAULT_LATE_COPY_MIN)
        } else {
          DEFAULT_LATE_COPY_MIN
        }
      return PingInfo(
        server = server,
        startedAt = startedAt,
        switches = switches,
        routes = routes,
        lateCopyMin = lateCopyMin,
      )
    }

    /**
     * When PingInfo is known and [route] is not listed, returns [notInstalledMessage] so a card can skip calling the
     * route. When [ping] is null, returns null so the caller falls back to calling the route and handling 404/405.
     */
    fun routeMissingMessage(ping: PingInfo?, route: String, notInstalledMessage: String): String? =
      if (ping != null && !ping.hasRoute(route)) notInstalledMessage else null

    /** Formats the Settings status line under the server address. */
    fun formatTabletLine(ping: PingInfo?): String {
      if (ping == null) return "Tablet: not reachable"
      val serverLabel = ping.server.ifBlank { "unknown" }
      val timeLabel =
        if (ping.startedAt > 0L) {
          SimpleDateFormat("MMM d, h:mm a", Locale.US).format(Date(ping.startedAt))
        } else {
          "unknown"
        }
      return "Tablet: $serverLabel · up since $timeLabel"
    }

    private fun defaultHttpClient(): OkHttpClient =
      OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .callTimeout(5, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .build()

    private fun parseJsonObject(raw: String): JSONObject? {
      val trimmed = raw.trim()
      if (!trimmed.startsWith("{")) return null
      return try {
        JSONObject(trimmed)
      } catch (_: Exception) {
        null
      }
    }
  }

  suspend fun pingWithStatus(serverUrl: String, appToken: String): PingResult =
    withContext(Dispatchers.IO) {
      val url = buildUrl(serverUrl).getOrElse { return@withContext PingResult.Unreachable }
      val cleanToken = TabletMcpClient.normalizeAppToken(appToken)
      if (cleanToken.isBlank()) return@withContext PingResult.Unreachable
      val request =
        Request.Builder()
          .url(url)
          .header("Authorization", "Bearer $cleanToken")
          .get()
          .build()
      try {
        httpClient.newCall(request).execute().use { resp ->
          if (resp.code == 401) return@withContext PingResult.Unauthorized
          if (resp.code != 200) return@withContext PingResult.Unreachable
          val parsed = parseJsonObject(resp.body?.string().orEmpty()) ?: return@withContext PingResult.Unreachable
          val info = parsePing(parsed) ?: return@withContext PingResult.Unreachable
          PingResult.Success(info)
        }
      } catch (_: SocketTimeoutException) {
        PingResult.Unreachable
      } catch (_: InterruptedIOException) {
        PingResult.Unreachable
      } catch (_: IOException) {
        PingResult.Unreachable
      }
    }

  suspend fun ping(
    serverUrl: String,
    appToken: String,
    onUnauthorized: (suspend () -> Unit)? = null,
  ): PingInfo? =
    when (val res = pingWithStatus(serverUrl, appToken)) {
      is PingResult.Success -> res.info
      is PingResult.Unauthorized -> {
        onUnauthorized?.invoke()
        null
      }
      is PingResult.Unreachable -> null
    }
}
