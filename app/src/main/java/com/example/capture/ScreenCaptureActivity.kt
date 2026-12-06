package com.example.capture

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import com.example.MainActivity
import com.example.media.ImageStore
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * "Show Rivia" (Dec 6): an invisible screen that asks Android for permission to capture, grabs one frame of whatever
 * Jordan was looking at, saves it like any photo (ImageStore), and opens Rivia with it in the message bar. Nothing is
 * recorded: one picture, then the capture stops.
 */
class ScreenCaptureActivity : ComponentActivity() {
  companion object {
    const val ACTION_SHOW_RIVIA = "com.example.action.SHOW_RIVIA_SCREEN"
    const val EXTRA_IMAGE_PATH = "image_path"
  }

  private val consent =
    registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
      val data = result.data
      if (result.resultCode == RESULT_OK && data != null) capture(result.resultCode, data) else finish()
    }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    if (savedInstanceState == null) {
      val mpm = getSystemService(MediaProjectionManager::class.java)
      // Android 14+: offer only "entire screen", so it's one tap instead of picking an app first
      consent.launch(
        if (Build.VERSION.SDK_INT >= 34) {
          mpm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        } else {
          mpm.createScreenCaptureIntent()
        }
      )
    }
  }

  private fun capture(resultCode: Int, data: Intent) {
    lifecycleScope.launch {
      var projection: MediaProjection? = null
      var display: VirtualDisplay? = null
      var reader: ImageReader? = null
      try {
        ScreenCaptureService.start(this@ScreenCaptureActivity)
        withTimeoutOrNull(3_000) { ScreenCaptureService.ready.await() } ?: error("capture service didn't start")
        val mpm = getSystemService(MediaProjectionManager::class.java)
        val proj = mpm.getMediaProjection(resultCode, data) ?: error("no projection")
        projection = proj
        proj.registerCallback(object : MediaProjection.Callback() {}, Handler(Looper.getMainLooper()))
        val bounds = windowManager.maximumWindowMetrics.bounds
        val w = bounds.width()
        val h = bounds.height()
        val frames = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
        reader = frames
        display =
          proj.createVirtualDisplay(
            "rivia-show-screen", w, h, resources.displayMetrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, frames.surface, null, null,
          )
        // let Android's prompt fade away, then take the newest frame
        delay(500)
        var bitmap: Bitmap? = null
        repeat(15) {
          if (bitmap == null) {
            frames.acquireLatestImage()?.use { image ->
              val plane = image.planes[0]
              val rowPadding = plane.rowStride - plane.pixelStride * w
              val padded = Bitmap.createBitmap(w + rowPadding / plane.pixelStride, h, Bitmap.Config.ARGB_8888)
              padded.copyPixelsFromBuffer(plane.buffer)
              bitmap = Bitmap.createBitmap(padded, 0, 0, w, h)
            }
            if (bitmap == null) delay(100)
          }
        }
        val shot = bitmap ?: error("no frame")
        val file = ImageStore.save(this@ScreenCaptureActivity, shot) ?: error("couldn't save")
        startActivity(
          Intent(this@ScreenCaptureActivity, MainActivity::class.java)
            .setAction(ACTION_SHOW_RIVIA)
            .putExtra(EXTRA_IMAGE_PATH, file.absolutePath)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        )
      } catch (e: Exception) {
        Toast.makeText(this@ScreenCaptureActivity, "Couldn't capture the screen for Rivia.", Toast.LENGTH_SHORT).show()
      } finally {
        runCatching { display?.release() }
        runCatching { reader?.close() }
        runCatching { projection?.stop() }
        ScreenCaptureService.stop(this@ScreenCaptureActivity)
        finish()
      }
    }
  }
}
