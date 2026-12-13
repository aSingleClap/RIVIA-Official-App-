package com.example.notifications

/**
 * Exact port of tablet/apps/gmail/gmail_app.py mask_secrets.
 *
 * Masks:
 * - (a) any run of 6+ digits, where space- or dash-separated groups count as one run when they
 *   hold 8+ digits together (ISO YYYY-M-D and D-M-YYYY dates are left alone); and
 * - (b) a 4-5 digit run that follows code/pin/passcode/otp/verification/security code within
 *   20 non-digit characters.
 *
 * Years, times, amounts and other short numbers stay readable.
 */
object NotificationMask {
  private val JOINED_DIGITS_RE = Regex("""\d+(?:[ \-]\d+)*""")
  private val DATE_ISO_RE = Regex("""\d{4}-\d{1,2}-\d{1,2}""")
  private val DATE_DMY_RE = Regex("""\d{1,2}-\d{1,2}-\d{4}""")
  private val CODE_WORD_RE =
    Regex(
      """\b(security code|passcode|verification|code|pin|otp)\b([^\d]{0,20}?)(\d{4,5})(?!\d)""",
      RegexOption.IGNORE_CASE,
    )
  private val NON_DIGIT_RE = Regex("""\D""")
  private val SIX_PLUS_DIGITS_RE = Regex("""\d{6,}""")

  private fun maskJoinedDigits(chunk: String): String {
    val digits = NON_DIGIT_RE.replace(chunk, "")
    if (DATE_ISO_RE.matches(chunk) || DATE_DMY_RE.matches(chunk)) {
      return chunk
    }
    if (digits.length >= 8) {
      return "####"
    }
    return SIX_PLUS_DIGITS_RE.replace(chunk, "####")
  }

  /**
   * Mask verification codes and account/card numbers as ####.
   * Always call before truncating text so a code straddling a length cap is never cut in half.
   */
  fun mask(text: String?): String {
    if (text.isNullOrEmpty()) return ""
    val out =
      CODE_WORD_RE.replace(text) { m ->
        "${m.groupValues[1]}${m.groupValues[2]}####"
      }
    return JOINED_DIGITS_RE.replace(out) { m -> maskJoinedDigits(m.value) }
  }
}
