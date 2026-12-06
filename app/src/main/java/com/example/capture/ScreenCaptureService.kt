package com.example.capture

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.example.R
import kotlinx.coroutines.CompletableDeferred

/**
 * Android 14+ only lets an app capture the screen while it runs a foreground service of type mediaProjection. This one
 * runs for the second or so it takes to grab one frame for "Show Rivia", with a notification saying so, then stops.
 */
class ScreenCaptureService : Service() {
  companion object {
    private const val CHANNEL = "rivia_show_screen"
    private const val NOTIFICATION_ID = 4502
    /** Completed once the service is in the foreground (the capture may start). */
    @Volatile var ready = CompletableDeferred<Unit>()

    fun start(context: Context) {
      ready = CompletableDeferred()
      context.startForegroundService(Intent(context, ScreenCaptureService::class.java))
    }

    fun stop(context: Context) {
      context.stopService(Intent(context, ScreenCaptureService::class.java))
    }
  }

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    val nm = getSystemService(NotificationManager::class.java)
    nm.createNotificationChannel(NotificationChannel(CHANNEL, "Show Rivia your screen", NotificationManager.IMPORTANCE_LOW))
    val notification =
      NotificationCompat.Builder(this, CHANNEL)
        .setSmallIcon(R.drawable.ic_notification_orb)
        .setLargeIcon(com.example.notify.RiviaNotificationLook.orb(this))
        .setColor(com.example.notify.RiviaNotificationLook.COLOR)
        .setContentTitle("Showing Rivia your screen")
        .setContentText("One picture of this screen, then it stops.")
        .setOngoing(true)
        .build()
    ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
    ready.complete(Unit)
    return START_NOT_STICKY
  }
}
