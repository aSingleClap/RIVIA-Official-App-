package com.example.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder

/**
 * Section 6: Single foreground service declared with
 * android:foregroundServiceType="microphone|mediaPlayback",
 * started from the Live screen with an ongoing notification that has Mute and End buttons.
 */
class LiveVoiceService : Service() {
  companion object {
    const val CHANNEL_ID = "rivia_live_voice_channel"
    const val NOTIFICATION_ID = 4101
    const val ACTION_START = "observer.rivia.app.action.START_LIVE"
    const val ACTION_TOGGLE_MUTE = "observer.rivia.app.action.TOGGLE_MUTE"
    const val ACTION_END = "observer.rivia.app.action.END_LIVE"

    fun start(context: Context) {
      try {
        val intent =
          Intent(context, LiveVoiceService::class.java).apply {
            action = ACTION_START
          }
        context.startForegroundService(intent)
      } catch (_: Throwable) {
        // If OS blocks background FGS start, still start the in-process LiveSessionManager
        LiveSessionManager.onServiceStarted()
      }
    }

    fun stop(context: Context) {
      try {
        val intent = Intent(context, LiveVoiceService::class.java)
        context.stopService(intent)
      } catch (_: Throwable) {}
      LiveSessionManager.onServiceStopped()
    }
  }

  override fun onCreate() {
    super.onCreate()
    createNotificationChannel()
    com.example.notify.RiviaVoiceSession.start(this)
  }

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    when (intent?.action) {
      ACTION_TOGGLE_MUTE -> {
        LiveSessionManager.toggleMute()
        val isMuted = LiveSessionManager.uiState.value.isMuted
        runCatching {
          val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
          nm.notify(NOTIFICATION_ID, buildNotification(isMuted))
        }
      }
      ACTION_END -> {
        LiveSessionManager.onServiceStopped()
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelf()
      }
      else -> {
        val notification = buildNotification(isMuted = false)
        var startedForeground = false
        try {
          startForeground(
            NOTIFICATION_ID,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or
              ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
          )
          startedForeground = true
        } catch (_: Throwable) {
          try {
            startForeground(
              NOTIFICATION_ID,
              notification,
              ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
            )
            startedForeground = true
          } catch (_: Throwable) {
            runCatching { stopSelf() }
          }
        }
        LiveSessionManager.onServiceStarted()
        if (!startedForeground) {
          return START_NOT_STICKY
        }
      }
    }
    return START_NOT_STICKY
  }

  override fun onDestroy() {
    LiveSessionManager.onServiceStopped()
    super.onDestroy()
  }

  override fun onBind(intent: Intent?): IBinder? = null

  private fun createNotificationChannel() {
    runCatching {
      val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
      val channel =
        NotificationChannel(
          CHANNEL_ID,
          "Rivia Live",
          NotificationManager.IMPORTANCE_LOW,
        ).apply {
          description = "Ongoing hands-free voice session with Rivia"
          setShowBadge(false)
        }
      nm.createNotificationChannel(channel)
    }
  }

  // Dec 6 (Jordan: "a live notification that allows me to control playback and live mode ... update the
  // notifications to match rivias current ui theme including the orb"): her media-style Live controls (pause her while
  // she talks, mute, end), her orb and her black. RiviaVoiceSession keeps it up to date.
  private fun buildNotification(isMuted: Boolean): Notification {
    com.example.notify.RiviaVoiceSession.start(this)
    return com.example.notify.RiviaVoiceSession.liveNotification(this, isMuted)
  }
}
