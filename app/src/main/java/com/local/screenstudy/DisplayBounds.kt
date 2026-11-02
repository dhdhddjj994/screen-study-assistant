package com.local.screenstudy

import android.graphics.Point
import android.graphics.Rect
import android.os.Build
import android.view.WindowManager

/** Display coordinates for screenshots, gestures and application overlays. */
fun WindowManager.displayBounds(maximum: Boolean = false): Rect {
    if (Build.VERSION.SDK_INT >= 30) {
        return if (maximum) maximumWindowMetrics.bounds else currentWindowMetrics.bounds
    }
    val size = Point()
    @Suppress("DEPRECATION")
    defaultDisplay.getRealSize(size)
    return Rect(0, 0, size.x, size.y)
}
