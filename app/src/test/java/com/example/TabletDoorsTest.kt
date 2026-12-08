package com.example

import com.example.network.TabletDoors
import com.example.network.TabletMcpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// Refactor piece 4: the tablet's doors in one place, and an old saved address moves over.
class TabletDoorsTest {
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
}
