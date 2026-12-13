package com.example.notifications

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * One captured notification kept strictly in memory. Never persisted to Room, DataStore, files,
 * logs, or sent to the tablet.
 */
data class CapturedNotification(
  val packageName: String,
  val appLabel: String,
  val sender: String,
  val text: String,
  val postTimeMs: Long,
)

/**
 * Metadata only (package name, app label, and whether it looks like messaging) for apps that have
 * posted a notification since the process started. Holds no notification text.
 */
data class SeenAppInfo(
  val packageName: String,
  val appLabel: String,
  val looksLikeMessaging: Boolean = false,
)

/**
 * In-memory ring buffer holding at most [MAX_ITEMS] notifications from allowed apps, dropping items
 * older than [MAX_AGE_MS] (24 h) on every add and every read. Gone when the process dies.
 */
class NotificationBuffer(
  private val clock: () -> Long = { System.currentTimeMillis() },
) {
  companion object {
    const val MAX_ITEMS = 200
    const val MAX_TEXT_CHARS = 500
    const val MAX_AGE_MS = 24L * 60L * 60L * 1000L

    /** Process-wide in-memory buffer shared between the listener service and the phone tool. */
    val shared = NotificationBuffer()
  }

  private val lock = Any()
  private val items = ArrayDeque<CapturedNotification>()

  fun add(item: CapturedNotification, nowMs: Long = clock()) {
    val cleanText = item.text.trim().take(MAX_TEXT_CHARS)
    val cleanItem =
      item.copy(
        packageName = item.packageName.trim(),
        appLabel = item.appLabel.trim().ifBlank { item.packageName.trim() },
        sender = item.sender.trim(),
        text = cleanText,
      )
    synchronized(lock) {
      pruneLocked(nowMs)
      if (cleanItem.postTimeMs < nowMs - MAX_AGE_MS) return
      items.addLast(cleanItem)
      while (items.size > MAX_ITEMS) {
        items.removeFirst()
      }
    }
  }

  /** Returns all non-expired items, oldest first. Drops expired items first. */
  fun snapshot(nowMs: Long = clock()): List<CapturedNotification> =
    synchronized(lock) {
      pruneLocked(nowMs)
      items.toList()
    }

  /**
   * Reads matching items within [hours] (clamped 1..24), newest first, capped at [limit] (1..20).
   * Always drops items older than 24 h first.
   */
  fun readRecent(
    appLabelFilter: String? = null,
    hours: Int = 24,
    limit: Int = 10,
    nowMs: Long = clock(),
    predicate: (CapturedNotification) -> Boolean = { true },
  ): List<CapturedNotification> {
    val safeHours = hours.coerceIn(1, 24)
    val safeLimit = limit.coerceIn(1, 20)
    val minTimeMs = nowMs - safeHours * 60L * 60L * 1000L
    val filter = appLabelFilter?.trim()?.takeIf { it.isNotEmpty() }

    return synchronized(lock) {
      pruneLocked(nowMs)
      items
        .asSequence()
        .filter { it.postTimeMs >= minTimeMs }
        .filter(predicate)
        .filter { item ->
          if (filter == null) true
          else
            item.appLabel.equals(filter, ignoreCase = true) ||
              item.appLabel.contains(filter, ignoreCase = true)
        }
        .sortedByDescending { it.postTimeMs }
        .take(safeLimit)
        .toList()
    }
  }

  fun size(nowMs: Long = clock()): Int =
    synchronized(lock) {
      pruneLocked(nowMs)
      items.size
    }

  fun clear() {
    synchronized(lock) { items.clear() }
  }

  private fun pruneLocked(nowMs: Long) {
    val cutoff = nowMs - MAX_AGE_MS
    while (items.isNotEmpty() && items.first().postTimeMs < cutoff) {
      items.removeFirst()
    }
    // Also remove any out-of-order stale entries.
    if (items.any { it.postTimeMs < cutoff }) {
      val kept = items.filter { it.postTimeMs >= cutoff }
      items.clear()
      items.addAll(kept)
    }
  }
}

/**
 * In-memory-only tracker of apps that have posted a notification (package name, label, and
 * messaging flag - never notification text) plus sender names seen for allowed messaging apps.
 */
class NotificationSeenStore {
  companion object {
    val shared = NotificationSeenStore()
  }

  private val lock = Any()
  private val _seenApps = MutableStateFlow<Map<String, SeenAppInfo>>(emptyMap())
  val seenApps: StateFlow<Map<String, SeenAppInfo>> = _seenApps.asStateFlow()

  private val _seenSendersByPackage = MutableStateFlow<Map<String, Set<String>>>(emptyMap())
  val seenSendersByPackage: StateFlow<Map<String, Set<String>>> =
    _seenSendersByPackage.asStateFlow()

  fun recordSeenApp(packageName: String, appLabel: String, looksLikeMessaging: Boolean) {
    val cleanPkg = packageName.trim()
    if (cleanPkg.isEmpty()) return
    val cleanLabel = appLabel.trim().ifBlank { cleanPkg }
    synchronized(lock) {
      val current = _seenApps.value
      val existing = current[cleanPkg]
      val merged =
        SeenAppInfo(
          packageName = cleanPkg,
          appLabel = cleanLabel,
          looksLikeMessaging = looksLikeMessaging || (existing?.looksLikeMessaging == true),
        )
      if (existing != merged) {
        _seenApps.value = current + (cleanPkg to merged)
      }
    }
  }

  fun recordSeenSender(packageName: String, senderName: String) {
    val cleanPkg = packageName.trim()
    val cleanSender = senderName.trim()
    if (cleanPkg.isEmpty() || cleanSender.isEmpty()) return
    synchronized(lock) {
      val current = _seenSendersByPackage.value
      val existing = current[cleanPkg].orEmpty()
      if (existing.any { it.equals(cleanSender, ignoreCase = true) }) return
      _seenSendersByPackage.value = current + (cleanPkg to (existing + cleanSender))
    }
  }

  fun clear() {
    synchronized(lock) {
      _seenApps.value = emptyMap()
      _seenSendersByPackage.value = emptyMap()
    }
  }
}
