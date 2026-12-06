package com.example.notify

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import com.example.MainActivity
import com.example.R
import com.example.audio.AudioPlayerManager
import com.example.audio.SpokenPlayback
import com.example.service.LiveSessionManager
import com.example.service.LiveUiState
import com.example.service.LiveVoiceService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Dec 6 (Jordan: "a live notification that allows me to control playback and live mode when I exit the app and she
 * is talking"): one media session for her voice. Android shows it as the media player in the notification shade, on
 * the lock screen (and in Samsung's Now Bar), and earbud buttons reach it.
 *  - Reading a reply aloud: Rivia, the reply's first line, pause/play, back and forward a sentence, and a seek bar.
 *    It stays while paused (up to 10 minutes) and goes when she finishes.
 *  - Live: pause her / go on, mute or unmute your mic, and end Live, on Live's own ongoing notification.
 */
object RiviaVoiceSession {
  const val CHANNEL_ID = "rivia_voice"
  const val NOTIFICATION_ID = 4103
  const val CUSTOM_MUTE = "rivia.live.mute"
  const val CUSTOM_END_LIVE = "rivia.live.end"
  private const val PAUSED_LIMIT_MS = 10 * 60 * 1000L

  /** What the session shows, worked out from her player and Live (pure, for tests). */
  data class View(
    val mode: Mode,
    val title: String,
    val text: String,
    val playing: Boolean,
    val paused: Boolean,
    val positionMs: Long,
    val durationMs: Long,
    val muted: Boolean,
    /** Pause/play is offered: always for a read-aloud; in Live only while she's talking (or paused). */
    val canPause: Boolean = true,
  )

  enum class Mode { NONE, READ_ALOUD, LIVE }

  fun viewOf(playback: SpokenPlayback?, speaking: Boolean, pausedByUser: Boolean, live: LiveUiState): View =
    when {
      live.isActive ->
        View(
          mode = Mode.LIVE,
          title = "Rivia · Live",
          text =
            when {
              pausedByUser -> "Paused"
              speaking -> "Talking"
              live.isMuted -> "Your mic is muted"
              else -> "Listening"
            },
          playing = !pausedByUser,
          paused = pausedByUser,
          positionMs = 0L,
          durationMs = 0L,
          muted = live.isMuted,
          canPause = speaking || pausedByUser,
        )
      playback != null && !playback.finished ->
        View(
          mode = Mode.READ_ALOUD,
          title = "Rivia",
          text = playback.title.ifBlank { "Reading her reply" },
          playing = playback.isPlaying && !playback.isPaused,
          paused = playback.isPaused,
          positionMs = playback.positionMs,
          durationMs = playback.totalMs,
          muted = false,
        )
      else -> View(Mode.NONE, "", "", playing = false, paused = false, positionMs = 0L, durationMs = 0L, muted = false)
    }

  private var session: MediaSession? = null
  private var appContext: Context? = null
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
  private var collectJob: Job? = null
  private var pausedTimeout: Job? = null
  private var lastView: View? = null
  private var lastNotifiedKey: String? = null
  private var lastStateAt = 0L
  /** RiviaVoiceService is in the foreground for a read-aloud. */
  @Volatile var serviceRunning = false
    private set

  val token: MediaSession.Token? get() = session?.sessionToken

  /** Starts watching her voice (once). MainActivity and LiveVoiceService call it. */
  fun start(context: Context) {
    if (session != null) return
    val ctx = context.applicationContext
    appContext = ctx
    runCatching {
      val nm = ctx.getSystemService(NotificationManager::class.java)
      nm.createNotificationChannel(
        NotificationChannel(CHANNEL_ID, "Rivia's voice", NotificationManager.IMPORTANCE_LOW).apply {
          description = "Controls for Rivia while she reads a reply aloud"
          setShowBadge(false)
        }
      )
    }
    val player = AudioPlayerManager.getInstance(ctx)
    session =
      MediaSession(ctx, "Rivia").apply {
        setSessionActivity(openApp(ctx))
        setCallback(
          object : MediaSession.Callback() {
            override fun onPlay() = player.resumePlayback()

            override fun onPause() = player.pausePlayback()

            override fun onSkipToNext() = player.skipSentence(1)

            override fun onSkipToPrevious() = player.skipSentence(-1)

            override fun onSeekTo(pos: Long) = player.seekPlayback(pos)

            override fun onStop() = player.stopPlayback()

            override fun onCustomAction(action: String, extras: android.os.Bundle?) {
              when (action) {
                CUSTOM_MUTE -> LiveSessionManager.toggleMute()
                CUSTOM_END_LIVE -> endLive(ctx)
              }
            }
          }
        )
      }
    collectJob =
      scope.launch {
        combine(player.playback, player.isSpeaking, player.isPausedByUser, LiveSessionManager.uiState) { p, s, u, l ->
          viewOf(p, s, u, l)
        }.collect { show(ctx, it) }
      }
  }

  private fun endLive(ctx: Context) {
    runCatching {
      ctx.startService(Intent(ctx, LiveVoiceService::class.java).setAction(LiveVoiceService.ACTION_END))
    }
  }

  private fun show(ctx: Context, v: View) {
    val s = session ?: return
    val prev = lastView
    lastView = v
    val nm = ctx.getSystemService(NotificationManager::class.java)
    if (v.mode == Mode.NONE) {
      if (prev?.mode != Mode.NONE) {
        s.isActive = false
        s.setPlaybackState(PlaybackState.Builder().setState(PlaybackState.STATE_NONE, 0L, 0f).build())
        stopReadAloudService(ctx)
        runCatching { nm.cancel(NOTIFICATION_ID) }
        lastNotifiedKey = null
      }
      pausedTimeout?.cancel()
      return
    }
    s.isActive = true

    // the system moves the seek bar itself; tell it again only when something changes (or every few seconds)
    val now = android.os.SystemClock.elapsedRealtime()
    val changed = prev == null || prev.mode != v.mode || prev.playing != v.playing || prev.paused != v.paused ||
      prev.muted != v.muted || prev.text != v.text || prev.canPause != v.canPause
    val jumped = prev != null && kotlin.math.abs(v.positionMs - (prev.positionMs + (if (prev.playing) 200 else 0))) > 900
    if (changed || jumped || now - lastStateAt > 4000 || (prev != null && kotlin.math.abs(prev.durationMs - v.durationMs) > 1000)) {
      lastStateAt = now
      s.setMetadata(metadata(ctx, v))
      s.setPlaybackState(state(v))
    }

    // the notification itself only when what it shows changes
    val key = "${v.mode}|${v.text}|${v.playing}|${v.paused}|${v.muted}|${v.canPause}"
    if (key != lastNotifiedKey) {
      lastNotifiedKey = key
      when (v.mode) {
        Mode.LIVE -> {
          stopReadAloudService(ctx)
          runCatching { nm.cancel(NOTIFICATION_ID) }
          runCatching { nm.notify(LiveVoiceService.NOTIFICATION_ID, liveNotification(ctx, v.muted)) }
        }
        Mode.READ_ALOUD -> {
          val n = readAloudNotification(ctx, v)
          if (!serviceRunning) serviceRunning = RiviaVoiceService.start(ctx)
          runCatching { nm.notify(NOTIFICATION_ID, n) }
        }
        Mode.NONE -> Unit
      }
    }

    // paused for 10 minutes: she stops, and the player goes away
    if (v.mode == Mode.READ_ALOUD && v.paused) {
      if (pausedTimeout?.isActive != true) {
        pausedTimeout =
          scope.launch {
            delay(PAUSED_LIMIT_MS)
            AudioPlayerManager.getInstance(ctx).stopPlayback()
          }
      }
    } else {
      pausedTimeout?.cancel()
    }
  }

  private fun stopReadAloudService(ctx: Context) {
    if (serviceRunning) {
      serviceRunning = false
      RiviaVoiceService.stop(ctx)
    }
  }

  private fun metadata(ctx: Context, v: View): MediaMetadata =
    MediaMetadata.Builder()
      .putString(MediaMetadata.METADATA_KEY_TITLE, v.title)
      .putString(MediaMetadata.METADATA_KEY_ARTIST, v.text)
      .putString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE, v.title)
      .putString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE, v.text)
      .putBitmap(MediaMetadata.METADATA_KEY_ART, RiviaNotificationLook.orb(ctx))
      .putLong(MediaMetadata.METADATA_KEY_DURATION, if (v.mode == Mode.READ_ALOUD) v.durationMs else -1L)
      .build()

  /** What the system's media controls offer (Android 13+ builds the player from this). */
  internal fun state(v: View): PlaybackState {
    val b = PlaybackState.Builder()
    val st = if (v.playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED
    b.setState(st, v.positionMs, if (v.playing) 1f else 0f)
    when (v.mode) {
      Mode.READ_ALOUD ->
        b.setActions(
          PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
            PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_SEEK_TO or
            PlaybackState.ACTION_STOP
        )
      Mode.LIVE -> {
        b.setActions(
          if (v.canPause) PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE else 0L
        )
        b.addCustomAction(
          PlaybackState.CustomAction.Builder(
              CUSTOM_MUTE,
              if (v.muted) "Unmute your mic" else "Mute your mic",
              if (v.muted) R.drawable.ic_notify_mic_off else R.drawable.ic_notify_mic,
            )
            .build()
        )
        b.addCustomAction(
          PlaybackState.CustomAction.Builder(CUSTOM_END_LIVE, "End Live", R.drawable.ic_notify_end).build()
        )
      }
      Mode.NONE -> Unit
    }
    return b.build()
  }

  private fun openApp(ctx: Context): PendingIntent =
    PendingIntent.getActivity(
      ctx, 40,
      Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

  private fun serviceAction(ctx: Context, code: Int, action: String): PendingIntent =
    PendingIntent.getService(
      ctx, code, Intent(ctx, RiviaVoiceService::class.java).setAction(action),
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

  private fun liveAction(ctx: Context, code: Int, action: String): PendingIntent =
    PendingIntent.getService(
      ctx, code, Intent(ctx, LiveVoiceService::class.java).setAction(action),
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

  private fun mediaStyle(): Notification.MediaStyle =
    Notification.MediaStyle().also { style -> token?.let { style.setMediaSession(it) } }

  /** Reading a reply aloud: back a sentence, pause/play, forward a sentence. */
  fun readAloudNotification(ctx: Context, v: View): Notification {
    val playPause =
      if (v.playing) {
        Notification.Action.Builder(
          android.graphics.drawable.Icon.createWithResource(ctx, R.drawable.ic_notify_pause), "Pause",
          serviceAction(ctx, 41, RiviaVoiceService.ACTION_TOGGLE),
        ).build()
      } else {
        Notification.Action.Builder(
          android.graphics.drawable.Icon.createWithResource(ctx, R.drawable.ic_notify_play), "Play",
          serviceAction(ctx, 41, RiviaVoiceService.ACTION_TOGGLE),
        ).build()
      }
    val builder =
      Notification.Builder(ctx, CHANNEL_ID)
        .setContentTitle(v.title)
        .setContentText(v.text)
        .setContentIntent(openApp(ctx))
        .setDeleteIntent(serviceAction(ctx, 44, RiviaVoiceService.ACTION_STOP))
        .setOngoing(v.playing)
        .setOnlyAlertOnce(true)
        .setShowWhen(false)
        .setCategory(Notification.CATEGORY_TRANSPORT)
        .setVisibility(Notification.VISIBILITY_PUBLIC)
        .setColorized(true)
        .addAction(
          Notification.Action.Builder(
            android.graphics.drawable.Icon.createWithResource(ctx, R.drawable.ic_notify_back), "Back a sentence",
            serviceAction(ctx, 42, RiviaVoiceService.ACTION_BACK),
          ).build()
        )
        .addAction(playPause)
        .addAction(
          Notification.Action.Builder(
            android.graphics.drawable.Icon.createWithResource(ctx, R.drawable.ic_notify_forward), "Next sentence",
            serviceAction(ctx, 43, RiviaVoiceService.ACTION_FORWARD),
          ).build()
        )
        .setStyle(mediaStyle().setShowActionsInCompactView(0, 1, 2))
    RiviaNotificationLook.applyTo(builder, ctx)
    return builder.build()
  }

  /** Live's ongoing notification: pause her / go on (while she talks), mute or unmute your mic, end Live. */
  fun liveNotification(ctx: Context, muted: Boolean): Notification {
    val v = lastView?.takeIf { it.mode == Mode.LIVE }
    val pausedNow = v?.paused == true
    val actions = mutableListOf<Notification.Action>()
    if (v?.canPause == true) {
      actions +=
        Notification.Action.Builder(
          android.graphics.drawable.Icon.createWithResource(ctx, if (pausedNow) R.drawable.ic_notify_play else R.drawable.ic_notify_pause),
          if (pausedNow) "Go on" else "Pause her",
          serviceAction(ctx, 45, RiviaVoiceService.ACTION_TOGGLE),
        ).build()
    }
    actions +=
      Notification.Action.Builder(
        android.graphics.drawable.Icon.createWithResource(ctx, if (muted) R.drawable.ic_notify_mic_off else R.drawable.ic_notify_mic),
        if (muted) "Unmute" else "Mute",
        liveAction(ctx, 46, LiveVoiceService.ACTION_TOGGLE_MUTE),
      ).build()
    actions +=
      Notification.Action.Builder(
        android.graphics.drawable.Icon.createWithResource(ctx, R.drawable.ic_notify_end), "End",
        liveAction(ctx, 47, LiveVoiceService.ACTION_END),
      ).build()
    val builder =
      Notification.Builder(ctx, LiveVoiceService.CHANNEL_ID)
        .setContentTitle("Rivia · Live")
        .setContentText(v?.text ?: if (muted) "Your mic is muted" else "Listening")
        .setContentIntent(openApp(ctx))
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setShowWhen(false)
        .setCategory(Notification.CATEGORY_SERVICE)
        .setVisibility(Notification.VISIBILITY_PUBLIC)
        .setColorized(true)
    actions.forEach { builder.addAction(it) }
    builder.setStyle(mediaStyle().setShowActionsInCompactView(*actions.indices.toList().toIntArray()))
    RiviaNotificationLook.applyTo(builder, ctx)
    return builder.build()
  }
}
