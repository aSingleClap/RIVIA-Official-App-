package com.example.network

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/**
 * Refactor piece 9: tablet tool list version tracking, 10-minute chat ping interval,
 * and per-tool time budgets applied at the call site (outside TabletMcpClient).
 */
data class BudgetedToolCallResult(
  val outcome: TabletCallOutcome<JSONObject>,
  val timedOut: Boolean,
  val budgetSeconds: Int,
  val geminiResultJson: String,
)

object TabletToolBudget {
  /** Fallback time budget in seconds when ping is missing or doesn't list the tool. */
  const val DEFAULT_BUDGET_S = TabletPingClient.DEFAULT_TOOL_BUDGET_S

  /** Light ping interval while a chat stays open (at most every 10 minutes). */
  const val CHAT_PING_INTERVAL_MS = 10L * 60L * 1000L

  private val defaultScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

  /**
   * Returns true when ping reports a known tools_version that differs from the version the current
   * cached tool list was fetched with. A missing/blank ping version means "unknown": never triggers
   * a refetch.
   */
  fun shouldRefetchTools(fetchedVersion: String?, pingVersion: String?): Boolean {
    val incoming = pingVersion?.trim()?.takeIf { it.isNotEmpty() } ?: return false
    val current = fetchedVersion?.trim()?.takeIf { it.isNotEmpty() } ?: return true
    return current != incoming
  }

  /** Time budget in seconds for [toolName] from [ping], or [DEFAULT_BUDGET_S] (30 s) when unknown. */
  fun budgetSecondsFor(ping: PingInfo?, toolName: String): Int =
    ping?.budgetSecondsFor(toolName, DEFAULT_BUDGET_S) ?: DEFAULT_BUDGET_S

  /** Exact timeout payload handed to Gemini so she can tell Jordan in her own words what didn't answer. */
  fun timeoutResultJson(toolName: String, budgetSeconds: Int): JSONObject =
    JSONObject().apply {
      put("ok", false)
      put("code", "timeout")
      put("error", "$toolName didn't answer within $budgetSeconds s")
    }

  /**
   * Runs a tablet tool call under the per-tool budget from [ping] (or 30 s fallback) using a coroutine
   * timeout at the call site. On timeout, returns immediately with [timeoutResultJson].
   */
  suspend fun callWithBudget(
    toolName: String,
    ping: PingInfo?,
    timeoutMsOverride: Long? = null,
    runnerScope: CoroutineScope = defaultScope,
    runnerDispatcher: CoroutineDispatcher = Dispatchers.IO,
    invoke: suspend () -> TabletCallOutcome<JSONObject>,
  ): BudgetedToolCallResult {
    val budgetSeconds = budgetSecondsFor(ping, toolName)
    val timeoutMs = timeoutMsOverride ?: (budgetSeconds * 1000L)
    val startMs = System.currentTimeMillis()

    val deferred = CompletableDeferred<TabletCallOutcome<JSONObject>>()
    val job =
      runnerScope.launch(runnerDispatcher) {
        try {
          deferred.complete(invoke())
        } catch (e: CancellationException) {
          deferred.cancel(e)
          throw e
        } catch (t: Throwable) {
          deferred.completeExceptionally(t)
        }
      }

    val outcome =
      try {
        withTimeoutOrNull(timeoutMs) { deferred.await() }
      } finally {
        if (!deferred.isCompleted) {
          job.cancel()
        }
      }

    if (outcome == null) {
      val elapsedMs = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
      val errMsg = "$toolName didn't answer within $budgetSeconds s"
      return BudgetedToolCallResult(
        outcome =
          TabletCallOutcome.Failure(
            message = errMsg,
            errorCode = "timeout",
            latencyMs = elapsedMs,
          ),
        timedOut = true,
        budgetSeconds = budgetSeconds,
        geminiResultJson = timeoutResultJson(toolName, budgetSeconds).toString(),
      )
    }

    val geminiResultJson =
      when (outcome) {
        is TabletCallOutcome.Success -> outcome.value.toString()
        is TabletCallOutcome.Failure -> {
          if (outcome.errorCode == "timeout") {
            timeoutResultJson(toolName, budgetSeconds).toString()
          } else {
            JSONObject()
              .apply {
                put("ok", false)
                put(
                  "error",
                  JSONObject().apply {
                    put("code", "tablet_unreachable")
                    put("msg", outcome.message)
                  },
                )
              }
              .toString()
          }
        }
      }

    return BudgetedToolCallResult(
      outcome = outcome,
      timedOut = outcome is TabletCallOutcome.Failure && outcome.errorCode == "timeout",
      budgetSeconds = budgetSeconds,
      geminiResultJson = geminiResultJson,
    )
  }
}

/**
 * Holds the session's cached tablet tools and the ping tools_version they were fetched with.
 * Refetches only when empty or when ping reports a different (non-null) tools_version.
 */
class TabletToolsRefresher(
  private val fetchTools: suspend () -> TabletCallOutcome<List<TabletToolDef>>,
) {
  private val mutex = Mutex()

  @Volatile var cachedTools: List<TabletToolDef> = emptyList()
    private set

  @Volatile var fetchedVersion: String? = null
    private set

  @Volatile var hasFetched: Boolean = false
    private set

  fun clear() {
    cachedTools = emptyList()
    fetchedVersion = null
    hasFetched = false
  }

  /** Updates the cache from an external tools/list call (e.g. Test connection). */
  fun acceptFetched(tools: List<TabletToolDef>, pingVersion: String?) {
    cachedTools = filterUsable(tools)
    fetchedVersion = pingVersion?.trim()?.takeIf { it.isNotEmpty() }
    hasFetched = true
  }

  fun needsRefetch(pingVersion: String?): Boolean {
    if (!hasFetched) return true
    return TabletToolBudget.shouldRefetchTools(fetchedVersion, pingVersion)
  }

  /**
   * Returns cached tools if up-to-date for [pingVersion], otherwise calls [fetchTools] (serialized
   * by mutex). Returns Pair(outcomeOrNullIfCached, currentTools).
   */
  suspend fun ensureLoaded(
    pingVersion: String?,
    forceRefresh: Boolean = false,
  ): Pair<TabletCallOutcome<List<TabletToolDef>>?, List<TabletToolDef>> =
    mutex.withLock {
      val cleanPing = pingVersion?.trim()?.takeIf { it.isNotEmpty() }
      val needs = forceRefresh || needsRefetch(cleanPing)
      if (!needs && cachedTools.isNotEmpty()) {
        return@withLock null to cachedTools
      }
      if (!needs && hasFetched && cleanPing != null && fetchedVersion == cleanPing) {
        // Tablet explicitly listed 0 tools for this version; don't re-hammer until version changes.
        return@withLock null to cachedTools
      }
      val outcome = fetchTools()
      if (outcome is TabletCallOutcome.Success) {
        acceptFetched(outcome.value, cleanPing)
      }
      outcome to cachedTools
    }

  companion object {
    /**
     * Piece 9: the tablet now filters her tool list (no app_ prefix filter or LayerSwitches.toolHidden
     * on the phone). Keep only tools that have a usable description and input schema.
     */
    fun filterUsable(tools: List<TabletToolDef>): List<TabletToolDef> =
      tools.filter { it.description.isNotBlank() && it.inputSchemaJson.isNotBlank() }
  }
}
