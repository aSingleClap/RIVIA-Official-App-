package com.example

import com.example.network.TabletTrustClient
import com.example.ui.screens.skillLine
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

// Skill tree (Dec 4): the phone reads GET /phone/v1/trust's "skills".
@RunWith(RobolectricTestRunner::class)
class SkillTreeTest {
  private val json =
    """{"state": {"satisfaction": 0.71, "skills": [
         {"skill": "conversation", "core": true, "name": "Conversation accuracy", "score": 0.27, "level": 1,
          "chat_days": 3, "opens": "Speak up", "open_ready": false},
         {"skill": "tool:ride_time", "core": false, "name": "ride_time", "score": 0.81, "level": 2, "chat_days": 16,
          "mode": 1, "mode_words": "when told, or asks first", "next_mode": 2, "hard_limit": false, "cap": 3},
         {"skill": "tool:delete_pin", "core": false, "name": "delete_pin", "score": 0.95, "level": 3,
          "chat_days": 31, "mode": 1, "mode_words": "when told, or asks first", "next_mode": null,
          "hard_limit": true, "cap": 1}]},
       "log": [{"skill": "tool:ride_time", "event": "ready", "why": "level 2"}]}"""

  @Test
  fun skills_parse() {
    val t = TabletTrustClient.parseSkills(JSONObject(json))!!
    assertEquals(0.71, t.satisfaction, 1e-9)
    assertEquals(3, t.skills.size)
    val conv = t.skills[0]
    assertTrue(conv.core)
    assertEquals(0, conv.mode)
    val ride = t.skills[1]
    assertEquals(2, ride.nextMode)
    assertEquals("Level 2 · score 0.81 · 16 chat days", skillLine(ride))
    val del = t.skills[2]
    assertTrue(del.hardLimit)
    assertNull(del.nextMode)
    assertEquals(listOf("tool:ride_time · ready · level 2"), t.log)
  }

  @Test
  fun noReadingYet_isNull() {
    assertNull(TabletTrustClient.parseSkills(null))
    assertNull(TabletTrustClient.parseSkills(JSONObject("""{"state": null, "log": []}""")))
  }

  @Test
  fun anOldTablet_hasNoSkills() {
    assertNull(TabletTrustClient.parseSnapshot(JSONObject("""{"ok": true}""")).skills)
    assertFalse(TabletTrustClient.parseSnapshot(JSONObject("""{"ok": true}""")).killed)
  }

  @Test
  fun snapshot_ignoresRetiredTrustAndUnlocksAndHandlesMissingKeys() {
    val withRetired =
      JSONObject(
        """{"ok": true,
            "trust": {"value": 0.2, "start": 0.2, "days": 0, "retired": true},
            "unlocks": {},
            "state": {
              "trust": {"value": 0.2, "start": 0.2, "days": 0, "retired": true},
              "satisfaction": {"value": 0.75, "evidence": 4.0}
            },
            "kill": {"killed": false}}"""
      )
    val snapWith = TabletTrustClient.parseSnapshot(withRetired)
    assertEquals(0.75, snapWith.satisfaction!!, 1e-9)
    assertEquals(4.0, snapWith.satisfactionEvidence, 1e-9)
    assertFalse(snapWith.killed)

    val withoutRetired =
      JSONObject(
        """{"ok": true,
            "state": {"satisfaction": {"value": 0.60, "evidence": 2.0}},
            "kill": {"killed": true}}"""
      )
    val snapWithout = TabletTrustClient.parseSnapshot(withoutRetired)
    assertEquals(0.60, snapWithout.satisfaction!!, 1e-9)
    assertEquals(2.0, snapWithout.satisfactionEvidence, 1e-9)
    assertTrue(snapWithout.killed)
  }
}
