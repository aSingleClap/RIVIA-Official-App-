package com.example

import com.example.model.FailureVoice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Dec 5 (Jordan: "rivia should let me know when there are failures and what they are herself"). */
class FailureVoiceTest {
  private fun says(raw: String?, vararg parts: String) {
    val line = FailureVoice.line(raw)
    for (p in parts) assertTrue("\"$line\" should contain \"$p\"", line.contains(p))
  }

  @Test
  fun eachFailureIsHerWords_withTheExactCause() {
    says("No reply: max output tokens used by thinking (8192 of 8192)", "ran out of room", "8192 of 8192", "shorter")
    says("No reply: max output tokens reached", "length limit")
    says("No reply: blocked for safety (HARASSMENT)", "safety filter", "HARASSMENT")
    says("No reply: empty completion (finish_reason OTHER)", "empty answer", "finish_reason OTHER")
    says("No reply: empty completion", "empty answer")
    says(
      "No reply: Rivia wanted to use get_tablet_battery but it could not run (tool rounds used up or tablet tools off).",
      "get_tablet_battery", "couldn't run",
    )
    says("HTTP 429: RESOURCE_EXHAUSTED quota exceeded", "too many requests")
    says("HTTP 403: PERMISSION_DENIED API key not valid", "refused my key", "403", "Settings")
    says("HTTP 503: The model is overloaded", "on their end", "503")
    says("java.net.SocketTimeoutException: timeout", "timed out")
    says("Unable to resolve host \"generativelanguage.googleapis.com\"", "offline")
    says("Something odd happened", "Something went wrong on my end", "Something odd happened")
    assertEquals("You stopped me before I answered.", FailureVoice.line("Stopped before Rivia answered."))
  }

  @Test
  fun neverEmpty_andLongErrorsAreShortened() {
    assertTrue(FailureVoice.line(null).isNotBlank())
    assertTrue(FailureVoice.line("   ").isNotBlank())
    val long = FailureVoice.line("x".repeat(500))
    assertTrue("long raw errors are cut to fit: ${long.length}", long.length < 260)
  }
}
