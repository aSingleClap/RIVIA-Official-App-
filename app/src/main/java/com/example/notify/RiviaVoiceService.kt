package com.example.notify

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import com.example.audio.AudioPlayerManager

/**
 * Dec 6: keeps Rivia's read-aloud going after Jordan leaves the app (Android may otherwise freeze the app mid-sentence)
 * and owns her voice notification while it lasts. RiviaVoiceSession starts and stops it; the notification's buttons
 * land here too. Live keeps its own service (LiveVoiceService).
 */
class RiviaVoiceService : Service() {
  companion object {
    const val ACTION_TOGGLE = "observer.rivia.app.action.VOICE_TOGGLE"
    const val ACTION_BACK = "observer.rivia.app.action.VOICE_BACK"
    const val ACTION_FORWARD = "observer.rivia.app.action.VOICE_FORWARD"
    const val ACTION_STOP = "observer.rivia.app.action.VOICE_STOP"

    /** True when it's running in the foreground. Android doesn't allow it from the background; then false. */
    fun start(context: Context): Boolean =
      runCatching { context.startForegroundService(Intent(context, RiviaVoiceService::class.java)) }.isSuccess

    fun stop(context: Context) {
      runCatching { context.stopService(Intent(context, RiviaVoiceService::class.java)) }
    }
  }

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    val player = AudioPlayerManager.getInstance(this)
    when (intent?.action) {
      ACTION_TOGGLE, ACTION_BACK, ACTION_FORWARD, ACTION_STOP -> {
        when (intent.action) {
          ACTION_TOGGLE -> player.togglePausePlayback()
          ACTION_BACK -> player.skipSentence(-1)
          ACTION_FORWARD -> player.skipSentence(1)
          else -> player.stopPlayback()
        }
        // a button pressed while this isn't holding a read-aloud (Live's pause): don't stay started
        if (!RiviaVoiceSession.serviceRunning) stopSelf(startId)
      }
      else -> {
        RiviaVoiceSession.start(this)
        val v =
          RiviaVoiceSession.viewOf(
            player.playback.value, player.isSpeaking.value, player.isPausedByUser.value,
            com.example.service.LiveSessionManager.uiState.value,
          )
        val shown = if (v.mode == RiviaVoiceSession.Mode.READ_ALOUD) v else v.copy(title = "Rivia", text = "Reading her reply")
        runCatching {
          startForeground(
            RiviaVoiceSession.NOTIFICATION_ID,
            RiviaVoiceSession.readAloudNotification(this, shown),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
          )
        }.onFailure { stopSelf() }
      }
    }
    return START_NOT_STICKY
  }
}
