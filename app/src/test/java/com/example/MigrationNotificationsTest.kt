package com.example

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.ChatEntity
import com.example.data.MessageEntity
import com.example.data.RiviaDatabase
import com.example.notifications.NotificationRetention
import com.example.notifications.RecentNotificationsPlugin
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Room migration 14 -> 15 (messages.afterNotifications) and 24-hour shrink with a fake clock.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MigrationNotificationsTest {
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
  fun migration14To15_addsAfterNotificationsDefaultFalse_andWorksThroughObserveMessages() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val name = "migration-14-15.db"
    context.deleteDatabase(name)

    val schema =
      JSONObject(
        File(System.getProperty("user.dir"), "schemas/com.example.data.RiviaDatabase/14.json")
          .readText()
      ).getJSONObject("database")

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

    insertSchemaRow(
      raw,
      byName.getValue("chats"),
      mapOf("id" to "c-14", "title" to "Before v97", "runSettingsJson" to "{}"),
    )
    insertSchemaRow(
      raw,
      byName.getValue("messages"),
      mapOf(
        "id" to "m-14",
        "chatId" to "c-14",
        "role" to "assistant",
        "content" to "Existing v14 reply",
        "rawStepsJson" to "[]",
        "status" to "completed",
        "createdAt" to 1000L,
      ),
    )
    raw.version = 14
    raw.close()

    val db =
      Room.databaseBuilder(context, RiviaDatabase::class.java, name)
        .addMigrations(RiviaDatabase.MIGRATION_14_15)
        .allowMainThreadQueries()
        .build()
    try {
      val dao = db.riviaDao()
      val existing = runBlocking { dao.getMessagesForChat("c-14") }
      assertEquals(1, existing.size)
      assertEquals("Existing v14 reply", existing.single().content)
      assertFalse("Existing messages must default afterNotifications=false", existing.single().afterNotifications)

      runBlocking {
        dao.insertMessage(
          MessageEntity(
            id = "m-15-notif",
            chatId = "c-14",
            role = "assistant",
            content = "You got two texts from Alice.",
            createdAt = 2000L,
            afterNotifications = true,
          )
        )
      }

      val all = runBlocking { dao.getMessagesForChat("c-14") }.associateBy { it.id }
      assertFalse(all.getValue("m-14").afterNotifications)
      assertTrue(all.getValue("m-15-notif").afterNotifications)

      val observed = runBlocking { dao.observeMessagesForChat("c-14").first() }.associateBy { it.id }
      assertFalse(observed.getValue("m-14").afterNotifications)
      assertTrue(
        "observeMessagesForChat must select afterNotifications",
        observed.getValue("m-15-notif").afterNotifications,
      )
    } finally {
      db.close()
      context.deleteDatabase(name)
    }
  }

  @Test
  fun twentyFourHourShrink_withFakeClock_replacesOldNotificationReplyAndClearsThoughtSummary() =
    runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val db =
        Room.inMemoryDatabaseBuilder(context, RiviaDatabase::class.java)
          .allowMainThreadQueries()
          .build()
      try {
        val dao = db.riviaDao()
        val t0 = 1_765_000_000_000L
        val hourMs = 60L * 60L * 1000L

        dao.insertChat(
          ChatEntity(
            id = "chat-shrink",
            title = "Notifications chat",
            createdAt = t0,
            updatedAt = t0,
            runSettingsJson = "{}",
          )
        )

        val stepsWithReplyAndThought =
          JSONArray()
            .put(
              JSONObject()
                .put("type", "function_call")
                .put("id", "c-1")
                .put("name", RecentNotificationsPlugin.TOOL_NAME)
                .put("arguments", JSONObject().put("hours", 12))
            )
            .put(NotificationRetention.buildSanitizedResultStep("c-1", 2))
            .put(
              JSONObject()
                .put("type", "model_output")
                .put(
                  "content",
                  JSONArray()
                    .put(JSONObject().put("type", "thought_summary").put("text", "Summarizing Alice's text"))
                    .put(JSONObject().put("type", "text").put("text", "Alice said meet at 7."))
                )
            )
            .toString()

        dao.insertMessages(
          listOf(
            MessageEntity(
              id = "m-notif-old",
              chatId = "chat-shrink",
              role = "assistant",
              content = "Alice said meet at 7.",
              thoughtSummary = "Summarizing Alice's text",
              rawStepsJson = stepsWithReplyAndThought,
              createdAt = t0,
              afterNotifications = true,
            ),
            MessageEntity(
              id = "m-notif-fresh",
              chatId = "chat-shrink",
              role = "assistant",
              content = "Still under 24 hours.",
              thoughtSummary = "Fresh thought",
              createdAt = t0 + 2 * hourMs,
              afterNotifications = true,
            ),
            MessageEntity(
              id = "m-normal-old",
              chatId = "chat-shrink",
              role = "assistant",
              content = "Regular reply stays forever.",
              thoughtSummary = "Regular thought",
              createdAt = t0,
              afterNotifications = false,
            ),
          )
        )

        // At 23 h 59 m: nothing shrinks yet
        assertEquals(0, NotificationRetention.shrinkExpiredNotificationReplies(dao, nowMs = t0 + 24 * hourMs - 60_000L))
        assertEquals("Alice said meet at 7.", dao.getMessageById("m-notif-old")!!.content)

        // At 24 h: ONLY m-notif-old shrinks
        assertEquals(1, NotificationRetention.shrinkExpiredNotificationReplies(dao, nowMs = t0 + 24 * hourMs))
        val shrunkOld = dao.getMessageById("m-notif-old")!!
        assertEquals(NotificationRetention.NOTIFICATION_REPLY_NOTE, shrunkOld.content)
        assertEquals("", shrunkOld.thoughtSummary)
        assertFalse("rawStepsJson must not retain reply text after shrink", shrunkOld.rawStepsJson.contains("Alice said meet at 7."))
        assertFalse("rawStepsJson must not retain thought summary after shrink", shrunkOld.rawStepsJson.contains("Summarizing Alice"))
        assertTrue("rawStepsJson keeps function_call args", shrunkOld.rawStepsJson.contains("recent_notifications"))
        // the placeholder is nested as a JSON string inside the result text, so its quotes are escaped on disk
        assertTrue(
          "rawStepsJson keeps kept:false placeholder",
          shrunkOld.rawStepsJson.contains("kept\\\":false") || shrunkOld.rawStepsJson.contains("\"kept\":false"),
        )

        // Fresh notification reply (< 24 h) and normal old reply (afterNotifications = false) stay untouched
        val stillFresh = dao.getMessageById("m-notif-fresh")!!
        assertEquals("Still under 24 hours.", stillFresh.content)
        assertEquals("Fresh thought", stillFresh.thoughtSummary)

        val stillNormal = dao.getMessageById("m-normal-old")!!
        assertEquals("Regular reply stays forever.", stillNormal.content)
        assertEquals("Regular thought", stillNormal.thoughtSummary)

        // Idempotent when called again
        assertEquals(0, NotificationRetention.shrinkExpiredNotificationReplies(dao, nowMs = t0 + 24 * hourMs + 1000L))
      } finally {
        db.close()
      }
    }
}
