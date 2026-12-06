package com.example.audio

import kotlin.math.roundToLong

/**
 * Dec 6 (Jordan: "a playback navigation bar ... giving the option to skip around spoken playback"): her read-aloud is
 * one voice clip per sentence, queued in order as each is made. This maps a point in the whole reply to a clip and a
 * place in it, and back. Clips not made yet are estimated from their length in characters at the pace of the clips
 * already made, so the bar's total is close from the start and settles as the rest arrive.
 */
class PlaybackTimeline(sentenceChars: List<Int>) {
  companion object {
    /** About 16 characters a second before any clip has been measured. */
    const val DEFAULT_MS_PER_CHAR = 62.0
    /** Skipping back within this far into a sentence goes to the sentence before; later, to this sentence's start. */
    const val RESTART_SENTENCE_MS = 1_500L
  }

  private val chars: MutableList<Int> = sentenceChars.map { it.coerceAtLeast(1) }.toMutableList()
  private val durations = mutableListOf<Long>()

  val sentenceCount: Int get() = chars.size
  val readyCount: Int get() = durations.size

  /** Adds the next clip, in order. A clip whose length couldn't be read is estimated from its characters. */
  fun addReady(durationMs: Long?) {
    if (durations.size >= chars.size) return
    val d = durationMs?.takeIf { it > 0 } ?: (chars[durations.size] * msPerChar()).roundToLong()
    durations += d
  }

  /** The next sentence made no sound (nothing to say aloud): it's left out, so clips and sentences stay in step. */
  fun dropNext() {
    if (durations.size < chars.size) chars.removeAt(durations.size)
  }

  /** The voice service stopped partway: the reply ends with the last clip made. */
  fun truncateToReady() {
    while (chars.size > durations.size) chars.removeAt(chars.lastIndex)
  }

  fun readyMs(): Long = durations.sum()

  fun msPerChar(): Double {
    val c = chars.take(durations.size).sum()
    val ms = durations.sum()
    return if (c > 0 && ms > 0) ms.toDouble() / c else DEFAULT_MS_PER_CHAR
  }

  /** The whole reply: what's made, plus an estimate for the rest. */
  fun totalMs(): Long = readyMs() + (chars.drop(durations.size).sum() * msPerChar()).roundToLong()

  /** Where clip [index] starts in the whole reply. */
  fun startOf(index: Int): Long = durations.take(index.coerceIn(0, durations.size)).sum()

  /** A clip and a place in it, as a point in the whole reply. */
  fun overall(index: Int, offsetMs: Long): Long = startOf(index) + offsetMs.coerceAtLeast(0L)

  /**
   * The clip and place for a point in the whole reply, kept inside what's made so far (a point past it goes to just
   * before its end). Null when nothing is made yet.
   */
  fun locate(overallMs: Long): Pair<Int, Long>? {
    if (durations.isEmpty()) return null
    val target = overallMs.coerceIn(0L, (readyMs() - 1L).coerceAtLeast(0L))
    var start = 0L
    for ((i, d) in durations.withIndex()) {
      if (target < start + d || i == durations.lastIndex) return i to (target - start).coerceIn(0L, (d - 1L).coerceAtLeast(0L))
      start += d
    }
    return null
  }

  /** The clip to go to when skipping [delta] sentences from clip [index], [offsetMs] into it. Null when nothing is made. */
  fun skipTarget(index: Int, offsetMs: Long, delta: Int): Int? {
    if (durations.isEmpty()) return null
    val target =
      when {
        delta < 0 && offsetMs > RESTART_SENTENCE_MS -> index + delta + 1
        else -> index + delta
      }
    return target.coerceIn(0, durations.lastIndex)
  }
}

/**
 * What her voice is doing, for the playback bar and the notification. Null when nothing is loaded.
 * [finished]: played to the end; it stays loaded so it can be played again or scrubbed until something else plays.
 */
data class SpokenPlayback(
  val messageId: String?,
  val title: String,
  val sentenceCount: Int,
  val readyCount: Int,
  val currentIndex: Int,
  val positionMs: Long,
  val readyMs: Long,
  val totalMs: Long,
  val isPlaying: Boolean,
  val isPaused: Boolean,
  val finished: Boolean,
) {
  val allReady: Boolean get() = readyCount >= sentenceCount
}
