package com.example.capture

import android.app.PendingIntent
import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.example.R

/**
 * The "Show Rivia" quick-settings tile (Jordan, Dec 6: "Let's give rivia the ability you see my screen and images").
 * From any app: pull down quick settings, tap it, allow Android's screen-capture prompt, and Rivia opens with that
 * screen in the message bar.
 */
class ShowRiviaTileService : TileService() {
  companion object {
    /** Android 13+ can add the tile with one prompt; older Android needs the quick-settings editor. */
    fun canAskToAdd(): Boolean = Build.VERSION.SDK_INT >= 33

    /** Shows Android's "Add tile" prompt and reports the outcome in plain words. */
    fun askToAdd(context: Context, onResult: (String) -> Unit) {
      if (Build.VERSION.SDK_INT < 33) {
        onResult("Swipe down twice, tap the pencil, and drag Show Rivia into your tiles.")
        return
      }
      val sbm = context.getSystemService(StatusBarManager::class.java)
      sbm.requestAddTileService(
        ComponentName(context, ShowRiviaTileService::class.java),
        "Show Rivia",
        Icon.createWithResource(context, R.drawable.ic_notification_orb),
        context.mainExecutor,
      ) { code ->
        onResult(
          when (code) {
            StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED -> "Show Rivia is in your quick settings."
            StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED -> "Show Rivia is already in your quick settings."
            StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED -> "Not added."
            else -> "Android didn't show the prompt. Swipe down twice, tap the pencil, and drag Show Rivia in."
          }
        )
      }
    }
  }

  override fun onStartListening() {
    super.onStartListening()
    qsTile?.apply {
      state = Tile.STATE_INACTIVE
      label = "Show Rivia"
      subtitle = "This screen"
      updateTile()
    }
  }

  override fun onClick() {
    super.onClick()
    val intent = Intent(this, ScreenCaptureActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    if (Build.VERSION.SDK_INT >= 34) {
      startActivityAndCollapse(
        PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
      )
    } else {
      @Suppress("DEPRECATION", "StartActivityAndCollapseDeprecated")
      startActivityAndCollapse(intent)
    }
  }
}
