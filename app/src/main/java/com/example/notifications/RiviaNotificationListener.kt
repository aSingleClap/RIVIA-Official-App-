package com.example.notifications

import android.app.Notification
import android.content.Context
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat

/**
 * Pure read-only notification intake used by [RiviaNotificationListener] and unit tests.
 *
 * Strictly read-only: inspects incoming notification fields in memory, updates the in-memory seen
 * apps list, and adds to the in-memory ring buffer ONLY when the package (and optional contact
 * list) is explicitly allowed by the user. Never persists or logs notification text.
 */
object NotificationIngest {
  fun resolveAppLabel(context: Context, packageName: String): String =
    runCatching {
      val pm = context.packageManager
      val appInfo = pm.getApplicationInfo(packageName, 0)
      pm.getApplicationLabel(appInfo).toString().trim().ifBlank { packageName }
    }.getOrDefault(packageName)

  fun isMessagingMetadata(notification: Notification): Boolean {
    if (notification.category == Notification.CATEGORY_MESSAGE) return true
    val template = notification.extras?.getString(Notification.EXTRA_TEMPLATE).orEmpty()
    return template.contains("MessagingStyle", ignoreCase = true)
  }

  /**
   * Processes one incoming notification. Returns true if it was added to [buffer], false if
   * skipped or dropped.
   */
  fun onNotification(
    packageName: String?,
    appLabel: String,
    ownPackageName: String,
    isOngoing: Boolean,
    notification: Notification?,
    postTimeMs: Long,
    settings: NotificationFilterSettings,
    buffer: NotificationBuffer = NotificationBuffer.shared,
    seenStore: NotificationSeenStore = NotificationSeenStore.shared,
    nowMs: Long = System.currentTimeMillis(),
  ): Boolean {
    val pkg = packageName?.trim().orEmpty()
    if (pkg.isEmpty() || pkg == ownPackageName) return false
    if (notification == null) return false

    val flags = notification.flags
    if (
      isOngoing ||
        (flags and Notification.FLAG_ONGOING_EVENT) != 0 ||
        (flags and Notification.FLAG_FOREGROUND_SERVICE) != 0
    ) {
      return false
    }
    if ((flags and Notification.FLAG_GROUP_SUMMARY) != 0) return false

    val label = appLabel.trim().ifBlank { pkg }
    val metaMessaging = isMessagingMetadata(notification)

    // Record ONLY package name, app label, and messaging flag (never content) so the filter page
    // can list apps that have posted notifications.
    seenStore.recordSeenApp(packageName = pkg, appLabel = label, looksLikeMessaging = metaMessaging)

    // Drop immediately if the package is not explicitly allowed.
    if (!settings.isPackageAllowed(pkg)) return false

    val extras = notification.extras
    val fallbackTitle =
      extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
    val fallbackText =
      extras?.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim()?.ifBlank { null }
        ?: extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()

    val messagingStyle =
      runCatching {
        NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification)
      }.getOrNull()

    val looksLikeMessaging = metaMessaging || messagingStyle != null
    if (looksLikeMessaging && !metaMessaging) {
      seenStore.recordSeenApp(packageName = pkg, appLabel = label, looksLikeMessaging = true)
    }

    val sender: String
    val text: String
    if (messagingStyle != null) {
      val lastMsg = messagingStyle.messages.lastOrNull()
      val msgSender =
        lastMsg?.person?.name?.toString()?.trim()?.ifBlank { null }
          ?: messagingStyle.conversationTitle?.toString()?.trim()?.ifBlank { null }
          ?: fallbackTitle
      val msgText = lastMsg?.text?.toString()?.trim()?.ifBlank { null } ?: fallbackText
      sender = msgSender
      text = msgText
    } else {
      sender = fallbackTitle
      text = fallbackText
    }

    if (looksLikeMessaging && sender.isNotBlank()) {
      seenStore.recordSeenSender(pkg, sender)
    }

    if (!settings.isSenderAllowed(pkg, sender)) return false
    if (sender.isBlank() && text.isBlank()) return false

    val effectivePostTime = if (postTimeMs > 0L) postTimeMs else nowMs
    buffer.add(
      item =
        CapturedNotification(
          packageName = pkg,
          appLabel = label,
          sender = sender,
          text = text.take(NotificationBuffer.MAX_TEXT_CHARS),
          postTimeMs = effectivePostTime,
        ),
      nowMs = nowMs,
    )
    return true
  }
}

/**
 * Read-only NotificationListenerService for Notifications for Rivia.
 *
 * Keeps allowed notifications strictly in the process's in-memory [NotificationBuffer].
 * Never dismisses, snoozes, marks read, or triggers any notification button or reply.
 */
class RiviaNotificationListener : NotificationListenerService() {
  companion object {
    @Volatile var isConnected: Boolean = false
      private set

    fun isAccessGranted(context: Context): Boolean =
      runCatching {
        NotificationManagerCompat.getEnabledListenerPackages(context)
          .contains(context.packageName)
      }.getOrDefault(false)
  }

  override fun onCreate() {
    super.onCreate()
    runCatching { NotificationFilterStore.getInstance(applicationContext) }
  }

  override fun onListenerConnected() {
    super.onListenerConnected()
    isConnected = true
    runCatching { NotificationFilterStore.getInstance(applicationContext) }
  }

  override fun onListenerDisconnected() {
    isConnected = false
    super.onListenerDisconnected()
  }

  override fun onNotificationPosted(sbn: StatusBarNotification?) {
    if (sbn == null) return
    val pkg = sbn.packageName?.trim().orEmpty()
    if (pkg.isEmpty() || pkg == applicationContext.packageName) return
    val settings = NotificationFilterStore.getInstance(applicationContext).currentSettings.value
    val label = NotificationIngest.resolveAppLabel(applicationContext, pkg)
    NotificationIngest.onNotification(
      packageName = pkg,
      appLabel = label,
      ownPackageName = applicationContext.packageName,
      isOngoing = sbn.isOngoing,
      notification = sbn.notification,
      postTimeMs = sbn.postTime,
      settings = settings,
      buffer = NotificationBuffer.shared,
      seenStore = NotificationSeenStore.shared,
    )
  }
}
