package com.example

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.service.quicksettings.TileService
import androidx.test.core.app.ApplicationProvider
import com.example.capture.ScreenCaptureService
import com.example.capture.ShowRiviaTileService
import com.example.media.ImageStore
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Dec 6 (Jordan: "Let's give rivia the ability you see my screen and images", Screen = "Both"): the "Show Rivia"
 * quick-settings tile. Android only lists a tile whose service asks for BIND_QUICK_SETTINGS_TILE and answers QS_TILE,
 * and only lets the screen be captured from a foreground service of type mediaProjection; the screenshot reaches the
 * chat through MainActivity, which other apps can open, so only pictures in Rivia's own image folder are taken.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ShowRiviaTest {
  private val context = ApplicationProvider.getApplicationContext<Context>()

  @Test
  fun tileIsListedForQuickSettings() {
    val found =
      context.packageManager.queryIntentServices(Intent(TileService.ACTION_QS_TILE).setPackage(context.packageName), 0)
    val tile = found.singleOrNull { it.serviceInfo.name == ShowRiviaTileService::class.java.name }
    assertNotNull("the Show Rivia tile answers QS_TILE", tile)
    assertEquals(Manifest.permission.BIND_QUICK_SETTINGS_TILE, tile!!.serviceInfo.permission)
    assertTrue("only the system can bind it, so it must be exported", tile.serviceInfo.exported)
  }

  @Test
  fun captureRunsAsAScreenCaptureService() {
    val info = context.packageManager.getServiceInfo(ComponentName(context, ScreenCaptureService::class.java), 0)
    assertFalse("no other app can start the capture", info.exported)
    assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION, info.foregroundServiceType)
  }

  @Test
  fun onlyRiviasOwnPicturesAreTaken() {
    val shot = Bitmap.createBitmap(40, 80, Bitmap.Config.ARGB_8888)
    val saved = runBlocking { ImageStore.save(context, shot) }!!
    assertTrue("a screenshot Rivia saved is taken", ImageStore.isOurs(context, saved.absolutePath))

    val db = File(context.filesDir.parentFile, "databases/rivia.jpg").apply { parentFile?.mkdirs(); writeText("x") }
    assertFalse("a file outside her image folder isn't", ImageStore.isOurs(context, db.absolutePath))
    val sneaky = File(ImageStore.folder(context), "../../databases/rivia.jpg").path
    assertFalse("nor one reached with ../", ImageStore.isOurs(context, sneaky))
    val notJpg = File(ImageStore.folder(context), "notes.txt").apply { writeText("x") }
    assertFalse("nor something that isn't a .jpg", ImageStore.isOurs(context, notJpg.absolutePath))
    assertFalse("nor a file that isn't there", ImageStore.isOurs(context, File(ImageStore.folder(context), "gone.jpg").path))
    assertFalse(ImageStore.isOurs(context, ""))
  }
}
