package com.example.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.util.Base64
import java.io.File
import java.util.UUID
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Photos and screenshots Jordan shows Rivia (Dec 6: "Let's give rivia the ability you see my screen and images").
 * Every image is copied into the app's own storage the moment it arrives (picked, shared in, or captured), so it can't
 * vanish when the sending app takes its permission back. Stored as JPEG, at most 1600 px on the longest side (about
 * 0.3-1 MB), well inside Gemini's 20 MB request limit. Kept with the chat ("Keep everywhere").
 */
object ImageStore {
  const val MAX_SIDE = 1600
  const val JPEG_QUALITY = 85
  const val MAX_PER_MESSAGE = 4

  fun folder(context: Context): File = File(context.filesDir, "images").apply { mkdirs() }

  /**
   * True only for a .jpg Rivia saved in her own image folder. The "Show Rivia" hand-off arrives through MainActivity,
   * which other apps can open too, so a path from an intent is checked here before it's read, sent or deleted.
   */
  fun isOurs(context: Context, path: String): Boolean =
    runCatching {
      val f = File(path).canonicalFile
      f.parentFile == folder(context).canonicalFile && f.name.endsWith(".jpg") && f.isFile
    }.getOrDefault(false)

  /** Copies the image at [uri] in, downsized; null when it can't be read as an image. */
  suspend fun import(context: Context, uri: Uri): File? =
    withContext(Dispatchers.IO) {
      runCatching {
        val bitmap =
          ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
            val w = info.size.width
            val h = info.size.height
            val scale = min(1f, MAX_SIDE.toFloat() / max(w, h).coerceAtLeast(1))
            if (scale < 1f) {
              decoder.setTargetSize((w * scale).roundToInt().coerceAtLeast(1), (h * scale).roundToInt().coerceAtLeast(1))
            }
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
          }
        writeJpeg(context, bitmap)
      }.getOrNull()
    }

  /** Saves a bitmap already in memory (a screen capture), downsized; null on failure. */
  suspend fun save(context: Context, bitmap: Bitmap): File? =
    withContext(Dispatchers.IO) {
      runCatching {
        val w = bitmap.width
        val h = bitmap.height
        val scale = min(1f, MAX_SIDE.toFloat() / max(w, h).coerceAtLeast(1))
        val sized =
          if (scale < 1f) {
            Bitmap.createScaledBitmap(bitmap, (w * scale).roundToInt().coerceAtLeast(1), (h * scale).roundToInt().coerceAtLeast(1), true)
          } else {
            bitmap
          }
        writeJpeg(context, sized)
      }.getOrNull()
    }

  private fun writeJpeg(context: Context, bitmap: Bitmap): File {
    val out = File(folder(context), UUID.randomUUID().toString() + ".jpg")
    out.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, it) }
    return out
  }

  /** Width and height in pixels, read from the file's header only (cheap); null when it isn't a readable image. */
  fun pixelSize(path: String): Pair<Int, Int>? =
    runCatching {
      val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
      android.graphics.BitmapFactory.decodeFile(path, o)
      if (o.outWidth > 0 && o.outHeight > 0) o.outWidth to o.outHeight else null
    }.getOrNull()

  /** A message keeps its images as one path per line ("" for none). */
  fun pathsOf(joined: String?): List<String> = joined.orEmpty().split('\n').map { it.trim() }.filter { it.isNotEmpty() }

  fun join(paths: List<String>): String = paths.joinToString("\n")

  /** The image's bytes as base64 for Gemini; null when the file is gone. */
  fun base64(path: String): String? =
    runCatching { File(path).takeIf { it.isFile }?.readBytes()?.let { Base64.encodeToString(it, Base64.NO_WRAP) } }
      .getOrNull()
}
