package com.example.service

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.DisplayMetrics
import android.util.Log
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import androidx.core.content.IntentCompat
import com.example.MainActivity
import com.example.R
import com.example.ai.GeminiVisionClient
import com.example.overlay.OverlayViewManager
import com.example.overlay.ScreenDotTarget
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class ScreenAssistantService : Service() {

  private data class ScreenMetrics(
    val width: Int,
    val height: Int,
    val densityDpi: Int,
  )

  private data class CapturedFrame(
    val jpegBytes: ByteArray,
    val screenWidth: Int,
    val screenHeight: Int,
  )

  private val serviceScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
  private var captureJob: Job? = null

  private var mediaProjectionManager: MediaProjectionManager? = null
  private var mediaProjection: MediaProjection? = null
  private var virtualDisplay: VirtualDisplay? = null
  private var imageReader: ImageReader? = null

  private lateinit var overlayViewManager: OverlayViewManager
  private val visionClient by lazy { GeminiVisionClient() }

  private val isStopping = AtomicBoolean(false)
  private val virtualDisplayLock = Any()

  @Volatile private var currentWidth: Int = 0
  @Volatile private var currentHeight: Int = 0
  @Volatile private var currentDensityDpi: Int = 0

  private val projectionCallback =
    object : MediaProjection.Callback() {
      override fun onStop() {
        Log.i(TAG, "MediaProjection stopped by system or user")
        stopEverything()
      }
    }

  override fun onCreate() {
    super.onCreate()
    mediaProjectionManager = getSystemService(MediaProjectionManager::class.java)
    overlayViewManager = OverlayViewManager(applicationContext)
    createNotificationChannel()
  }

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    if (intent?.action == ACTION_STOP) {
      stopEverything()
      return START_NOT_STICKY
    }

    val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
      ?: Activity.RESULT_CANCELED
    val resultData =
      intent?.let { IntentCompat.getParcelableExtra(it, EXTRA_RESULT_DATA, Intent::class.java) }

    if (resultCode != Activity.RESULT_OK || resultData == null) {
      Log.e(TAG, "Invalid MediaProjection permission result; stopping service")
      stopEverything()
      return START_NOT_STICKY
    }

    isStopping.set(false)
    val notification = buildOngoingNotification()
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      startForeground(
        NOTIFICATION_ID,
        notification,
        ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION,
      )
    } else {
      startForeground(NOTIFICATION_ID, notification)
    }

    startProjectionAndLoop(resultCode, resultData)
    return START_NOT_STICKY
  }

  override fun onConfigurationChanged(newConfig: Configuration) {
    super.onConfigurationChanged(newConfig)
    val metrics = readRealScreenMetrics()
    if (metrics.width != currentWidth || metrics.height != currentHeight) {
      Log.d(TAG, "Screen orientation/bounds changed: ${metrics.width}x${metrics.height}")
      rebuildVirtualDisplaySurface(metrics)
    }
  }

  private fun startProjectionAndLoop(resultCode: Int, resultData: Intent) {
    val manager = mediaProjectionManager
    if (manager == null) {
      stopEverything()
      return
    }

    val projection =
      try {
        manager.getMediaProjection(resultCode, resultData)
      } catch (e: Exception) {
        Log.e(TAG, "Failed to obtain MediaProjection", e)
        null
      }

    if (projection == null) {
      stopEverything()
      return
    }

    mediaProjection = projection
    projection.registerCallback(projectionCallback, Handler(Looper.getMainLooper()))

    val metrics = readRealScreenMetrics()
    setupVirtualDisplay(projection, metrics)

    AssistantServiceState.setRunning(true)

    captureJob?.cancel()
    captureJob =
      serviceScope.launch {
        // Give VirtualDisplay a short moment to emit the first frame
        delay(400L)
        while (isActive && !isStopping.get()) {
          var loopDelayMs = LOOP_INTERVAL_MS
          try {
            val frame = synchronized(virtualDisplayLock) {
              imageReader?.let { captureScaledJpeg(it) }
            }

            if (frame != null) {
              val result = visionClient.analyzeScreenshot(frame.jpegBytes)
              if (result.found && result.targets.isNotEmpty()) {
                val mappedTargets =
                  result.targets.map { target ->
                    ScreenDotTarget(
                      x = (target.normalizedX / 1000f) * frame.screenWidth,
                      y = (target.normalizedY / 1000f) * frame.screenHeight,
                      answerText = target.answerText,
                    )
                  }
                overlayViewManager.showTargets(mappedTargets)
                AssistantServiceState.updateAnalysis(mappedTargets.size)
              } else {
                AssistantServiceState.updateAnalysis(0)
              }
            } else {
              loopDelayMs = NO_FRAME_RETRY_MS
            }
          } catch (e: CancellationException) {
            throw e
          } catch (e: Exception) {
            Log.w(TAG, "Analysis cycle error (continuing background loop)", e)
            AssistantServiceState.reportTransientError(e.localizedMessage)
            loopDelayMs = ERROR_BACKOFF_MS
          }
          delay(loopDelayMs)
        }
      }
  }

  private fun setupVirtualDisplay(projection: MediaProjection, metrics: ScreenMetrics) {
    synchronized(virtualDisplayLock) {
      currentWidth = metrics.width
      currentHeight = metrics.height
      currentDensityDpi = metrics.densityDpi

      imageReader?.close()
      imageReader =
        ImageReader.newInstance(
          metrics.width,
          metrics.height,
          PixelFormat.RGBA_8888,
          MAX_IMAGES,
        )

      virtualDisplay?.release()
      virtualDisplay =
        projection.createVirtualDisplay(
          VIRTUAL_DISPLAY_NAME,
          metrics.width,
          metrics.height,
          metrics.densityDpi,
          DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
          imageReader!!.surface,
          null,
          null,
        )
    }
  }

  private fun rebuildVirtualDisplaySurface(metrics: ScreenMetrics) {
    synchronized(virtualDisplayLock) {
      val display = virtualDisplay ?: return
      currentWidth = metrics.width
      currentHeight = metrics.height
      currentDensityDpi = metrics.densityDpi

      val newReader =
        ImageReader.newInstance(
          metrics.width,
          metrics.height,
          PixelFormat.RGBA_8888,
          MAX_IMAGES,
        )
      display.resize(metrics.width, metrics.height, metrics.densityDpi)
      display.surface = newReader.surface
      imageReader?.close()
      imageReader = newReader
    }
  }

  private fun captureScaledJpeg(reader: ImageReader): CapturedFrame? {
    val image = reader.acquireLatestImage() ?: return null
    var paddedBitmap: Bitmap? = null
    var croppedBitmap: Bitmap? = null
    var scaledBitmap: Bitmap? = null
    return try {
      val plane = image.planes.firstOrNull() ?: return null
      val buffer = plane.buffer
      val pixelStride = plane.pixelStride
      val rowStride = plane.rowStride
      val width = image.width
      val height = image.height
      if (width <= 0 || height <= 0 || pixelStride <= 0) return null

      val rowPadding = rowStride - pixelStride * width
      val bitmapWidth = width + (rowPadding / pixelStride)
      paddedBitmap = Bitmap.createBitmap(bitmapWidth, height, Bitmap.Config.ARGB_8888)
      paddedBitmap.copyPixelsFromBuffer(buffer)

      croppedBitmap =
        if (bitmapWidth != width) {
          Bitmap.createBitmap(paddedBitmap, 0, 0, width, height)
        } else {
          paddedBitmap
        }

      scaledBitmap = scaleDownIfNeeded(croppedBitmap, MAX_IMAGE_DIMENSION_PX)
      val out = ByteArrayOutputStream()
      scaledBitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
      CapturedFrame(
        jpegBytes = out.toByteArray(),
        screenWidth = width,
        screenHeight = height,
      )
    } finally {
      if (scaledBitmap != null && scaledBitmap !== croppedBitmap && scaledBitmap !== paddedBitmap) {
        scaledBitmap.recycle()
      }
      if (croppedBitmap != null && croppedBitmap !== paddedBitmap) {
        croppedBitmap.recycle()
      }
      paddedBitmap?.recycle()
      image.close()
    }
  }

  private fun scaleDownIfNeeded(source: Bitmap, maxDimension: Int): Bitmap {
    val longestEdge = max(source.width, source.height)
    if (longestEdge <= maxDimension) return source

    val scale = maxDimension.toFloat() / longestEdge.toFloat()
    val targetWidth = (source.width * scale).roundToInt().coerceAtLeast(1)
    val targetHeight = (source.height * scale).roundToInt().coerceAtLeast(1)
    return Bitmap.createScaledBitmap(source, targetWidth, targetHeight, true)
  }

  private fun readRealScreenMetrics(): ScreenMetrics {
    val wm = getSystemService(WindowManager::class.java)
    val densityDpi = resources.displayMetrics.densityDpi
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
      val bounds = wm.currentWindowMetrics.bounds
      ScreenMetrics(
        width = bounds.width().coerceAtLeast(1),
        height = bounds.height().coerceAtLeast(1),
        densityDpi = densityDpi,
      )
    } else {
      val metrics = DisplayMetrics()
      @Suppress("DEPRECATION")
      wm.defaultDisplay.getRealMetrics(metrics)
      ScreenMetrics(
        width = metrics.widthPixels.coerceAtLeast(1),
        height = metrics.heightPixels.coerceAtLeast(1),
        densityDpi = metrics.densityDpi,
      )
    }
  }

  private fun createNotificationChannel() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      val manager = getSystemService(NotificationManager::class.java)
      val channel =
        NotificationChannel(
            NOTIFICATION_CHANNEL_ID,
            getString(R.string.notification_channel_name),
            NotificationManager.IMPORTANCE_LOW,
          )
          .apply {
            description = getString(R.string.notification_channel_desc)
            setShowBadge(false)
          }
      manager.createNotificationChannel(channel)
    }
  }

  private fun buildOngoingNotification(): Notification {
    val openAppIntent =
      Intent(this, MainActivity::class.java).apply {
        flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
      }
    val contentPendingIntent =
      PendingIntent.getActivity(
        this,
        0,
        openAppIntent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
      )

    val stopIntent = Intent(this, ScreenAssistantService::class.java).apply { action = ACTION_STOP }
    val stopPendingIntent =
      PendingIntent.getService(
        this,
        1,
        stopIntent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
      )

    return NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
      .setSmallIcon(R.mipmap.ic_launcher)
      .setContentTitle(getString(R.string.notification_title))
      .setContentText(getString(R.string.notification_text))
      .setOngoing(true)
      .setOnlyAlertOnce(true)
      .setCategory(NotificationCompat.CATEGORY_SERVICE)
      .setContentIntent(contentPendingIntent)
      .addAction(0, getString(R.string.action_stop_short), stopPendingIntent)
      .build()
  }

  private fun stopEverything() {
    if (!isStopping.compareAndSet(false, true)) return

    captureJob?.cancel()
    captureJob = null

    synchronized(virtualDisplayLock) {
      try {
        virtualDisplay?.release()
      } catch (e: Exception) {
        Log.w(TAG, "Error releasing VirtualDisplay", e)
      }
      virtualDisplay = null

      try {
        imageReader?.close()
      } catch (e: Exception) {
        Log.w(TAG, "Error closing ImageReader", e)
      }
      imageReader = null
    }

    try {
      mediaProjection?.unregisterCallback(projectionCallback)
      mediaProjection?.stop()
    } catch (e: Exception) {
      Log.w(TAG, "Error stopping MediaProjection", e)
    }
    mediaProjection = null

    if (::overlayViewManager.isInitialized) {
      overlayViewManager.destroy()
    }

    AssistantServiceState.setRunning(false)

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
      stopForeground(STOP_FOREGROUND_REMOVE)
    } else {
      @Suppress("DEPRECATION")
      stopForeground(true)
    }
    stopSelf()
  }

  override fun onDestroy() {
    stopEverything()
    serviceScope.cancel()
    super.onDestroy()
  }

  override fun onBind(intent: Intent?): IBinder? = null

  companion object {
    private const val TAG = "ScreenAssistantService"

    const val ACTION_STOP = "com.example.service.ACTION_STOP"
    const val EXTRA_RESULT_CODE = "extra_result_code"
    const val EXTRA_RESULT_DATA = "extra_result_data"

    private const val NOTIFICATION_CHANNEL_ID = "screen_vision_assistant_channel"
    private const val NOTIFICATION_ID = 1001
    private const val VIRTUAL_DISPLAY_NAME = "ScreenVisionCapture"

    private const val MAX_IMAGES = 2
    private const val MAX_IMAGE_DIMENSION_PX = 1280
    private const val JPEG_QUALITY = 78

    private const val LOOP_INTERVAL_MS = 1_200L
    private const val NO_FRAME_RETRY_MS = 350L
    private const val ERROR_BACKOFF_MS = 2_000L
  }
}
