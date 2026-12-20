package com.example.ai

import android.util.Log
import com.google.firebase.Firebase
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

data class VisionTarget(
  val answerText: String,
  val normalizedX: Int,
  val normalizedY: Int,
)

data class VisionAnalysisResult(
  val found: Boolean,
  val targets: List<VisionTarget>,
)

class GeminiVisionClient {
  private val responseSchema =
    Schema.obj(
      properties =
        mapOf(
          "found" to
            Schema.boolean(
              description =
                "True if at least one multiple-choice question with options is clearly visible, otherwise false"
            ),
          "targets" to
            Schema.array(
              items =
                Schema.obj(
                  properties =
                    mapOf(
                      "answerText" to
                        Schema.string(description = "Text or label of the correct option"),
                      "normalizedX" to
                        Schema.integer(
                          description =
                            "Normalized horizontal center coordinate (0 to 1000) of the correct choice on screen"
                        ),
                      "normalizedY" to
                        Schema.integer(
                          description =
                            "Normalized vertical center coordinate (0 to 1000) of the correct choice on screen"
                        ),
                    )
                ),
              description = "Correct choice coordinates for every visible question on screen",
            ),
        )
    )

  private val systemPrompt =
    """
    افحص لقطة شاشة التابلت/الهاتف بالكامل بدقة عالية.
    إذا ظهر سؤال اختياري واحد أو عدة أسئلة اختيارية (في متصفح، موقع إلكتروني، ملف PDF، أو أي تطبيق):
    - حل كل سؤال بعناية وتأكد من الإجابة الصحيحة علمياً ولغوياً.
    - حدد بدقة مركز الاختيار الصحيح (الدائرة/المربع/نص الخيار) لكل سؤال في المصفوفة targets بإحداثيات نسبية من 0 إلى 1000:
      normalizedX (من اليسار 0 إلى اليمين 1000)
      normalizedY (من الأعلى 0 إلى الأسفل 1000).
    - إذا لم يوجد أي سؤال اختياري واضح في الشاشة الحالية فأرجع found: false و targets: [].
    - التزم تماماً بمخطط JSON المحدد دون أي نص إضافي.
    """
      .trimIndent()

  private val model by lazy {
    Firebase.ai.generativeModel(
      modelName = "gemini-3.5-flash-lite",
      generationConfig =
        generationConfig {
          responseMimeType = "application/json"
          responseSchema = this@GeminiVisionClient.responseSchema
        },
      systemInstruction = content { text(systemPrompt) },
    )
  }

  suspend fun analyzeScreenshot(jpegBytes: ByteArray): VisionAnalysisResult {
    return try {
      val response =
        withTimeout(REQUEST_TIMEOUT_MS) {
          model.generateContent(
            content {
              inlineData(jpegBytes, "image/jpeg")
              text("حلل هذه اللقطة وحدد إحداثيات الإجابة الصحيحة لكل سؤال ظاهر.")
            }
          )
        }
      val rawJson = response.text
      if (rawJson.isNullOrBlank()) {
        Log.w(TAG, "Model returned blank response")
        VisionAnalysisResult(found = false, targets = emptyList())
      } else {
        parseResponse(rawJson)
      }
    } catch (e: TimeoutCancellationException) {
      Log.w(TAG, "Gemini vision request timed out", e)
      throw e
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Log.e(TAG, "Gemini vision request failed", e)
      throw e
    }
  }

  internal fun parseResponse(jsonString: String): VisionAnalysisResult {
    val root = JSONObject(jsonString)
    val found = root.optBoolean("found", false)
    val targetsArray = root.optJSONArray("targets")
    if (!found || targetsArray == null || targetsArray.length() == 0) {
      return VisionAnalysisResult(found = false, targets = emptyList())
    }

    val targets = buildList {
      for (i in 0 until targetsArray.length()) {
        val item = targetsArray.optJSONObject(i) ?: continue
        val answerText = item.optString("answerText", "")
        val nx = item.optInt("normalizedX", -1)
        val ny = item.optInt("normalizedY", -1)
        if (nx in 0..1000 && ny in 0..1000) {
          add(VisionTarget(answerText = answerText, normalizedX = nx, normalizedY = ny))
        }
      }
    }

    return VisionAnalysisResult(
      found = targets.isNotEmpty(),
      targets = targets,
    )
  }

  companion object {
    private const val TAG = "GeminiVisionClient"
    private const val REQUEST_TIMEOUT_MS = 30_000L
  }
}
