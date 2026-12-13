package com.example

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.OutboxDao
import com.example.data.OutboxItem
import com.example.data.RiviaDatabase
import com.example.network.OutboxSendResult
import com.example.network.OutboxSender
import com.example.network.TabletAppraisalClient
import com.example.network.TabletOutbox
import com.example.network.TabletTrustClient
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// Refactor piece 5, pass 1: persistent tablet outbox for words, reply and photo copies, plus Room migration 13 -> 14.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TabletOutboxTest {
  private val serverUrl = "https://mcp.rivia.observer/rivia/v1/mcp"
  private val appToken = "test-app-token"

  private class InMemoryOutboxDao : OutboxDao {
    private var nextId = 1L
    val rows = mutableListOf<OutboxItem>()
    private val countFlow = MutableStateFlow(0)

    private fun syncCount() {
      countFlow.value = rows.size
    }

    override suspend fun insert(item: OutboxItem): Long {
      val id = if (item.id == 0L) nextId++ else item.id
      rows.removeAll { it.id == id }
      rows.add(item.copy(id = id))
      syncCount()
      return id
    }

    override suspend fun getDueOldestFirst(nowMs: Long): List<OutboxItem> =
      rows.filter { it.nextTryAtMs <= nowMs }.sortedWith(compareBy<OutboxItem> { it.createdAtMs }.thenBy { it.id })

    override suspend fun deleteById(id: Long) {
      rows.removeAll { it.id == id }
      syncCount()
    }

    override suspend fun updateAttempt(id: Long, attempts: Int, nextTryAtMs: Long, lastError: String?) {
      val idx = rows.indexOfFirst { it.id == id }
      if (idx >= 0) {
        rows[idx] = rows[idx].copy(attempts = attempts, nextTryAtMs = nextTryAtMs, lastError = lastError)
      }
    }

    override suspend fun count(): Int = rows.size

    override fun observeCount(): Flow<Int> = countFlow

    override suspend fun deleteOlderThan(cutoffMs: Long): Int {
      val before = rows.size
      rows.removeAll { it.createdAtMs < cutoffMs }
      syncCount()
      return before - rows.size
    }

    override suspend fun oldestImageIds(limit: Int): List<Long> =
      rows
        .filter { it.kind == TabletOutbox.KIND_IMAGE }
        .sortedWith(compareBy<OutboxItem> { it.createdAtMs }.thenBy { it.id })
        .take(limit)
        .map { it.id }

    override suspend fun oldestIds(limit: Int): List<Long> =
      rows
        .sortedWith(compareBy<OutboxItem> { it.createdAtMs }.thenBy { it.id })
        .take(limit)
        .map { it.id }
  }

  private class FakeSender(
    var onWords: (String) -> OutboxSendResult = { OutboxSendResult.Ok(200) },
    var onReply: (String) -> OutboxSendResult = { OutboxSendResult.Ok(200) },
    var onImage: (String, String?, Long, File) -> OutboxSendResult = { _, _, _, _ -> OutboxSendResult.Ok(200) },
    var onNotificationsNote: (String) -> OutboxSendResult = { OutboxSendResult.Ok(200) },
  ) : OutboxSender {
    val sentWords = mutableListOf<String>()
    val sentReplies = mutableListOf<String>()
    val sentImages = mutableListOf<String>()
    val sentNotificationsNotes = mutableListOf<String>()
    val order = mutableListOf<String>()

    override suspend fun sendWords(serverUrl: String, appToken: String, bodyJson: String): OutboxSendResult {
      sentWords.add(bodyJson)
      order.add("words:" + JSONObject(bodyJson).optString("message_id"))
      return onWords(bodyJson)
    }

    override suspend fun sendReply(serverUrl: String, appToken: String, bodyJson: String): OutboxSendResult {
      sentReplies.add(bodyJson)
      order.add("reply:" + JSONObject(bodyJson).optString("message_id"))
      return onReply(bodyJson)
    }

    override suspend fun sendImage(
      serverUrl: String,
      appToken: String,
      messageId: String,
      chatId: String?,
      atMs: Long,
      file: File,
    ): OutboxSendResult {
      sentImages.add(file.path)
      order.add("image:$messageId")
      return onImage(messageId, chatId, atMs, file)
    }

    override suspend fun sendNotificationsNote(
      serverUrl: String,
      appToken: String,
      bodyJson: String,
    ): OutboxSendResult {
      sentNotificationsNotes.add(bodyJson)
      order.add("notifications_note:" + JSONObject(bodyJson).optInt("count", -1))
      return onNotificationsNote(bodyJson)
    }
  }

  private fun buildOutbox(
    dao: OutboxDao,
    sender: OutboxSender,
    clock: () -> Long,
    fileExists: (String) -> Boolean = { true },
  ): TabletOutbox =
    TabletOutbox(
      dao = dao,
      credentials = { serverUrl to appToken },
      sender = sender,
      clock = clock,
      ioDispatcher = Dispatchers.Unconfined,
      autoFlushOnEnqueue = false,
      fileExists = fileExists,
    )

  @Test
  fun enqueueAndSuccess_deletesItems() = runBlocking {
    var now = 1_000_000L
    val dao = InMemoryOutboxDao()
    val sender = FakeSender()
    val outbox = buildOutbox(dao, sender, { now })

    val wordsBody = TabletTrustClient.wordsBody("m-1", "hello", null, now, null, "c-1").toString()
    val replyBody = TabletAppraisalClient.replyBody("m-2", "hi there", now + 10, false, "c-1").toString()
    val imageBody = TabletOutbox.imageBody("/tmp/pic.jpg", "c-1", now + 20).toString()

    outbox.enqueue(TabletOutbox.KIND_WORDS, "m-1", "c-1", wordsBody)
    now += 10
    outbox.enqueue(TabletOutbox.KIND_REPLY, "m-2", "c-1", replyBody)
    now += 10
    outbox.enqueue(TabletOutbox.KIND_IMAGE, "m-3", "c-1", imageBody)
    assertEquals(3, dao.count())

    val res = outbox.flush()
    assertEquals(3, res.sent)
    assertEquals(0, dao.count())
    assertEquals(listOf("words:m-1", "reply:m-2", "image:m-3"), sender.order)
  }

  @Test
  fun server5xxAndRetryables_keepItemWithBackoffSchedule() = runBlocking {
    var now = 10_000_000L
    val dao = InMemoryOutboxDao()
    val responses =
      ArrayDeque(
        listOf(
          TabletOutbox.classifyHttpStatus(500),
          TabletOutbox.classifyHttpStatus(503),
          TabletOutbox.classifyHttpStatus(408),
          TabletOutbox.classifyHttpStatus(429),
          OutboxSendResult.RetryableError("network_error"),
          OutboxSendResult.RetryableError("timeout"),
        )
      )
    val sender = FakeSender(onWords = { responses.removeFirst() })
    val outbox = buildOutbox(dao, sender, { now })

    outbox.enqueue(
      TabletOutbox.KIND_WORDS,
      "m-retry",
      null,
      TabletTrustClient.wordsBody("m-retry", "still here", null, now, null).toString(),
    )

    val expectedBackoffs = listOf(30_000L, 60_000L, 120_000L, 300_000L, 900_000L, 900_000L)
    for ((idx, expectedDelay) in expectedBackoffs.withIndex()) {
      outbox.flush()
      assertEquals(1, dao.count())
      val row = dao.rows.single()
      assertEquals(idx + 1, row.attempts)
      assertEquals(now + expectedDelay, row.nextTryAtMs)

      // Before backoff expires, flush should not re-attempt the item.
      val callsBefore = sender.sentWords.size
      now += expectedDelay - 1L
      outbox.flush()
      assertEquals(callsBefore, sender.sentWords.size)

      // Once due, next flush tries again.
      now += 1L
    }
  }

  @Test
  fun http401_keepsEverythingAndStopsRun() = runBlocking {
    var now = 5_000_000L
    val dao = InMemoryOutboxDao()
    val sender = FakeSender(onWords = { TabletOutbox.classifyHttpStatus(401) })
    val outbox = buildOutbox(dao, sender, { now })

    outbox.enqueue(
      TabletOutbox.KIND_WORDS,
      "m-1",
      null,
      TabletTrustClient.wordsBody("m-1", "first", null, now, null).toString(),
    )
    now += 100
    outbox.enqueue(
      TabletOutbox.KIND_WORDS,
      "m-2",
      null,
      TabletTrustClient.wordsBody("m-2", "second", null, now, null).toString(),
    )

    val res = outbox.flush()
    assertEquals("http_401", res.stoppedBy)
    assertEquals(1, sender.sentWords.size)
    assertEquals(2, dao.count())
    assertTrue(dao.rows.all { it.attempts == 0 && it.nextTryAtMs == 0L })
  }

  @Test
  fun permanent4xx_deletesItemAndContinues() = runBlocking {
    var now = 5_000_000L
    val dao = InMemoryOutboxDao()
    val codes = ArrayDeque(listOf(400, 404, 422, 200))
    val sender = FakeSender(onWords = { TabletOutbox.classifyHttpStatus(codes.removeFirst()) })
    val outbox = buildOutbox(dao, sender, { now })

    for (i in 1..4) {
      outbox.enqueue(
        TabletOutbox.KIND_WORDS,
        "m-$i",
        null,
        TabletTrustClient.wordsBody("m-$i", "msg $i", null, now, null).toString(),
      )
      now += 10
    }

    val res = outbox.flush()
    assertEquals(1, res.sent)
    assertEquals(4, res.deleted)
    assertEquals(0, dao.count())
    assertEquals(4, sender.sentWords.size)
  }

  @Test
  fun threeDayExpiry_deletesOldItemsUnsent() = runBlocking {
    var now = 10_000_000_000L
    val dao = InMemoryOutboxDao()
    val sender = FakeSender()
    val outbox = buildOutbox(dao, sender, { now })

    outbox.enqueue(
      TabletOutbox.KIND_WORDS,
      "m-old",
      null,
      TabletTrustClient.wordsBody("m-old", "old", null, now, null).toString(),
    )
    now += TabletOutbox.MAX_AGE_MS + 1_000L
    outbox.enqueue(
      TabletOutbox.KIND_WORDS,
      "m-fresh",
      null,
      TabletTrustClient.wordsBody("m-fresh", "fresh", null, now, null).toString(),
    )

    outbox.flush()
    assertEquals(0, dao.count())
    assertEquals(listOf("words:m-fresh"), sender.order)
  }

  @Test
  fun missingImageFile_isDeletedWithoutSending() = runBlocking {
    var now = 2_000_000L
    val dao = InMemoryOutboxDao()
    val existing = setOf("/tmp/exists.jpg")
    val sender = FakeSender()
    val outbox = buildOutbox(dao, sender, { now }, fileExists = { it in existing })

    outbox.enqueue(
      TabletOutbox.KIND_IMAGE,
      "m-gone",
      "c-1",
      TabletOutbox.imageBody("/tmp/missing.jpg", "c-1", now).toString(),
    )
    now += 10
    outbox.enqueue(
      TabletOutbox.KIND_IMAGE,
      "m-ok",
      "c-1",
      TabletOutbox.imageBody("/tmp/exists.jpg", "c-1", now).toString(),
    )

    val res = outbox.flush()
    assertEquals(1, res.sent)
    assertEquals(2, res.deleted)
    assertEquals(0, dao.count())
    assertEquals(listOf("/tmp/exists.jpg"), sender.sentImages)
  }

  @Test
  fun orderIsKept_whenFirstItemFailsThenRecovers() = runBlocking {
    var now = 3_000_000L
    val dao = InMemoryOutboxDao()
    var failFirst = true
    val sender =
      FakeSender(
        onWords = {
          if (failFirst) {
            failFirst = false
            TabletOutbox.classifyHttpStatus(503)
          } else {
            OutboxSendResult.Ok(200)
          }
        }
      )
    val outbox = buildOutbox(dao, sender, { now })

    for (i in 1..3) {
      outbox.enqueue(
        TabletOutbox.KIND_WORDS,
        "m-$i",
        null,
        TabletTrustClient.wordsBody("m-$i", "msg $i", null, now, null).toString(),
      )
      now += 10
    }

    // First flush stops on m-1's 503; m-2 and m-3 are not attempted yet.
    outbox.flush()
    assertEquals(listOf("words:m-1"), sender.order)
    assertEquals(3, dao.count())
    assertEquals(0L, outbox.recoveryEvents.value)

    // After backoff passes, all three send in original order and recovery is signaled.
    now += 30_000L
    outbox.flush()
    assertEquals(0, dao.count())
    assertEquals(listOf("words:m-1", "words:m-1", "words:m-2", "words:m-3"), sender.order)
    assertEquals(1L, outbox.recoveryEvents.value)
  }

  @Test
  fun capAt500_dropsOldestImagesFirstThenOldestItems() = runBlocking {
    var now = 1_000_000L
    val dao = InMemoryOutboxDao()
    val sender = FakeSender()
    val outbox = buildOutbox(dao, sender, { now })

    // Insert 2 images and 498 words (500 total), with images newer than the oldest words to prove images go first.
    outbox.enqueue(TabletOutbox.KIND_WORDS, "w-oldest", null, "{}")
    now += 10
    outbox.enqueue(TabletOutbox.KIND_IMAGE, "img-1", null, TabletOutbox.imageBody("/a.jpg", null, now).toString())
    now += 10
    outbox.enqueue(TabletOutbox.KIND_IMAGE, "img-2", null, TabletOutbox.imageBody("/b.jpg", null, now).toString())
    now += 10
    for (i in 1..497) {
      outbox.enqueue(TabletOutbox.KIND_WORDS, "w-$i", null, "{}")
      now += 1
    }
    assertEquals(500, dao.count())

    // 501st item drops oldest image (img-1), keeping w-oldest and img-2.
    outbox.enqueue(TabletOutbox.KIND_WORDS, "w-extra-1", null, "{}")
    assertEquals(500, dao.count())
    assertFalse(dao.rows.any { it.messageId == "img-1" })
    assertTrue(dao.rows.any { it.messageId == "img-2" })
    assertTrue(dao.rows.any { it.messageId == "w-oldest" })

    // 502nd item drops remaining image (img-2), still keeping w-oldest.
    now += 1
    outbox.enqueue(TabletOutbox.KIND_WORDS, "w-extra-2", null, "{}")
    assertEquals(500, dao.count())
    assertFalse(dao.rows.any { it.kind == TabletOutbox.KIND_IMAGE })
    assertTrue(dao.rows.any { it.messageId == "w-oldest" })

    // 503rd item has no images left, so it drops the oldest item (w-oldest).
    now += 1
    outbox.enqueue(TabletOutbox.KIND_WORDS, "w-extra-3", null, "{}")
    assertEquals(500, dao.count())
    assertFalse(dao.rows.any { it.messageId == "w-oldest" })
    assertTrue(dao.rows.any { it.messageId == "w-extra-3" })
  }

  @Test
  fun wordsCopy_keepsOriginalSentAtOnLateSend() = runBlocking {
    val originalSentAt = 1_765_000_000_000L
    var now = originalSentAt
    val dao = InMemoryOutboxDao()
    var online = false
    val sender =
      FakeSender(
        onWords = { if (online) OutboxSendResult.Ok(200) else OutboxSendResult.RetryableError("network_error") }
      )
    val outbox = buildOutbox(dao, sender, { now })

    val body = TabletTrustClient.wordsBody("m-late", "sent earlier", "her reply", originalSentAt, originalSentAt - 5000L, "chat-1")
    outbox.enqueue(TabletOutbox.KIND_WORDS, "m-late", "chat-1", body.toString())

    // Fails immediately while offline.
    outbox.flush()
    assertEquals(1, dao.count())

    // Tablet comes back 2 hours later.
    now += 2L * 60L * 60L * 1000L
    online = true
    outbox.flush()

    assertEquals(0, dao.count())
    val sentJson = JSONObject(sender.sentWords.last())
    assertEquals(originalSentAt, sentJson.getLong("sent_at"))
    assertEquals("m-late", sentJson.getString("message_id"))
  }

  private fun insertSchemaRow(db: SQLiteDatabase, entity: JSONObject, values: Map<String, Any?>) {
    val cv = ContentValues()
    val fields = entity.getJSONArray("fields")
    for (k in 0 until fields.length()) {
      val f = fields.getJSONObject(k)
      val col = f.getString("columnName")
      if (values.containsKey(col)) {
        when (val v = values[col]) {
          null -> cv.putNull(col)
          is String -> cv.put(col, v)
          is Int -> cv.put(col, v)
          is Long -> cv.put(col, v)
          is Double -> cv.put(col, v)
          else -> cv.put(col, v.toString())
        }
      } else if (f.optBoolean("notNull", false) && !f.has("defaultValue")) {
        when (f.getString("affinity")) {
          "INTEGER" -> cv.put(col, 0)
          "REAL" -> cv.put(col, 0.0)
          else -> cv.put(col, "")
        }
      }
    }
    db.insertOrThrow(entity.getString("tableName"), null, cv)
  }

  @Test
  fun migration13To14_createsOnlyOutboxTable_andWorksWithRoom() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val name = "migration-13-14.db"
    context.deleteDatabase(name)

    // Build a real version-13 database from exported 10.json + migrations 10->11->12->13.
    val schema =
      JSONObject(File(System.getProperty("user.dir"), "schemas/com.example.data.RiviaDatabase/10.json").readText())
        .getJSONObject("database")
    val path = context.getDatabasePath(name).apply { parentFile?.mkdirs() }
    val raw = SQLiteDatabase.openOrCreateDatabase(path, null)
    val entities = schema.getJSONArray("entities")
    val byName = mutableMapOf<String, JSONObject>()
    for (i in 0 until entities.length()) {
      val e = entities.getJSONObject(i)
      val table = e.getString("tableName")
      byName[table] = e
      raw.execSQL(e.getString("createSql").replace("\${TABLE_NAME}", table))
      val indices = e.optJSONArray("indices")
      if (indices != null) {
        for (k in 0 until indices.length()) {
          raw.execSQL(indices.getJSONObject(k).getString("createSql").replace("\${TABLE_NAME}", table))
        }
      }
    }
    val setup = schema.getJSONArray("setupQueries")
    for (k in 0 until setup.length()) raw.execSQL(setup.getString(k))
    insertSchemaRow(raw, byName.getValue("chats"), mapOf("id" to "c-13", "title" to "Existing chat", "runSettingsJson" to "{}"))
    insertSchemaRow(
      raw,
      byName.getValue("messages"),
      mapOf(
        "id" to "m-13",
        "chatId" to "c-13",
        "role" to "user",
        "content" to "Keep me",
        "rawStepsJson" to "[]",
        "status" to "completed",
        "createdAt" to 1000L,
      ),
    )
    // Bring raw DB from 10 to 13.
    raw.execSQL("ALTER TABLE `messages` ADD COLUMN `temperament` REAL")
    raw.execSQL("ALTER TABLE `messages` ADD COLUMN `imagePaths` TEXT NOT NULL DEFAULT ''")
    raw.execSQL("DROP TABLE IF EXISTS `schedule_alerts`")
    raw.execSQL("DROP TABLE IF EXISTS `zone_configs`")
    raw.execSQL("DROP TABLE IF EXISTS `zone_events`")
    raw.execSQL("DROP TABLE IF EXISTS `pending_arrival_calls`")
    raw.version = 13

    val tablesBefore = mutableSetOf<String>()
    raw.rawQuery("SELECT name FROM sqlite_master WHERE type = 'table'", null).use { c ->
      while (c.moveToNext()) tablesBefore += c.getString(0)
    }
    raw.close()
    assertFalse("tablet_outbox does not exist at v13", "tablet_outbox" in tablesBefore)

    // Open at v14 using only MIGRATION_13_14; Room validates every table and index against the v14 entities.
    val db =
      Room.databaseBuilder(context, RiviaDatabase::class.java, name)
        .addMigrations(RiviaDatabase.MIGRATION_13_14, RiviaDatabase.MIGRATION_14_15)
        .allowMainThreadQueries()
        .build()
    try {
      val tablesAfter = mutableSetOf<String>()
      db.openHelper.readableDatabase.query("SELECT name FROM sqlite_master WHERE type = 'table'").use { c ->
        while (c.moveToNext()) tablesAfter += c.getString(0)
      }
      val systemTables = setOf("android_metadata", "sqlite_sequence", "room_master_table")
      assertEquals((tablesBefore - systemTables) + "tablet_outbox", tablesAfter - systemTables)

      // Existing data untouched.
      val msgs = runBlocking { db.riviaDao().getMessagesForChat("c-13") }
      assertEquals(listOf("Keep me"), msgs.map { it.content })

      // New OutboxDao works end-to-end.
      val outboxDao = db.outboxDao()
      runBlocking {
        val id =
          outboxDao.insert(
            OutboxItem(
              kind = TabletOutbox.KIND_WORDS,
              messageId = "m-1",
              chatId = "c-13",
              bodyJson = """{"message_id":"m-1","text":"hi"}""",
              createdAtMs = 5000L,
            )
          )
        assertEquals(1, outboxDao.count())
        val due = outboxDao.getDueOldestFirst(6000L)
        assertEquals(1, due.size)
        assertEquals(id, due.single().id)
        outboxDao.updateAttempt(id, 1, 36_000L, "http_500")
        assertTrue(outboxDao.getDueOldestFirst(10_000L).isEmpty())
        assertEquals(1, outboxDao.getDueOldestFirst(36_000L).size)
        outboxDao.deleteById(id)
        assertEquals(0, outboxDao.count())
      }
    } finally {
      db.close()
      context.deleteDatabase(name)
    }
  }
}
