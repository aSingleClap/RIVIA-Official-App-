package com.example.model

/**
 * What Rivia says when one of her replies fails, in her own words (Jordan, Dec 5: "Yes rivia should let me know when
 * there are failures and what they are herself"). Replaces the amber "No reply" box in typed chat and the red error
 * caption and fixed line in Live. Each line keeps the exact cause (the number, the category, the tool) so nothing is
 * lost; the raw error stays on the message and shows in Details.
 */
object FailureVoice {
  private val CODE = Regex("""\b([45]\d\d)\b""")
  private val PARENS = Regex("""\(([^)]*)\)""")

  /** Rivia's line for a raw error message (the same strings H9 and the API produce). */
  fun line(raw: String?): String {
    val r = raw?.trim().orEmpty()
    if (r.isEmpty()) return "Something went wrong on my end, so I couldn't answer. Try again."
    val low = r.lowercase()
    val inParens = PARENS.find(r)?.groupValues?.get(1)?.trim().orEmpty()
    val code = CODE.find(r)?.groupValues?.get(1)

    return when {
      low.startsWith("stopped before rivia answered") -> "You stopped me before I answered."
      low.startsWith("no reply: max output tokens used by thinking") ->
        "I spent so long thinking that I ran out of room before I could answer" +
          (if (inParens.isNotEmpty()) " ($inParens tokens used on thinking)" else "") +
          ". Ask again and I'll keep it shorter."
      low.startsWith("no reply: max output tokens reached") ->
        "My answer ran past my length limit before any of it came through. Ask again and I'll keep it tighter."
      low.startsWith("no reply: blocked for safety") ->
        "Google's safety filter blocked my answer" + (if (inParens.isNotEmpty()) " ($inParens)" else "") +
          ". Try asking it a different way."
      low.startsWith("no reply: rivia wanted to use") -> {
        val tool = Regex("""wanted to use (\S+)""").find(r)?.groupValues?.get(1) ?: "a tool"
        "I tried to use $tool but it couldn't run (I'd used up my tool rounds, or tablet tools are off), so I didn't " +
          "answer. Try again."
      }
      low.startsWith("no reply: empty completion") ->
        "Nothing came back from me that time; Gemini returned an empty answer" +
          (if (inParens.isNotEmpty()) " ($inParens)" else "") + ". Try again."
      low.startsWith("no reply") -> "No answer came back from me that time. Try again."
      code == "429" || "resource_exhausted" in low || "quota" in low || "rate limit" in low ->
        "Google is limiting how fast I can answer right now (too many requests). Give me a minute, then try again."
      code == "401" || code == "403" || "unauthenticated" in low || "permission_denied" in low ||
        "api key" in low ->
        "Google refused my key" + (if (code != null) " (error $code)" else "") + ". It needs checking in Settings."
      (code != null && code.startsWith("5")) || "unavailable" in low || "overloaded" in low ||
        "internal error" in low ->
        "Google's servers had a problem on their end" + (if (code != null) " (error $code)" else "") +
          ". Try again in a moment."
      "timed out" in low || "timeout" in low ->
        "I didn't hear back from Google in time; the request timed out. Try again."
      "unable to resolve host" in low || "unknownhost" in low || "failed to connect" in low ||
        "connectexception" in low || "network is unreachable" in low || "connection error" in low ->
        "I couldn't reach Google; the phone seems to be offline. Check your connection and try again."
      code != null -> "Gemini sent back an error ($code), so I couldn't answer: ${short(r)}"
      else -> "Something went wrong on my end, so I couldn't answer: ${short(r)}"
    }
  }

  private fun short(s: String): String = if (s.length <= 160) s else s.take(157).trimEnd() + "…"
}
