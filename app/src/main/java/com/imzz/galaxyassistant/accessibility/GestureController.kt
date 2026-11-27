package com.imzz.galaxyassistant.accessibility

import android.content.Context
import android.util.DisplayMetrics
import android.view.WindowManager
import com.imzz.galaxyassistant.storage.GameMemory

object GestureController {
    private fun px(v: Double, size: Int) = (v.coerceIn(0.0, 1.0) * size).toFloat()

    fun tapNormalized(context: Context, x: Double, y: Double): Boolean {
        val service = GalaxyAccessibilityService.instance ?: return false
        val metrics = metrics(context)
        val packageName = service.rootInActiveWindow?.packageName?.toString()
            ?.takeIf { it.isNotBlank() } ?: GalaxyAccessibilityService.currentPackageName
        val profile = GameMemory.profile(context, packageName)
        return service.tap(px(x, metrics.widthPixels), px(y, metrics.heightPixels), profile.tapDurationMs)
    }

    fun pressNormalized(context: Context, x: Double, y: Double, durationMs: Long): Boolean {
        val service = GalaxyAccessibilityService.instance ?: return false
        val metrics = metrics(context)
        return service.tap(px(x, metrics.widthPixels), px(y, metrics.heightPixels), durationMs)
    }

    fun doubleTapNormalized(context: Context, x: Double, y: Double): Boolean {
        val service = GalaxyAccessibilityService.instance ?: return false
        val metrics = metrics(context)
        return service.doubleTap(px(x, metrics.widthPixels), px(y, metrics.heightPixels))
    }

    fun swipeNormalized(context: Context, x1: Double, y1: Double, x2: Double, y2: Double): Boolean {
        val service = GalaxyAccessibilityService.instance ?: return false
        val metrics = metrics(context)
        val packageName = service.rootInActiveWindow?.packageName?.toString()
            ?.takeIf { it.isNotBlank() } ?: GalaxyAccessibilityService.currentPackageName
        val profile = GameMemory.profile(context, packageName)
        val adjustedX2 = (x1 + (x2 - x1) * profile.sensitivity).coerceIn(0.0, 1.0)
        val adjustedY2 = (y1 + (y2 - y1) * profile.sensitivity).coerceIn(0.0, 1.0)
        return service.swipe(
            px(x1, metrics.widthPixels), px(y1, metrics.heightPixels),
            px(adjustedX2, metrics.widthPixels), px(adjustedY2, metrics.heightPixels),
            profile.swipeDurationMs
        )
    }

    private fun metrics(context: Context): DisplayMetrics {
        @Suppress("DEPRECATION")
        val manager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        return DisplayMetrics().also { manager.defaultDisplay.getRealMetrics(it) }
    }
}
