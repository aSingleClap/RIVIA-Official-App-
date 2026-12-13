package com.example.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.data.OutboxDao
import com.example.data.OutboxItem
import com.example.data.RiviaDatabase
import com.example.security.SecureKeyRepository
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Result of attempting to send one outbox item to the tablet. */
sealed class OutboxSendResult {
  data class Ok(val httpStatus: Int = 200) : OutboxSendResult()

  object Unauthorized : OutboxSendResult()

  data class PermanentError(val httpStatus: Int, val message: String = "HTTP $httpStatus") : OutboxSendResult()

  data class RetryableError(val reason: String, val httpStatus: Int? = null) : OutboxSendResult()
}

/** Summary of one flush run. */
data class OutboxFlushResult(
  val sent: Int = 0,
  val deleted: Int = 0,
  val stoppedBy: String? = null,
)

/** Abstraction over the three tablet copy clients so TabletOutbox is testable on the JVM. */
interface OutboxSender {
  suspend fun sendWords(serverUrl: String, appToken: String, bodyJson: String): OutboxSendResult

  suspend fun sendReply(serverUrl: String, appToken: String, bodyJson: String): OutboxSendResult

  suspend fun sendImage(
    serverUrl: String,
    appToken: String,
    messageId: String,
    chatId: String?,
    atMs: Long,
    file: File,
  ): OutboxSendResult

  suspend fun sendNotificationsNote(
    serverUrl: String,
    appToken: String,
    bodyJson: String,
  ): OutboxSendResult
}

internal class DefaultOutboxSender(
  private val trustClient: TabletTrustClient = TabletTrustClient(),
  private val appraisalClient: TabletAppraisalClient = TabletAppraisalClient(),
  private val memoryClient: TabletMemoryClient = TabletMemoryClient(),
  private val appsClient: TabletAppsClient = TabletAppsClient(),
) : OutboxSender {
  override suspend fun sendWords(serverUrl: String, appToken: String, bodyJson: String): OutboxSendResult =
    trustClient.sendWordsJson(serverUrl, appToken, bodyJson)

  override suspend fun sendReply(serverUrl: String, appToken: String, bodyJson: String): OutboxSendResult =
    appraisalClient.sendReplyJson(serverUrl, appToken, bodyJson)

  override suspend fun sendImage(
    serverUrl: String,
    appToken: String,
    messageId: String,
    chatId: String?,
    atMs: Long,
    file: File,
  ): OutboxSendResult = memoryClient.postImageWithResult(serverUrl, appToken, messageId, chatId, atMs, file)

  override suspend fun sendNotificationsNote(
    serverUrl: String,
    appToken: String,
    bodyJson: String,
  ): OutboxSendResult = appsClient.sendNotificationsNoteJson(serverUrl, appToken, bodyJson)
}

internal data class OutboxImagePayload(
  val path: String,
  val chatId: String?,
  val atMs: Long,
)

/**
 * Refactor piece 5: persistent outbox for the three tablet copies (words, reply, image).
 *
 * - Enqueues to Room and immediately triggers a background flush.
 * - Serializes flushes with a Mutex, sending due items oldest first.
 * - 2xx and permanent 4xx (other than 401/408/429) delete the item (logging the 4xx code).
 * - 401 stops the run and keeps everything (signed out).
 * - Network errors, timeouts, 5xx, 408 and 429 keep the item with backoff (30 s, 1 m, 2 m, 5 m, 15 m)
 *   and stop the run so order is kept.
 * - Items older than 3 days are deleted unsent; missing image files are deleted.
 * - Capped at 500 items, dropping oldest image items first, then oldest items.
 * - Never logs the app token or message text.
 */
class TabletOutbox(
  private val dao: OutboxDao,
  private val credentials: suspend () -> Pair<String, String>,
  private val sender: OutboxSender = DefaultOutboxSender(),
  private val clock: () -> Long = { System.currentTimeMillis() },
  private val backgroundScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
  private val autoFlushOnEnqueue: Boolean = true,
  private val fileExists: (String) -> Boolean = { path -> File(path).isFile },
) {
  companion object {
    private const val TAG = "TabletOutbox"
    const val KIND_WORDS = "words"
    const val KIND_REPLY = "reply"
    const val KIND_IMAGE = "image"
    const val KIND_NOTIFICATIONS_NOTE = "notifications_note"

    const val MAX_ITEMS = 500
    const val MAX_AGE_MS = 3L * 24L * 60L * 60L * 1000L

    val BACKOFF_MS: LongArray =
      longArrayOf(
        30_000L, // 30 s
        60_000L, // 1 min
        120_000L, // 2 min
        300_000L, // 5 min
        900_000L, // 15 min
      )

    fun backoffMsForAttempt(attemptNumber: Int): Long {
      val idx = (attemptNumber - 1).coerceIn(0, BACKOFF_MS.lastIndex)
      return BACKOFF_MS[idx]
    }

    fun classifyHttpStatus(status: Int, message: String = "HTTP $status"): OutboxSendResult =
      when {
        status in 200..299 -> OutboxSendResult.Ok(status)
        status == 401 -> OutboxSendResult.Unauthorized
        status == 408 || status == 429 -> OutboxSendResult.RetryableError("http_$status", status)
        status in 400..499 -> OutboxSendResult.PermanentError(status, message)
        status in 500..599 -> OutboxSendResult.RetryableError("http_$status", status)
        else -> OutboxSendResult.RetryableError("http_$status", status)
      }

    /** Encodes the metadata for a photo copy into OutboxItem.bodyJson. */
    fun imageBody(path: String, chatId: String?, atMs: Long): JSONObject =
      JSONObject()
        .put("path", path)
        .put("at", atMs)
        .also { b -> if (!chatId.isNullOrBlank()) b.put("chat_id", chatId) }

    internal fun parseImageBody(bodyJson: String, fallbackChatId: String?, fallbackAtMs: Long): OutboxImagePayload? {
      val obj =
        try {
          JSONObject(bodyJson)
        } catch (_: Exception) {
          return null
        }
      val path = obj.optString("path", "").trim()
      if (path.isBlank()) return null
      val chatId =
        if (obj.has("chat_id") && !obj.isNull("chat_id")) {
          obj.optString("chat_id", "").trim().ifBlank { null }
        } else {
          fallbackChatId?.trim()?.ifBlank { null }
        }
      val atMs = if (obj.has("at") && !obj.isNull("at")) obj.optLong("at", fallbackAtMs) else fallbackAtMs
      return OutboxImagePayload(path = path, chatId = chatId, atMs = atMs)
    }

    @Volatile private var INSTANCE: TabletOutbox? = null

    fun getInstance(context: Context): TabletOutbox {
      return INSTANCE
        ?: synchronized(this) {
          INSTANCE
            ?: run {
              val appCtx = context.applicationContext
              val dao = RiviaDatabase.getInstance(appCtx).outboxDao()
              val keys = SecureKeyRepository(appCtx)
              TabletOutbox(
                dao = dao,
                credentials = { keys.getTabletServerUrl() to keys.getTabletAppToken() },
              ).also { INSTANCE = it }
            }
        }
    }
  }

  private val enqueueMutex = Mutex()
  private val flushMutex = Mutex()
  private val flushQueued = AtomicBoolean(false)
  private val networkCallbackRegistered = AtomicBoolean(false)
  private val hadFailure = AtomicBoolean(false)

  /** Increments when a flush delivers at least one item after a prior failure. */
  private val _recoveryEvents = MutableStateFlow(0L)
  val recoveryEvents: StateFlow<Long> = _recoveryEvents.asStateFlow()

  /** Saves the item (enforcing the 500-item cap) and triggers a background flush. */
  suspend fun enqueue(
    kind: String,
    messageId: String,
    chatId: String?,
    body: String,
  ): Long {
    val id =
      withContext(ioDispatcher) {
        enqueueMutex.withLock {
          val existing = dao.count()
          if (existing >= MAX_ITEMS) {
            dropForCap(existing - (MAX_ITEMS - 1))
          }
          dao.insert(
            OutboxItem(
              kind = kind,
              messageId = messageId,
              chatId = chatId,
              bodyJson = body,
              createdAtMs = clock(),
              attempts = 0,
              nextTryAtMs = 0L,
              lastError = null,
            )
          )
        }
      }
    if (autoFlushOnEnqueue) {
      flushInBackground()
    }
    return id
  }

  /** Kicks off a flush on the background scope without blocking the caller. */
  fun flushInBackground() {
    if (!flushQueued.compareAndSet(false, true)) return
    backgroundScope.launch {
      while (true) {
        flushQueued.set(false)
        flush()
        if (!flushQueued.get()) break
      }
    }
  }

  /** Registers a process-wide ConnectivityManager callback to flush when network comes back. */
  fun registerNetworkCallback(context: Context) {
    if (!networkCallbackRegistered.compareAndSet(false, true)) return
    val ok =
      runCatching {
        val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
          ?: return@runCatching false
        cm.registerDefaultNetworkCallback(
          object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
              flushInBackground()
            }
          }
        )
        true
      }.getOrDefault(false)
    if (!ok) {
      networkCallbackRegistered.set(false)
    }
  }

  /** One flush run at a time (Mutex). Sends due items oldest first. */
  suspend fun flush(): OutboxFlushResult =
    withContext(ioDispatcher) {
      flushMutex.withLock {
        flushLocked()
      }
    }

  private suspend fun dropForCap(toDrop: Int) {
    if (toDrop <= 0) return
    val imageIds = dao.oldestImageIds(toDrop)
    for (id in imageIds) {
      dao.deleteById(id)
    }
    val remaining = toDrop - imageIds.size
    if (remaining > 0) {
      val oldestIds = dao.oldestIds(remaining)
      for (id in oldestIds) {
        dao.deleteById(id)
      }
    }
  }

  private suspend fun flushLocked(): OutboxFlushResult {
    val now = clock()
    dao.deleteOlderThan(now - MAX_AGE_MS)

    val due = dao.getDueOldestFirst(now)
    if (due.isEmpty()) return OutboxFlushResult()

    val (rawUrl, rawToken) = credentials()
    val cleanToken = TabletMcpClient.normalizeAppToken(rawToken)
    if (cleanToken.isBlank()) {
      return OutboxFlushResult(stoppedBy = "signed_out")
    }
    val validUrl =
      TabletMcpClient.validateServerUrl(rawUrl).getOrElse {
        return OutboxFlushResult(stoppedBy = "invalid_url")
      }

    var sent = 0
    var deleted = 0

    for (item in due) {
      val stepNow = clock()
      if (item.createdAtMs < stepNow - MAX_AGE_MS) {
        dao.deleteById(item.id)
        deleted++
        continue
      }

      val outcome: OutboxSendResult =
        when (item.kind) {
          KIND_WORDS -> sender.sendWords(validUrl, cleanToken, item.bodyJson)
          KIND_REPLY -> sender.sendReply(validUrl, cleanToken, item.bodyJson)
          KIND_NOTIFICATIONS_NOTE -> sender.sendNotificationsNote(validUrl, cleanToken, item.bodyJson)
          KIND_IMAGE -> {
            val payload = parseImageBody(item.bodyJson, item.chatId, item.createdAtMs)
            if (payload == null) {
              logRejected(item.kind, 400)
              dao.deleteById(item.id)
              deleted++
              continue
            }
            if (!fileExists(payload.path)) {
              dao.deleteById(item.id)
              deleted++
              continue
            }
            sender.sendImage(
              serverUrl = validUrl,
              appToken = cleanToken,
              messageId = item.messageId,
              chatId = payload.chatId,
              atMs = payload.atMs,
              file = File(payload.path),
            )
          }
          else -> {
            logRejected(item.kind, 400)
            dao.deleteById(item.id)
            deleted++
            continue
          }
        }

      when (outcome) {
        is OutboxSendResult.Ok -> {
          dao.deleteById(item.id)
          sent++
          deleted++
          if (hadFailure.compareAndSet(true, false)) {
            _recoveryEvents.value = _recoveryEvents.value + 1L
          }
        }
        is OutboxSendResult.PermanentError -> {
          logRejected(item.kind, outcome.httpStatus)
          dao.deleteById(item.id)
          deleted++
        }
        is OutboxSendResult.Unauthorized -> {
          hadFailure.set(true)
          return OutboxFlushResult(sent = sent, deleted = deleted, stoppedBy = "http_401")
        }
        is OutboxSendResult.RetryableError -> {
          hadFailure.set(true)
          val nextAttempts = item.attempts + 1
          val nextTryAt = stepNow + backoffMsForAttempt(nextAttempts)
          dao.updateAttempt(item.id, nextAttempts, nextTryAt, outcome.reason)
          return OutboxFlushResult(sent = sent, deleted = deleted, stoppedBy = outcome.reason)
        }
      }
    }

    return OutboxFlushResult(sent = sent, deleted = deleted, stoppedBy = null)
  }

  private fun logRejected(kind: String, httpStatus: Int) {
    runCatching { Log.w(TAG, "Dropping $kind copy after HTTP $httpStatus") }
  }
}

/**
 * WorkManager periodic job (unique name "rivia_outbox_flush", every 15 minutes, requires network) so queued copies
 * still flush even while the app is closed.
 */
class OutboxFlushWorker(
  appContext: Context,
  params: WorkerParameters,
) : CoroutineWorker(appContext, params) {
  override suspend fun doWork(): Result {
    TabletOutbox.getInstance(applicationContext).flush()
    return Result.success()
  }

  companion object {
    const val UNIQUE_WORK_NAME = "rivia_outbox_flush"

    fun schedule(context: Context) {
      runCatching {
        val constraints =
          Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val request =
          PeriodicWorkRequestBuilder<OutboxFlushWorker>(15, TimeUnit.MINUTES)
            .setConstraints(constraints)
            .build()
        WorkManager.getInstance(context.applicationContext)
          .enqueueUniquePeriodicWork(
            UNIQUE_WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            request,
          )
      }
    }
  }
}
