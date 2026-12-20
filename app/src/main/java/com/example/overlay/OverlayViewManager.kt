package com.example.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager

data class ScreenDotTarget(
  val x: Float,
  val y: Float,
  val answerText: String,
)

class OverlayViewManager(private val context: Context) {
  private val windowManager = context.getSystemService(WindowManager::class.java)
  private val mainHandler = Handler(Looper.getMainLooper())

  private var overlayView: DotsOverlayView? = null
  private var isAttached = false

  private val hideRunnable = Runnable {
    overlayView?.updateTargets(emptyList())
  }

  fun showTargets(targets: List<ScreenDotTarget>) {
    mainHandler.post {
      if (!Settings.canDrawOverlays(context)) {
        Log.w(TAG, "Cannot draw overlays; permission missing")
        return@post
      }

      ensureAttached()
      mainHandler.removeCallbacks(hideRunnable)
      overlayView?.updateTargets(targets)

      if (targets.isNotEmpty()) {
        mainHandler.postDelayed(hideRunnable, AUTO_HIDE_DELAY_MS)
      }
    }
  }

  fun clearTargets() {
    mainHandler.post {
      mainHandler.removeCallbacks(hideRunnable)
      overlayView?.updateTargets(emptyList())
    }
  }

  fun destroy() {
    mainHandler.post {
      mainHandler.removeCallbacks(hideRunnable)
      val view = overlayView
      if (view != null && isAttached) {
        try {
          windowManager.removeViewImmediate(view)
        } catch (e: Exception) {
          Log.w(TAG, "Failed to remove overlay view cleanly", e)
        }
      }
      isAttached = false
      overlayView = null
    }
  }

  private fun ensureAttached() {
    if (isAttached && overlayView != null) return

    val view = overlayView ?: DotsOverlayView(context).also { overlayView = it }

    val windowType =
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
      } else {
        @Suppress("DEPRECATION")
        WindowManager.LayoutParams.TYPE_PHONE
      }

    val params =
      WindowManager.LayoutParams(
          WindowManager.LayoutParams.MATCH_PARENT,
          WindowManager.LayoutParams.MATCH_PARENT,
          windowType,
          WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
          PixelFormat.TRANSLUCENT,
        )
        .apply {
          gravity = Gravity.TOP or Gravity.START
          x = 0
          y = 0
          if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            layoutInDisplayCutoutMode =
              WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
          }
        }

    try {
      windowManager.addView(view, params)
      isAttached = true
    } catch (e: Exception) {
      Log.e(TAG, "Failed to attach overlay view", e)
    }
  }

  private class DotsOverlayView(context: Context) : View(context) {
    private val density = context.resources.displayMetrics.density
    private val dotRadiusPx = 22f * density

    private val fillPaint =
      Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(128, 74, 222, 128)
        style = Paint.Style.FILL
      }

    private val strokePaint =
      Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(210, 22, 163, 74)
        style = Paint.Style.STROKE
        strokeWidth = 3f * density
      }

    private var currentTargets: List<ScreenDotTarget> = emptyList()

    fun updateTargets(targets: List<ScreenDotTarget>) {
      currentTargets = targets
      invalidate()
    }

    override fun onDraw(canvas: Canvas) {
      super.onDraw(canvas)
      for (target in currentTargets) {
        canvas.drawCircle(target.x, target.y, dotRadiusPx, fillPaint)
        canvas.drawCircle(target.x, target.y, dotRadiusPx, strokePaint)
      }
    }
  }

  companion object {
    private const val TAG = "OverlayViewManager"
    private const val AUTO_HIDE_DELAY_MS = 10_000L
  }
}
