package com.example

import android.app.Notification
import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import com.example.data.MessageEntity
import com.example.data.OutboxDao
import com.example.data.OutboxItem
import com.example.network.OutboxSendResult
import com.example.network.OutboxSender
import com.example.network.TabletAppraisalClient
import com.example.network.TabletAppsClient
import com.example.network.TabletOutbox
import com.example.network.TabletTrustClient
import com.example.notifications.CapturedNotification
import com.example.notifications.NotificationBuffer
import com.example.notifications.NotificationFilterSettings
import com.example.notifications.NotificationFilterStore
import com.example.notifications.NotificationIngest
import com.example.notifications.NotificationMask
import com.example.notifications.NotificationRetention
import com.example.notifications.NotificationSeenStore
import com.example.notifications.RecentNotificationsPlugin
import com.example.notifications.SeenAppInfo
import com.example.plugin.PluginRegistry
import com.example.ui.screens.NotificationsScreenHelpers
import com.example.ui.screens.ReplyCopyState
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class NotificationsForRiviaTest {
  private fun findMainDir(): File {
    val base = File(System.getProperty("user.dir") ?: ".")
    return listOf(File(base, "src/main"), File(base, "app/src/main"))
      .first { it.isDirectory }
  }

  // -------------------------------------------------------------------------
  // 1. Read-only source guard + Manifest permission check
  // -------------------------------------------------------------------------

  @Test
  fun notificationsPackage_isStrictlyReadOnly_andNeverLogs() {
    val notifDir = File(findMainDir(), "java/com/example/notifications")
    assertTrue("Missing com.example.notifications folder", notifDir.isDirectory)
    val files = notifDir.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
    assertTrue("Expected source files in com.example.notifications", files.isNotEmpty())

    val forbidden =
      listOf(
        "cancelNotification",
        "snoozeNotification",
        "setNotificationsShown",
        "actionIntent",
        "contentIntent",
        "deleteIntent",
        "PendingIntent",
        "RemoteInput",
        "android.util.Log",
      )

    val hits = mutableListOf<String>()
    for (file in files) {
      val text = file.readText(Charsets.UTF_8)
      for (token in forbidden) {
        if (text.contains(token)) {
          hits.add("${file.name}: contains forbidden \"$token\"")
        }
      }
    }
    assertEquals("Read-only violation in com.example.notifications", emptyList<String>(), hits)
  }

  @Test
  fun manifest_declaresNotificationListenerOnly_andNoQueryAllPackages() {
    val manifest = File(findMainDir(), "AndroidManifest.xml").readText(Charsets.UTF_8)
    assertTrue(manifest.contains(".notifications.RiviaNotificationListener"))
    assertTrue(manifest.contains("android.permission.BIND_NOTIFICATION_LISTENER_SERVICE"))
    assertTrue(manifest.contains("android.service.notification.NotificationListenerService"))
    assertFalse("Must never request QUERY_ALL_PACKAGES", manifest.contains("QUERY_ALL_PACKAGES"))
  }

  // -------------------------------------------------------------------------
  // 2. Masking (exact port of tablet/apps/gmail/gmail_app.py mask_secrets)
  // -------------------------------------------------------------------------

  @Test
  fun notificationMask_matchesGmailMaskSecretsRulesAndExamples() {
    val m = NotificationMask::mask
    // 6-digit verification code
    assertEquals("Your code is ####", m("Your code is 482910"))
    // Years, amounts, times, ISO dates, D-M-Y dates, and short numbers stay readable
    assertEquals("Invoice 2026-12 for $1500", m("Invoice 2026-12 for $1500"))
    assertEquals(
      "Meet at 3:00 on 2026-12-11, total 1500, room 204",
      m("Meet at 3:00 on 2026-12-11, total 1500, room 204"),
    )
    assertEquals("Due on 11-12-2026 at 9:30", m("Due on 11-12-2026 at 9:30"))
    // Card numbers with spaces or dashes and 8+ digit runs
    assertEquals("Card #### on file", m("Card 4111 1111 1111 1111 on file"))
    assertEquals("Card ####.", m("Card 4111-1111-1111-1111."))
    assertEquals("acct #### ok", m("acct 12345678 ok"))
    // 4-5 digit runs after code/pin/passcode/otp/verification/security code within 20 chars
    assertEquals("PIN: ####", m("PIN: 4821"))
    assertEquals(
      "Your verification number is #### today",
      m("Your verification number is 48213 today"),
    )
    assertEquals("security code - ####", m("security code - 9981"))
    assertEquals("OTP #### expires", m("OTP 4821 expires"))
    assertEquals("passcode: ####", m("passcode: 12345"))
    assertEquals("code is ####", m("code is 1234"))
    // Unrelated 4-digit numbers, word fragments, and empty/null
    assertEquals("Open at 4821 Main St", m("Open at 4821 Main St"))
    assertEquals("pinned 4821", m("pinned 4821"))
    assertEquals("", m(""))
    assertEquals("", m(null))
  }

  // -------------------------------------------------------------------------
  // 3. Fresh filter settings start EMPTY and drop every package
  // -------------------------------------------------------------------------

  @Test
  fun freshFilterSettings_allowNothing_andDropEveryPackage() = runBlocking {
    val tmpFile = File.createTempFile("notif_filter_fresh_", ".preferences_pb")
    tmpFile.delete()
    val dsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    try {
      val ds = PreferenceDataStoreFactory.create(scope = dsScope, produceFile = { tmpFile })
      val store = NotificationFilterStore(ds)
      val fresh = store.getSettings()
      assertTrue("Fresh allow list must start empty", fresh.allowedPackages.isEmpty())
      assertTrue("Fresh contacts map must start empty", fresh.contactsByPackage.isEmpty())
      assertEquals(NotificationFilterSettings.MODE_ONLY_WHEN_ASKED, fresh.mode)

      val context = ApplicationProvider.getApplicationContext<Context>()
      val buffer = NotificationBuffer()
      val seen = NotificationSeenStore()

      for ((pkg, label) in listOf(
        "com.google.android.apps.messaging" to "Messages",
        "com.navyfederal.android" to "Navy Federal",
        "com.whatsapp" to "WhatsApp",
      )) {
        val n =
          NotificationCompat.Builder(context, "ch")
            .setContentTitle("Sender")
            .setContentText("Private message content")
            .build()
        val kept =
          NotificationIngest.onNotification(
            packageName = pkg,
            appLabel = label,
            ownPackageName = context.packageName,
            isOngoing = false,
            notification = n,
            postTimeMs = 1_000_000L,
            settings = fresh,
            buffer = buffer,
            seenStore = seen,
            nowMs = 1_000_000L,
          )
        assertFalse("Fresh settings must drop $pkg", kept)
      }

      assertEquals("Buffer must stay empty when nothing is allowed", 0, buffer.size(1_000_000L))
      assertEquals(
        setOf("com.google.android.apps.messaging", "com.navyfederal.android", "com.whatsapp"),
        seen.seenApps.value.keys,
      )
      assertTrue("Disallowed apps must never record sender names", seen.seenSendersByPackage.value.isEmpty())
    } finally {
      dsScope.cancel()
      tmpFile.delete()
    }
  }

  @Test
  fun listenerIngest_skipsOngoingGroupSummaryOwnApp_andAppliesContactFilterAndMessagingStyle() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    var now = 2_000_000L
    val buffer = NotificationBuffer(clock = { now })
    val seen = NotificationSeenStore()

    val settings =
      NotificationFilterSettings(
        allowedPackages = setOf("com.example.msg", "com.example.bank"),
        contactsByPackage = mapOf("com.example.msg" to setOf("Alice")),
      )

    // Own package skipped
    val ownNotif = NotificationCompat.Builder(context, "ch").setContentTitle("Rivia").setContentText("hi").build()
    assertFalse(
      NotificationIngest.onNotification(
        packageName = context.packageName,
        appLabel = "Rivia",
        ownPackageName = context.packageName,
        isOngoing = false,
        notification = ownNotif,
        postTimeMs = now,
        settings = settings,
        buffer = buffer,
        seenStore = seen,
        nowMs = now,
      )
    )
    assertFalse(context.packageName in seen.seenApps.value)

    // Ongoing skipped
    val ongoingNotif =
      NotificationCompat.Builder(context, "ch")
        .setOngoing(true)
        .setContentTitle("Music")
        .setContentText("Playing")
        .build()
    assertFalse(
      NotificationIngest.onNotification(
        packageName = "com.example.bank",
        appLabel = "Bank",
        ownPackageName = context.packageName,
        isOngoing = true,
        notification = ongoingNotif,
        postTimeMs = now,
        settings = settings,
        buffer = buffer,
        seenStore = seen,
        nowMs = now,
      )
    )

    // Group summary skipped
    val groupNotif =
      NotificationCompat.Builder(context, "ch")
        .setGroup("g1")
        .setGroupSummary(true)
        .setContentTitle("2 messages")
        .setContentText("Summary")
        .build()
    assertFalse(
      NotificationIngest.onNotification(
        packageName = "com.example.msg",
        appLabel = "Messages",
        ownPackageName = context.packageName,
        isOngoing = false,
        notification = groupNotif,
        postTimeMs = now,
        settings = settings,
        buffer = buffer,
        seenStore = seen,
        nowMs = now,
      )
    )

    // MessagingStyle from Alice (on contact list) -> kept, uses last message
    val me = Person.Builder().setName("Me").build()
    val alice = Person.Builder().setName("Alice").build()
    val bob = Person.Builder().setName("Bob").build()
    val aliceMsg =
      NotificationCompat.Builder(context, "ch")
        .setCategory(Notification.CATEGORY_MESSAGE)
        .setStyle(
          NotificationCompat.MessagingStyle(me)
            .addMessage("Earlier", now - 5_000L, alice)
            .addMessage("On my way " + "x".repeat(600), now, alice)
        )
        .build()
    assertTrue(
      NotificationIngest.onNotification(
        packageName = "com.example.msg",
        appLabel = "Messages",
        ownPackageName = context.packageName,
        isOngoing = false,
        notification = aliceMsg,
        postTimeMs = now,
        settings = settings,
        buffer = buffer,
        seenStore = seen,
        nowMs = now,
      )
    )

    // MessagingStyle from Bob (NOT on contact list) -> dropped from buffer, sender name noted in memory
    val bobMsg =
      NotificationCompat.Builder(context, "ch")
        .setCategory(Notification.CATEGORY_MESSAGE)
        .setStyle(NotificationCompat.MessagingStyle(me).addMessage("Secret from Bob", now, bob))
        .build()
    assertFalse(
      NotificationIngest.onNotification(
        packageName = "com.example.msg",
        appLabel = "Messages",
        ownPackageName = context.packageName,
        isOngoing = false,
        notification = bobMsg,
        postTimeMs = now,
        settings = settings,
        buffer = buffer,
        seenStore = seen,
        nowMs = now,
      )
    )

    val items = buffer.snapshot(now)
    assertEquals(1, items.size)
    assertEquals("Alice", items.single().sender)
    assertEquals(NotificationBuffer.MAX_TEXT_CHARS, items.single().text.length)
    assertTrue(items.single().text.startsWith("On my way "))
    assertTrue(seen.seenApps.value["com.example.msg"]?.looksLikeMessaging == true)
    assertEquals(setOf("Alice", "Bob"), seen.seenSendersByPackage.value["com.example.msg"])
  }

  @Test
  fun notificationBuffer_capsAt200_andDropsItemsOlderThan24HoursOnAddAndRead() {
    var now = 100_000_000L
    val buffer = NotificationBuffer(clock = { now })

    // Ring buffer cap at 200
    for (i in 1..205) {
      buffer.add(
        CapturedNotification("pkg", "App", "Sender", "msg-$i", now + i),
        nowMs = now + i,
      )
    }
    now += 205
    val snap = buffer.snapshot(now)
    assertEquals(200, snap.size)
    assertEquals("msg-6", snap.first().text)
    assertEquals("msg-205", snap.last().text)

    // Advance 24 h + 1 s -> everything older than 24 h dropped on read
    now += NotificationBuffer.MAX_AGE_MS + 1_000L
    assertEquals(0, buffer.readRecent(nowMs = now).size)
    assertEquals(0, buffer.snapshot(now).size)

    // Add fresh item, advance 24 h + 1 s, add another -> first dropped on add
    val tFresh = now
    buffer.add(CapturedNotification("pkg", "App", "A", "old-one", tFresh), nowMs = tFresh)
    now = tFresh + NotificationBuffer.MAX_AGE_MS + 1_000L
    buffer.add(CapturedNotification("pkg", "App", "B", "new-one", now), nowMs = now)
    assertEquals(listOf("new-one"), buffer.snapshot(now).map { it.text })
  }

  // -------------------------------------------------------------------------
  // 4. Phone-side tool recent_notifications: H2, empty/no-access, taint order, fail-closed, masking
  // -------------------------------------------------------------------------

  @Test
  fun recentNotificationsPlugin_passesH2Guard_andHandlesNoAccessEmptyAndFailClosed() = runBlocking {
    var now = 50_000_000L
    val buffer = NotificationBuffer(clock = { now })
    buffer.add(
      CapturedNotification("com.msg", "Messages", "Alice", "Your code is 482910 and card 4111 1111 1111 1111", now - 120_000L),
      nowMs = now,
    )

    var accessGranted = false
    var settings = NotificationFilterSettings()
    var taintSucceeds = true
    val callLog = mutableListOf<String>()

    val plugin =
      RecentNotificationsPlugin(
        buffer = buffer,
        settingsProvider = { settings },
        hasNotificationAccess = { accessGranted },
        postTaint = {
          callLog.add("taint")
          taintSucceeds
        },
        enqueueNotificationsNote = { count, apps, atMs ->
          callLog.add("note:$count:${apps.joinToString(",")}:$atMs")
        },
        clock = { now },
      )

    // Verify H2 guard allows kind="reads" even while H2 is inactive
    try {
      PluginRegistry.updateH2State(false)
      assertTrue("H2 must allow read-only recent_notifications plugin", PluginRegistry.registerPlugin(plugin))
      PluginRegistry.setPluginEnabled(plugin.id, true)
      assertTrue(PluginRegistry.hasEnabledTool(RecentNotificationsPlugin.TOOL_NAME))
      assertTrue(
        PluginRegistry.getEnabledFunctionToolObjects().any {
          it.optString("name") == RecentNotificationsPlugin.TOOL_NAME
        }
      )

      // (1) No access / empty allow list -> returns empty with say, does NOT call taint or note
      val resNoAccess = PluginRegistry.dispatchToolCall(RecentNotificationsPlugin.TOOL_NAME, JSONObject())
      assertTrue(resNoAccess.getBoolean("ok"))
      assertEquals(0, resNoAccess.getInt("count"))
      assertEquals(0, resNoAccess.getJSONArray("items").length())
      assertEquals(RecentNotificationsPlugin.NO_APPS_ALLOWED_SAY, resNoAccess.getString("say"))
      assertTrue(callLog.isEmpty())

      // (2) Access granted, allow list still empty -> still returns NO_APPS_ALLOWED_SAY
      accessGranted = true
      val resEmptyAllow = PluginRegistry.dispatchToolCall(RecentNotificationsPlugin.TOOL_NAME, JSONObject())
      assertEquals(RecentNotificationsPlugin.NO_APPS_ALLOWED_SAY, resEmptyAllow.getString("say"))
      assertTrue(callLog.isEmpty())

      // (3) Fail closed when taint fails -> ok=false, NO items, NO note call
      settings = NotificationFilterSettings(allowedPackages = setOf("com.msg"))
      taintSucceeds = false
      val resTaintFail = PluginRegistry.dispatchToolCall(RecentNotificationsPlugin.TOOL_NAME, JSONObject())
      assertFalse(resTaintFail.getBoolean("ok"))
      assertEquals(RecentNotificationsPlugin.TABLET_UNREACHABLE_SAY, resTaintFail.getString("say"))
      assertFalse("Fail closed must not return items", resTaintFail.has("items"))
      assertEquals(listOf("taint"), callLog)

      // (4) Taint succeeds -> taint runs BEFORE note, text is masked & capped at 300 chars
      callLog.clear()
      taintSucceeds = true
      val edgeText = "a".repeat(297) + " 482910"
      buffer.add(CapturedNotification("com.msg", "Messages", "Bob", edgeText, now - 60_000L), nowMs = now)

      val resOk =
        PluginRegistry.dispatchToolCall(
          RecentNotificationsPlugin.TOOL_NAME,
          JSONObject().put("hours", 24).put("limit", 10),
        )
      assertTrue(resOk.getBoolean("ok"))
      assertTrue(resOk.getBoolean("untrusted"))
      assertEquals(2, resOk.getInt("count"))
      assertEquals(RecentNotificationsPlugin.UNTRUSTED_NOTE, resOk.getString("note"))
      assertEquals(listOf("taint", "note:2:Messages:$now"), callLog)

      val items = resOk.getJSONArray("items")
      assertEquals(2, items.length())
      // Newest first (Bob at 1 min ago, Alice at 2 min ago)
      val first = items.getJSONObject(0)
      assertEquals("Messages", first.getString("app"))
      assertEquals("Bob", first.getString("sender"))
      assertEquals(1, first.getInt("minutes_ago"))
      assertTrue(first.getString("text").length <= 300)
      assertFalse("Code straddling 300-char edge must be masked first", first.getString("text").contains("4829"))

      val second = items.getJSONObject(1)
      assertEquals("Alice", second.getString("sender"))
      assertEquals(2, second.getInt("minutes_ago"))
      assertEquals("Your code is #### and card ####", second.getString("text"))
    } finally {
      PluginRegistry.unregisterPlugin(plugin.id)
    }
  }

  // -------------------------------------------------------------------------
  // 5. rawStepsJson scrubbing, ReplyCopy, WordsCopy (Coordinator Note), and late Outbox sends
  // -------------------------------------------------------------------------

  @Test
  fun rawStepsScrubber_replacesNotificationResultWithCountOnly_andKeepsCallArgs() {
    val secretNotifText = "ZZ-PRIVATE-NOTIFICATION-TEXT-999"
    val raw =
      JSONArray()
        .put(
          JSONObject()
            .put("type", "function_call")
            .put("id", "call-1")
            .put("name", RecentNotificationsPlugin.TOOL_NAME)
            .put("arguments", JSONObject().put("app", "Messages").put("hours", 6))
        )
        .put(
          JSONObject()
            .put("type", "function_result")
            .put("call_id", "call-1")
            .put("name", RecentNotificationsPlugin.TOOL_NAME)
            .put(
              "result",
              JSONArray().put(
                JSONObject()
                  .put("type", "text")
                  .put("text", """{"ok":true,"count":3,"items":[{"text":"$secretNotifText"}]}""")
              ),
            )
        )

    val sanitized = NotificationRetention.sanitizeRawStepsForSave(raw)
    val serialized = sanitized.toString()
    assertFalse("rawStepsJson must never keep notification text", serialized.contains(secretNotifText))

    // function_call args stay intact
    val fnCall = sanitized.getJSONObject(0)
    assertEquals("function_call", fnCall.getString("type"))
    assertEquals("Messages", fnCall.getJSONObject("arguments").getString("app"))
    assertEquals(6, fnCall.getJSONObject("arguments").getInt("hours"))

    // function_result replaced with {"count":3,"kept":false}
    val fnRes = sanitized.getJSONObject(1)
    val resText = fnRes.getJSONArray("result").getJSONObject(0).getString("text")
    val resObj = JSONObject(resText)
    assertEquals(3, resObj.getInt("count"))
    assertFalse(resObj.getBoolean("kept"))
  }

  private class LocalOutboxDao : OutboxDao {
    private var nextId = 1L
    val rows = mutableListOf<OutboxItem>()
    private val countFlow = MutableStateFlow(0)

    override suspend fun insert(item: OutboxItem): Long {
      val id = if (item.id == 0L) nextId++ else item.id
      rows.removeAll { it.id == id }
      rows.add(item.copy(id = id))
      countFlow.value = rows.size
      return id
    }

    override suspend fun getDueOldestFirst(nowMs: Long): List<OutboxItem> =
      rows.filter { it.nextTryAtMs <= nowMs }.sortedWith(compareBy<OutboxItem> { it.createdAtMs }.thenBy { it.id })

    override suspend fun deleteById(id: Long) {
      rows.removeAll { it.id == id }
      countFlow.value = rows.size
    }

    override suspend fun updateAttempt(id: Long, attempts: Int, nextTryAtMs: Long, lastError: String?) {
      val idx = rows.indexOfFirst { it.id == id }
      if (idx >= 0) rows[idx] = rows[idx].copy(attempts = attempts, nextTryAtMs = nextTryAtMs, lastError = lastError)
    }

    override suspend fun count(): Int = rows.size

    override fun observeCount(): Flow<Int> = countFlow

    override suspend fun deleteOlderThan(cutoffMs: Long): Int {
      val before = rows.size
      rows.removeAll { it.createdAtMs < cutoffMs }
      countFlow.value = rows.size
      return before - rows.size
    }

    override suspend fun oldestImageIds(limit: Int): List<Long> = emptyList()

    override suspend fun oldestIds(limit: Int): List<Long> =
      rows.sortedWith(compareBy<OutboxItem> { it.createdAtMs }.thenBy { it.id }).take(limit).map { it.id }
  }

  @Test
  fun replyCopyAndWordsCopy_sendAfterNotificationsFlagsAndNoteOnly_includingLateOutboxSend() = runBlocking {
    val sentinelReply = "Alice texted that the package is on the porch ZZ-SENTINEL-771"
    val originalAt = 1_765_600_000_000L
    var now = originalAt
    var online = false

    val sentReplies = mutableListOf<String>()
    val sentWords = mutableListOf<String>()
    val sentNotes = mutableListOf<String>()
    val sender =
      object : OutboxSender {
        override suspend fun sendWords(serverUrl: String, appToken: String, bodyJson: String): OutboxSendResult {
          if (!online) return OutboxSendResult.RetryableError("network_error")
          sentWords.add(bodyJson)
          return OutboxSendResult.Ok(200)
        }

        override suspend fun sendReply(serverUrl: String, appToken: String, bodyJson: String): OutboxSendResult {
          if (!online) return OutboxSendResult.RetryableError("network_error")
          sentReplies.add(bodyJson)
          return OutboxSendResult.Ok(200)
        }

        override suspend fun sendImage(
          serverUrl: String,
          appToken: String,
          messageId: String,
          chatId: String?,
          atMs: Long,
          file: File,
        ): OutboxSendResult = OutboxSendResult.Ok(200)

        override suspend fun sendNotificationsNote(
          serverUrl: String,
          appToken: String,
          bodyJson: String,
        ): OutboxSendResult {
          if (!online) return OutboxSendResult.RetryableError("network_error")
          sentNotes.add(bodyJson)
          return OutboxSendResult.Ok(200)
        }
      }

    val dao = LocalOutboxDao()
    val outbox =
      TabletOutbox(
        dao = dao,
        credentials = { "https://mcp.rivia.observer/rivia/v1/mcp" to "tok-1234" },
        sender = sender,
        clock = { now },
        ioDispatcher = Dispatchers.Unconfined,
        autoFlushOnEnqueue = false,
      )

    // 1. Reply copy for an afterNotifications assistant message
    val assistantMsg =
      MessageEntity(
        id = "her-notif-1",
        chatId = "chat-1",
        role = "assistant",
        content = sentinelReply,
        createdAt = originalAt,
        totalTimeMs = 500L,
        afterNotifications = true,
      )
    val replyBody = ReplyCopyState.buildReplyBody(assistantMsg, includeChatId = true)
    assertTrue(replyBody.getBoolean("after_notifications"))
    assertEquals(NotificationRetention.NOTIFICATION_REPLY_NOTE, replyBody.getString("text"))
    assertFalse("Reply copy must never contain real notification reply text", replyBody.toString().contains(sentinelReply))

    // Normal reply copy omits after_notifications and keeps real text
    val normalReplyBody =
      ReplyCopyState.buildReplyBody(assistantMsg.copy(id = "her-normal", afterNotifications = false), includeChatId = true)
    assertFalse(normalReplyBody.has("after_notifications"))
    assertEquals(sentinelReply, normalReplyBody.getString("text"))

    // 2. Words copy for his next message after her afterNotifications reply (Coordinator Note!)
    val wordsBody =
      TabletTrustClient.wordsBody(
        messageId = "his-next-1",
        text = "Thanks, did anyone else text?",
        replyText = sentinelReply,
        sentAtMs = originalAt + 60_000L,
        replyAtMs = originalAt + 500L,
        chatId = "chat-1",
        replyAfterNotifications = true,
      )
    assertTrue(wordsBody.getBoolean("reply_after_notifications"))
    assertEquals(NotificationRetention.NOTIFICATION_REPLY_NOTE, wordsBody.getString("reply_text"))
    assertEquals("Thanks, did anyone else text?", wordsBody.getString("text"))
    assertFalse("Words copy must never carry her real reply text", wordsBody.toString().contains(sentinelReply))

    // Normal words copy keeps real reply_text and omits reply_after_notifications
    val normalWordsBody =
      TabletTrustClient.wordsBody(
        messageId = "his-normal",
        text = "Sounds good",
        replyText = "Normal reply",
        sentAtMs = originalAt,
        replyAtMs = originalAt - 1000L,
        chatId = "chat-1",
        replyAfterNotifications = false,
      )
    assertFalse(normalWordsBody.has("reply_after_notifications"))
    assertEquals("Normal reply", normalWordsBody.getString("reply_text"))

    // 3. Notifications note outbox item
    val noteBody = TabletAppsClient.notificationsNoteBody(2, listOf("Messages"), originalAt)

    // Queue all three while offline -> verify nothing in outbox DB contains sentinelReply
    outbox.enqueue(TabletOutbox.KIND_NOTIFICATIONS_NOTE, "n-1", null, noteBody.toString())
    now += 100L
    outbox.enqueue(TabletOutbox.KIND_REPLY, assistantMsg.id, "chat-1", replyBody.toString())
    now += 100L
    outbox.enqueue(TabletOutbox.KIND_WORDS, "his-next-1", "chat-1", wordsBody.toString())
    assertTrue("Outbox rows must never store sentinel text", dao.rows.none { it.bodyJson.contains(sentinelReply) })

    // Offline flush fails and keeps all 3 queued
    outbox.flush()
    assertEquals(3, dao.count())

    // Tablet comes back 2 hours later (well past the 10-minute taint window) -> late send preserves flags & note
    now += 2L * 60L * 60L * 1000L
    online = true
    val flushRes = outbox.flush()
    assertEquals(3, flushRes.sent)
    assertEquals(0, dao.count())

    val lateReply = JSONObject(sentReplies.single())
    assertTrue(lateReply.getBoolean("after_notifications"))
    assertEquals(NotificationRetention.NOTIFICATION_REPLY_NOTE, lateReply.getString("text"))
    assertFalse(sentReplies.single().contains(sentinelReply))

    val lateWords = JSONObject(sentWords.single())
    assertTrue(lateWords.getBoolean("reply_after_notifications"))
    assertEquals(NotificationRetention.NOTIFICATION_REPLY_NOTE, lateWords.getString("reply_text"))
    assertEquals("Thanks, did anyone else text?", lateWords.getString("text"))
    assertEquals(originalAt + 60_000L, lateWords.getLong("sent_at"))
    assertFalse(sentWords.single().contains(sentinelReply))

    val lateNote = JSONObject(sentNotes.single())
    assertEquals(2, lateNote.getInt("count"))
    assertEquals("Messages", lateNote.getJSONArray("apps").getString(0))
  }

  // -------------------------------------------------------------------------
  // 6. Backup rules XML excludes chat database from Google cloud backup only
  // -------------------------------------------------------------------------

  @Test
  fun backupRules_excludeDatabaseFromCloudBackup_andKeepDeviceTransferUnchanged() {
    val resXml = File(findMainDir(), "res/xml")
    val backupXml = File(resXml, "backup_rules.xml").readText(Charsets.UTF_8)
    val extractionXml = File(resXml, "data_extraction_rules.xml").readText(Charsets.UTF_8)

    val excludePattern = Regex("""<exclude\s+domain="database"\s+path="\."\s*/>""")
    assertTrue("backup_rules.xml must exclude database", excludePattern.containsMatchIn(backupXml))

    val cloudSection =
      Regex("""<cloud-backup>(.*?)</cloud-backup>""", RegexOption.DOT_MATCHES_ALL)
        .find(extractionXml)
        ?.groupValues
        ?.get(1)
        .orEmpty()
    val transferSection =
      Regex("""<device-transfer>(.*?)</device-transfer>""", RegexOption.DOT_MATCHES_ALL)
        .find(extractionXml)
        ?.groupValues
        ?.get(1)
        .orEmpty()

    assertTrue("cloud-backup must exclude database", excludePattern.containsMatchIn(cloudSection))
    assertFalse(
      "device-transfer must stay untouched (no database exclusion)",
      transferSection.contains("domain=\"database\""),
    )
  }

  // -------------------------------------------------------------------------
  // 7. Notifications screen helpers and verbatim wording
  // -------------------------------------------------------------------------

  @Test
  fun notificationsScreenHelpers_haveVerbatimCopy_andMergeSeenWithAllowed() {
    assertEquals(
      "When Rivia reads your notifications, the ones you allowed are sent to Google's Gemini at that moment so she can summarize them. They are never saved on your phone or the tablet.",
      NotificationsScreenHelpers.PRIVACY_STATEMENT,
    )
    assertEquals(
      "No apps allowed yet. Nothing reaches Rivia until you switch an app on.",
      NotificationsScreenHelpers.EMPTY_ALLOW_LIST_TEXT,
    )
    assertEquals("Only when you ask", NotificationsScreenHelpers.MODE_TITLE)
    assertEquals(
      "She may mention important ones on her own after she levels up",
      NotificationsScreenHelpers.MODE_FUTURE_HINT,
    )

    val rows =
      NotificationsScreenHelpers.buildAppRows(
        seenApps =
          mapOf(
            "com.msg" to SeenAppInfo("com.msg", "Messages", looksLikeMessaging = true),
            "com.other" to SeenAppInfo("com.other", "Weather", looksLikeMessaging = false),
          ),
        seenSendersByPackage = mapOf("com.msg" to setOf("Alice")),
        settings = NotificationFilterSettings(),
      )
    assertEquals(2, rows.size)
    assertTrue("All switches must be off by default", rows.none { it.allowed })
    val msgRow = rows.first { it.packageName == "com.msg" }
    assertTrue(msgRow.looksLikeMessaging)
    assertEquals(setOf("Alice"), msgRow.seenSenders)
  }
}
