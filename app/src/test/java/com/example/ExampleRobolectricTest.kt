package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.ai.GeminiVisionClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

  @Test
  fun `read string from context`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val appName = context.getString(R.string.app_name)
    assertEquals("المساعد البصري", appName)
  }

  @Test
  fun `parseResponse maps multiple valid targets`() {
    val client = GeminiVisionClient()
    val json =
      """
      {
        "found": true,
        "targets": [
          {"answerText": "الاختيار الأول", "normalizedX": 420, "normalizedY": 310},
          {"answerText": "الاختيار الثالث", "normalizedX": 420, "normalizedY": 780}
        ]
      }
      """
        .trimIndent()

    val result = client.parseResponse(json)
    assertTrue(result.found)
    assertEquals(2, result.targets.size)
    assertEquals(420, result.targets[0].normalizedX)
    assertEquals(780, result.targets[1].normalizedY)
  }

  @Test
  fun `parseResponse returns empty when no question found`() {
    val client = GeminiVisionClient()
    val result = client.parseResponse("""{"found": false, "targets": []}""")
    assertFalse(result.found)
    assertTrue(result.targets.isEmpty())
  }
}
