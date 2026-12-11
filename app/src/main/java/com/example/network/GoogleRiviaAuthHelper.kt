package com.example.network

import android.content.Context
import android.content.SharedPreferences
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.common.api.Scope
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

data class GoogleUserInfo(
  val email: String,
  val pictureUrl: String,
)

/**
 * Builds the Google Play Services AuthorizationClient request used to obtain an offline
 * server_auth_code for the Rivia tablet server (/phone/v1/login) and fetches OIDC userinfo
 * (email and picture) using the returned access token.
 *
 * Uses AuthorizationClient (not Credential Manager) so Google returns a serverAuthCode
 * with the required offline Calendar + Drive scopes.
 */
object GoogleRiviaAuthHelper {
  const val WEB_CLIENT_ID =
    "83613706666-uoisu45esq9jm2v3kfmbp3l0drf09ocj.apps.googleusercontent.com"

  private const val USERINFO_URL = "https://openidconnect.googleapis.com/v1/userinfo"
  const val EXTRA_SCOPES_PREFS = "google_extra_scopes"
  private const val EXTRA_SCOPES_KEY = "scopes"

  val BASE_SCOPES: List<String> =
    listOf(
      "openid",
      "profile",
      "https://www.googleapis.com/auth/userinfo.email",
      "https://www.googleapis.com/auth/calendar.events.readonly",
      "https://www.googleapis.com/auth/calendar.app.created",
      "https://www.googleapis.com/auth/drive.file",
    )

  private val userInfoClient: OkHttpClient =
    OkHttpClient.Builder()
      .connectTimeout(10, TimeUnit.SECONDS)
      .readTimeout(15, TimeUnit.SECONDS)
      .build()

  fun mergedScopes(extraScopes: Collection<String>): List<String> {
    val merged = LinkedHashSet<String>(BASE_SCOPES.size + extraScopes.size)
    merged.addAll(BASE_SCOPES)
    for (raw in extraScopes) {
      val clean = raw.trim()
      if (clean.isNotEmpty()) merged.add(clean)
    }
    return merged.toList()
  }

  fun buildAuthorizationRequest(): AuthorizationRequest {
    return AuthorizationRequest.builder()
      .setRequestedScopes(BASE_SCOPES.map { Scope(it) })
      .requestOfflineAccess(WEB_CLIENT_ID, true)
      .build()
  }

  fun buildAuthorizationRequest(extraScopes: Collection<String>): AuthorizationRequest {
    return AuthorizationRequest.builder()
      .setRequestedScopes(mergedScopes(extraScopes).map { Scope(it) })
      .requestOfflineAccess(WEB_CLIENT_ID, true)
      .build()
  }

  /** Reads extra Google scopes previously granted by the user. Returns empty on any pref error. */
  fun loadRememberedExtraScopes(context: Context): Set<String> =
    try {
      val appCtx = context.applicationContext ?: context
      val prefs = appCtx.getSharedPreferences(EXTRA_SCOPES_PREFS, Context.MODE_PRIVATE)
      loadRememberedExtraScopes(prefs)
    } catch (_: Throwable) {
      emptySet()
    }

  internal fun loadRememberedExtraScopes(prefs: SharedPreferences): Set<String> =
    try {
      val raw = prefs.getStringSet(EXTRA_SCOPES_KEY, null)
      if (raw == null) {
        emptySet()
      } else {
        raw.mapNotNull { it?.trim()?.takeIf { s -> s.isNotEmpty() } }.toCollection(LinkedHashSet())
      }
    } catch (_: Throwable) {
      emptySet()
    }

  /** Remembers newly granted extra Google scopes so future normal sign-ins keep them. Never throws. */
  fun rememberExtraScopes(context: Context, scopes: Collection<String>): Set<String> =
    try {
      val appCtx = context.applicationContext ?: context
      val prefs = appCtx.getSharedPreferences(EXTRA_SCOPES_PREFS, Context.MODE_PRIVATE)
      rememberExtraScopes(prefs, scopes)
    } catch (_: Throwable) {
      emptySet()
    }

  internal fun rememberExtraScopes(prefs: SharedPreferences, scopes: Collection<String>): Set<String> =
    try {
      val updated = LinkedHashSet(loadRememberedExtraScopes(prefs))
      for (raw in scopes) {
        val clean = raw.trim()
        if (clean.isNotEmpty() && clean !in BASE_SCOPES) {
          updated.add(clean)
        }
      }
      prefs.edit().putStringSet(EXTRA_SCOPES_KEY, HashSet(updated)).apply()
      updated
    } catch (_: Throwable) {
      emptySet()
    }

  private const val PENDING_EXTRA_SCOPES_KEY = "pending_scopes"

  /**
   * Saves the extra scopes a permission prompt is asking for, so they survive Android recreating the
   * activity while Google's consent screen is open. Never throws.
   */
  fun savePendingExtraScopes(context: Context, scopes: Collection<String>) {
    try {
      val appCtx = context.applicationContext ?: context
      val prefs = appCtx.getSharedPreferences(EXTRA_SCOPES_PREFS, Context.MODE_PRIVATE)
      val clean = scopes.mapNotNull { it.trim().takeIf { s -> s.isNotEmpty() } }.distinct()
      if (clean.isEmpty()) {
        prefs.edit().remove(PENDING_EXTRA_SCOPES_KEY).apply()
      } else {
        prefs.edit().putStringSet(PENDING_EXTRA_SCOPES_KEY, HashSet(clean)).apply()
      }
    } catch (_: Throwable) {
      // ignore
    }
  }

  /** Reads the saved pending extra scopes; empty when none or on any pref error. */
  fun loadPendingExtraScopes(context: Context): List<String> =
    try {
      val appCtx = context.applicationContext ?: context
      val prefs = appCtx.getSharedPreferences(EXTRA_SCOPES_PREFS, Context.MODE_PRIVATE)
      val raw = prefs.getStringSet(PENDING_EXTRA_SCOPES_KEY, null)
      raw?.mapNotNull { it?.trim()?.takeIf { s -> s.isNotEmpty() } }?.distinct() ?: emptyList()
    } catch (_: Throwable) {
      emptyList()
    }

  /** Clears the saved pending extra scopes. Never throws. */
  fun clearPendingExtraScopes(context: Context) {
    try {
      val appCtx = context.applicationContext ?: context
      appCtx
        .getSharedPreferences(EXTRA_SCOPES_PREFS, Context.MODE_PRIVATE)
        .edit()
        .remove(PENDING_EXTRA_SCOPES_KEY)
        .apply()
    } catch (_: Throwable) {
      // ignore
    }
  }

  /**
   * Fetches email and picture URL from Google's OIDC userinfo endpoint using the
   * AuthorizationResult access token. Never logs the access token or email.
   */
  suspend fun fetchUserInfo(accessToken: String): GoogleUserInfo? =
    withContext(Dispatchers.IO) {
      val cleanToken = accessToken.trim()
      if (cleanToken.isBlank()) return@withContext null

      val req =
        Request.Builder()
          .url(USERINFO_URL)
          .get()
          .header("Authorization", "Bearer $cleanToken")
          .build()

      try {
        userInfoClient.newCall(req).execute().use { resp ->
          if (!resp.isSuccessful) return@withContext null
          val bodyStr = resp.body?.string().orEmpty().trim()
          if (!bodyStr.startsWith("{")) return@withContext null
          val json = JSONObject(bodyStr)
          val email = json.optString("email", "").trim()
          val picture = json.optString("picture", "").trim()
          if (email.isBlank()) null else GoogleUserInfo(email = email, pictureUrl = picture)
        }
      } catch (_: Throwable) {
        null
      }
    }
}
