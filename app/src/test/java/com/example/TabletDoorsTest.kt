package com.example

import com.example.network.PhoneUsageReporter
import com.example.network.TabletAppraisalClient
import com.example.network.TabletAppsClient
import com.example.network.TabletDoors
import com.example.network.TabletMcpClient
import com.example.network.TabletMemoryClient
import com.example.network.TabletMoodClient
import com.example.network.TabletPingClient
import com.example.network.TabletProgressClient
import com.example.network.TabletReadingClient
import com.example.network.TabletStyleClient
import com.example.network.TabletTogglesClient
import com.example.network.TabletTrustClient
import com.example.network.TabletTurnContextClient
import com.example.network.TabletUsageClient
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// Refactor pieces 4 & 7: every phone path lives in TabletDoors, and every client builds the new turn/screens/settings URLs.
class TabletDoorsTest {
  private val server = "https://mcp.rivia.observer/rivia/v1/mcp"

  @Test
  fun migrate_movesOldAddress() {
    assertEquals(
      "https://mcp.rivia.observer/rivia/v1/mcp",
      TabletDoors.migrate("https://mcp.rivia.observer/app/mcp"),
    )
  }

  @Test
  fun migrate_leavesNewAddressAlone() {
    val url = "https://mcp.rivia.observer/rivia/v1/mcp"
    assertEquals(url, TabletDoors.migrate(url))
  }

  @Test
  fun migrate_stripsEnds() {
    assertEquals(
      "https://mcp.rivia.observer/rivia/v1/mcp",
      TabletDoors.migrate("  https://mcp.rivia.observer/app/mcp\r\n"),
    )
  }

  @Test
  fun validate_acceptsNewAndOldAddress() {
    assertEquals(
      "https://mcp.rivia.observer/rivia/v1/mcp",
      TabletDoors.validate("https://mcp.rivia.observer/rivia/v1/mcp").getOrThrow(),
    )
    assertEquals(
      "https://mcp.rivia.observer/rivia/v1/mcp",
      TabletDoors.validate("https://mcp.rivia.observer/app/mcp").getOrThrow(),
    )
  }

  @Test
  fun validate_failures() {
    for (bad in listOf(
      "http://mcp.rivia.observer/rivia/v1/mcp",
      "https://mcp.rivia.observer/app/login",
      "https:///rivia/v1/mcp",
    )) {
      val r = TabletDoors.validate(bad)
      assertTrue(bad, r.isFailure)
      assertEquals(TabletDoors.URL_RULE, r.exceptionOrNull()?.message)
    }
  }

  @Test
  fun origin_dropsTheMcpPath() {
    assertEquals(
      "https://mcp.rivia.observer",
      TabletDoors.origin("https://mcp.rivia.observer/rivia/v1/mcp"),
    )
  }

  @Test
  fun loginUrl_isOnThePhoneDoor() {
    assertEquals(
      "https://mcp.rivia.observer/phone/v1/login",
      TabletMcpClient.buildLoginUrl("https://mcp.rivia.observer/app/mcp").getOrThrow(),
    )
  }

  @Test
  fun tabletDoors_hasEveryRouteMapNewPath() {
    val expectedRouteMapPaths =
      setOf(
        // turn/
        "/phone/v1/turn/words",
        "/phone/v1/turn/reply",
        "/phone/v1/turn/image",
        "/phone/v1/turn/usage",
        "/phone/v1/turn/notifications_note",
        // screens/
        "/phone/v1/screens/emotion",
        "/phone/v1/screens/progress",
        "/phone/v1/screens/progress/usage",
        "/phone/v1/screens/trust",
        "/phone/v1/screens/style",
        "/phone/v1/screens/appraisal",
        "/phone/v1/screens/toggles",
        "/phone/v1/screens/memory",
        "/phone/v1/screens/memory/items",
        "/phone/v1/screens/reading",
        "/phone/v1/screens/apps",
        "/phone/v1/screens/apps/pending",
        // settings/
        "/phone/v1/settings/emotion",
        "/phone/v1/settings/progress",
        "/phone/v1/settings/trust",
        "/phone/v1/settings/trust/feedback",
        "/phone/v1/settings/trust/skill",
        "/phone/v1/settings/trust/kill",
        "/phone/v1/settings/style",
        "/phone/v1/settings/appraisal",
        "/phone/v1/settings/toggles",
        "/phone/v1/settings/memory/item",
        "/phone/v1/settings/memory/question",
        "/phone/v1/settings/reading",
        "/phone/v1/settings/reading/pattern",
        "/phone/v1/settings/apps",
        "/phone/v1/settings/apps/confirm",
        "/phone/v1/settings/apps/taint",
      )
    assertEquals(expectedRouteMapPaths, TabletDoors.ROUTE_MAP_NEW_PATHS)
    assertEquals("/phone/v1/login", TabletDoors.LOGIN)
    assertEquals("/phone/v1/ping", TabletDoors.PING)
    assertEquals("/phone/v1/turn/context", TabletDoors.Turn.CONTEXT)
  }

  @Test
  fun eachClient_buildsNewPaths_getToScreens_postToSettings_copiesToTurn() {
    // stay
    assertEquals("https://mcp.rivia.observer/phone/v1/ping", TabletPingClient.buildUrl(server).getOrThrow())
    assertEquals("https://mcp.rivia.observer/phone/v1/turn/context", TabletTurnContextClient.buildUrl(server).getOrThrow())
    assertEquals(
      "https://mcp.rivia.observer/phone/v1/turn/context?after=m-1",
      TabletTurnContextClient.buildUrl(server, "m-1").getOrThrow(),
    )

    // turn/ copies
    assertEquals("https://mcp.rivia.observer/phone/v1/turn/words", TabletTrustClient.buildWordsUrl(server).getOrThrow())
    assertEquals("https://mcp.rivia.observer/phone/v1/turn/reply", TabletAppraisalClient.buildReplyUrl(server).getOrThrow())
    assertEquals(
      "https://mcp.rivia.observer/phone/v1/turn/image?message_id=m-1&at=5",
      TabletMemoryClient.imageUrl(server, "m-1", null, 5L),
    )
    assertEquals("https://mcp.rivia.observer/phone/v1/turn/usage", PhoneUsageReporter.buildUrl(server).getOrThrow())

    // screens/ (GET) and settings/ (POST)
    assertEquals("https://mcp.rivia.observer/phone/v1/screens/emotion", TabletMoodClient.buildEmotionUrl(server).getOrThrow())
    assertEquals("https://mcp.rivia.observer/phone/v1/settings/emotion", TabletMoodClient.buildEmotionWriteUrl(server).getOrThrow())

    assertEquals("https://mcp.rivia.observer/phone/v1/screens/progress", TabletProgressClient.buildReadUrl(server).getOrThrow())
    assertEquals("https://mcp.rivia.observer/phone/v1/settings/progress", TabletProgressClient.buildWriteUrl(server).getOrThrow())
    assertEquals(
      "https://mcp.rivia.observer/phone/v1/screens/progress/usage?days=14",
      TabletUsageClient.buildUsageUrl(server).getOrThrow(),
    )

    assertEquals("https://mcp.rivia.observer/phone/v1/screens/trust", TabletTrustClient.buildReadUrl(server).getOrThrow())
    assertEquals(
      "https://mcp.rivia.observer/phone/v1/settings/trust/feedback",
      TabletTrustClient.buildFeedbackUrl(server).getOrThrow(),
    )
    assertEquals(
      "https://mcp.rivia.observer/phone/v1/settings/trust/skill",
      TabletTrustClient.buildSkillUrl(server).getOrThrow(),
    )
    assertEquals(
      "https://mcp.rivia.observer/phone/v1/settings/trust/kill",
      TabletTrustClient.buildKillUrl(server).getOrThrow(),
    )

    assertEquals("https://mcp.rivia.observer/phone/v1/screens/style", TabletStyleClient.buildUrl(server).getOrThrow())
    assertEquals("https://mcp.rivia.observer/phone/v1/screens/appraisal", TabletAppraisalClient.buildReadUrl(server).getOrThrow())

    assertEquals("https://mcp.rivia.observer/phone/v1/screens/toggles", TabletTogglesClient.buildReadUrl(server).getOrThrow())
    assertEquals("https://mcp.rivia.observer/phone/v1/settings/toggles", TabletTogglesClient.buildWriteUrl(server).getOrThrow())

    assertEquals("https://mcp.rivia.observer/phone/v1/screens/memory", TabletMemoryClient.buildUrl(server).getOrThrow())
    assertEquals("https://mcp.rivia.observer/phone/v1/screens/memory/items", TabletMemoryClient.buildItemsUrl(server).getOrThrow())
    assertEquals(
      "https://mcp.rivia.observer/phone/v1/settings/memory/item",
      TabletMemoryClient.buildPostUrl(server, TabletDoors.Settings.MEMORY_ITEM).getOrThrow(),
    )
    assertEquals(
      "https://mcp.rivia.observer/phone/v1/settings/memory/question",
      TabletMemoryClient.buildPostUrl(server, TabletDoors.Settings.MEMORY_QUESTION).getOrThrow(),
    )

    assertEquals("https://mcp.rivia.observer/phone/v1/screens/reading", TabletReadingClient.buildReadUrl(server).getOrThrow())
    assertEquals(
      "https://mcp.rivia.observer/phone/v1/settings/reading/pattern",
      TabletReadingClient.buildPatternUrl(server).getOrThrow(),
    )

    // Adjustable values pairs for other layers
    assertEquals(
      "https://mcp.rivia.observer/phone/v1/settings/appraisal",
      TabletProgressClient.buildWriteUrl(server, TabletDoors.Settings.APPRAISAL).getOrThrow(),
    )
    assertEquals(
      "https://mcp.rivia.observer/phone/v1/settings/style",
      TabletProgressClient.buildWriteUrl(server, TabletDoors.Settings.STYLE).getOrThrow(),
    )
    assertEquals(
      "https://mcp.rivia.observer/phone/v1/settings/reading",
      TabletProgressClient.buildWriteUrl(server, TabletDoors.Settings.READING).getOrThrow(),
    )
    assertEquals(
      "https://mcp.rivia.observer/phone/v1/settings/trust",
      TabletProgressClient.buildWriteUrl(server, TabletDoors.Settings.TRUST).getOrThrow(),
    )

    // Apps routes (version 93)
    assertEquals("https://mcp.rivia.observer/phone/v1/screens/apps", TabletAppsClient.buildAppsUrl(server).getOrThrow())
    assertEquals(
      "https://mcp.rivia.observer/phone/v1/screens/apps/pending",
      TabletAppsClient.buildPendingUrl(server).getOrThrow(),
    )
    assertEquals("https://mcp.rivia.observer/phone/v1/settings/apps", TabletAppsClient.buildSettingsUrl(server).getOrThrow())
    assertEquals(
      "https://mcp.rivia.observer/phone/v1/settings/apps/confirm",
      TabletAppsClient.buildConfirmUrl(server).getOrThrow(),
    )
    assertEquals(
      "https://mcp.rivia.observer/phone/v1/settings/apps/taint",
      TabletAppsClient.buildTaintUrl(server).getOrThrow(),
    )
    assertEquals(
      "https://mcp.rivia.observer/phone/v1/turn/notifications_note",
      TabletAppsClient.buildNotificationsNoteUrl(server).getOrThrow(),
    )
  }

  @Test
  fun noPhoneV1PathLiteral_remainsOutsideTabletDoors() {
    val base = File(System.getProperty("user.dir") ?: ".")
    val mainDir =
      listOf(File(base, "src/main"), File(base, "app/src/main")).firstOrNull { it.isDirectory }
    assertTrue("Could not find app/src/main under ${base.absolutePath}", mainDir != null)
    val allowedFiles = setOf("TabletDoors.kt", "TabletMcpClient.kt")
    val offenders = mutableListOf<String>()
    mainDir!!.walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { file ->
      if (file.name in allowedFiles) return@forEach
      val text = file.readText()
      if (text.contains("\"/phone/v1/")) {
        offenders.add(file.relativeTo(mainDir).path)
      }
    }
    assertEquals("Hard-coded \"/phone/v1/ paths found outside TabletDoors.kt", emptyList<String>(), offenders)
  }
}
