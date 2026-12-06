package com.example

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import com.example.data.MessageEntity
import com.example.media.ImageStore
import com.example.network.GeminiInteractionsClient
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Dec 6 (Jordan: "Let's give rivia the ability you see my screen and images"): a message with photos goes to Gemini as
 * the Interactions API documents it, text then {"type":"image","data":<base64>,"mime_type":"image/jpeg"} per photo;
 * a message without photos is sent exactly as before (plain text content).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ImageInputTest {
  private val context: Context = ApplicationProvider.getApplicationContext()

  private fun photo(): File {
    val bmp = Bitmap.createBitmap(2400, 1200, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(40, 90, 160)) }
    return assertNotNull_(runBlocking { ImageStore.save(context, bmp) })
  }

  private fun <T> assertNotNull_(v: T?): T {
    assertNotNull(v)
    return v!!
  }

  @Test
  fun aPhotoIsDownsizedAndSentAsAnImagePart() {
    val f = photo()
    val bmp = android.graphics.BitmapFactory.decodeFile(f.absolutePath)
    assertEquals("downsized to 1600 on the long side", 1600, maxOf(bmp.width, bmp.height))

    val client = GeminiInteractionsClient()
    val input = client.buildSingleTurnInput("What do you see?", listOf(f.absolutePath))
    val step = input.getJSONObject(0)
    assertEquals("user_input", step.getString("type"))
    val parts = step.getJSONArray("content")
    assertEquals("text", parts.getJSONObject(0).getString("type"))
    assertEquals("What do you see?", parts.getJSONObject(0).getString("text"))
    assertEquals("image", parts.getJSONObject(1).getString("type"))
    assertEquals("image/jpeg", parts.getJSONObject(1).getString("mime_type"))
    assertTrue(parts.getJSONObject(1).getString("data").length > 100)

    val plain = client.buildSingleTurnInput("Hi").getJSONObject(0)
    assertEquals("no photo: plain text content, as before", "Hi", plain.getString("content"))

    val photoOnly = client.buildSingleTurnInput("", listOf(f.absolutePath)).getJSONObject(0).getJSONArray("content")
    assertEquals("a photo with no words: just the image", "image", photoOnly.getJSONObject(0).getString("type"))
  }

  @Test
  fun fullConversationResendsEarlierPhotos() {
    val f = photo()
    val earlier =
      MessageEntity(id = "u1", chatId = "c", role = "user", content = "Look at this", imagePaths = f.absolutePath, createdAt = 1L)
    val steps = GeminiInteractionsClient().buildFullConversationSteps(listOf(earlier), "And now?")
    val first = steps.getJSONObject(0).getJSONArray("content")
    assertEquals("image", first.getJSONObject(1).getString("type"))
    assertEquals("And now?", steps.getJSONObject(1).getString("content"))
  }
}
