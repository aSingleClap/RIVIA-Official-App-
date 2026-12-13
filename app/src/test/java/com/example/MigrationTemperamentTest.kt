package com.example

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.MessageEntity
import com.example.data.RiviaDatabase
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Dec 6 (Jordan: "Keep each orb's temperament from its own reply"): database 10 -> 11 adds messages.temperament;
 * Dec 6 (Jordan: "Let's give rivia the ability you see my screen and images"): 11 -> 12 adds messages.imagePaths.
 * Dec 6 (Jordan: "Get rid of zones"): 12 -> 13 drops the Zones and leave-by alarm tables.
 * Builds a real version-10 database from the exported schema (app/schemas/.../10.json) with a chat and a reply in it,
 * then lets Room open it at version 11 the way the phone will: Room runs MIGRATION_10_11 and checks every table against
 * the app's entities, so a wrong migration fails here instead of on the phone. The old reply is kept, with no
 * temperament; a new reply keeps its own.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MigrationTemperamentTest {
  private fun insertRow(db: SQLiteDatabase, entity: JSONObject, values: Map<String, Any?>) {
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
  fun version10DatabaseOpensAt11_keepingEveryReply() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val name = "migration-10-11.db"
    context.deleteDatabase(name)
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
    insertRow(raw, byName.getValue("chats"), mapOf("id" to "chat-1", "title" to "Before the update", "runSettingsJson" to "{}"))
    insertRow(
      raw, byName.getValue("messages"),
      mapOf("id" to "m-old", "chatId" to "chat-1", "role" to "assistant", "content" to "An older reply", "rawStepsJson" to "[]",
        "status" to "completed", "createdAt" to 1000L),
    )
    raw.version = 10
    raw.close()

    val db =
      Room.databaseBuilder(context, RiviaDatabase::class.java, name)
        .addMigrations(
          RiviaDatabase.MIGRATION_10_11,
          RiviaDatabase.MIGRATION_11_12,
          RiviaDatabase.MIGRATION_12_13,
          RiviaDatabase.MIGRATION_13_14,
          RiviaDatabase.MIGRATION_14_15,
        )
        .allowMainThreadQueries()
        .build()
    try {
      val dao = db.riviaDao()
      val before = runBlocking { dao.getMessagesForChat("chat-1") }
      assertEquals("the older reply is still there", listOf("An older reply"), before.map { it.content })
      assertNull("an older reply has no temperament (its orb shows neutral)", before.single().temperament)
      assertEquals("and no photos (Dec 6, database 12)", "", before.single().imagePaths)
      val tables = mutableSetOf<String>()
      db.openHelper.readableDatabase.query("SELECT name FROM sqlite_master WHERE type = 'table'").use { c ->
        while (c.moveToNext()) tables += c.getString(0)
      }
      for (gone in listOf("schedule_alerts", "zone_configs", "zone_events", "pending_arrival_calls")) {
        assertFalse("Dec 6: $gone went with Zones (database 13)", gone in tables)
      }
      assertTrue("chats and messages are kept", "chats" in tables && "messages" in tables)

      runBlocking {
        dao.insertMessage(
          MessageEntity(id = "m-new", chatId = "chat-1", role = "assistant", content = "A crisp one", temperament = 0.8f,
            createdAt = 2000L)
        )
      }
      val after = runBlocking { dao.getMessagesForChat("chat-1") }.associateBy { it.id }
      assertEquals("a new reply keeps its own temperament", 0.8f, after.getValue("m-new").temperament!!, 1e-6f)

      // Dec 6: the chat screen reads messages through observeMessagesForChat, which names its columns one by one (it
      // skips the stored tool steps). It left temperament out before, so every orb in the chat showed neutral; this
      // checks the chat screen's own query gets each reply's temperament and each message's photos.
      runBlocking {
        dao.insertMessage(
          MessageEntity(id = "m-photo", chatId = "chat-1", role = "user", content = "", imagePaths = "/a.jpg\n/b.jpg",
            createdAt = 3000L)
        )
      }
      val shown = runBlocking { dao.observeMessagesForChat("chat-1").first() }.associateBy { it.id }
      assertEquals("the chat screen sees the reply's temperament", 0.8f, shown.getValue("m-new").temperament!!, 1e-6f)
      assertNull(shown.getValue("m-old").temperament)
      assertEquals("the chat screen sees the photos", "/a.jpg\n/b.jpg", shown.getValue("m-photo").imagePaths)
    } finally {
      db.close()
      context.deleteDatabase(name)
    }
  }
}
