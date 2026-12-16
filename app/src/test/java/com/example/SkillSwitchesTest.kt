package com.example

import com.example.network.TabletTogglesClient
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SkillSwitchesTest {
  @Test
  fun parseSnapshot_skillPrefixFilterReturnsSkillIdsInOrder() {
    val body =
      JSONObject(
        """
        {
          "ok": true,
          "pieces": [
            {
              "id": "l1",
              "layer": 1,
              "step": null,
              "title": "Layer 1",
              "where": "tablet",
              "switchable": true,
              "value": true,
              "state": "on"
            },
            {
              "id": "skill.alpha",
              "layer": 10,
              "step": null,
              "title": "Alpha skill",
              "where": "tablet",
              "switchable": true,
              "value": false,
              "state": "off"
            },
            {
              "id": "skill.beta",
              "layer": 10,
              "step": null,
              "title": "Beta skill",
              "where": "tablet",
              "switchable": true,
              "value": true,
              "state": "on"
            }
          ]
        }
        """.trimIndent()
      )

    val snapshot = TabletTogglesClient.parseSnapshot(body)
    val skillIds = snapshot.pieces.filter { it.id.startsWith("skill.") }.map { it.id }
    assertEquals(listOf("skill.alpha", "skill.beta"), skillIds)
  }
}
