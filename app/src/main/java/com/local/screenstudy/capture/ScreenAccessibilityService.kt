package com.local.screenstudy.capture

import com.local.screenstudy.displayBounds

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.view.Display
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.local.screenstudy.StudyApplication
import com.local.screenstudy.shortcuts.VolumeKeyShortcut
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class ScreenAccessibilityService : AccessibilityService() {
    companion object { @Volatile var current: ScreenAccessibilityService? = null; private set }
    private var volumeShortcut: VolumeKeyShortcut? = null
    override fun onServiceConnected() {
        current = this
        volumeShortcut?.close()
        volumeShortcut = VolumeKeyShortcut(this,(application as StudyApplication).graph).also {it.start()}
    }
    override fun onKeyEvent(event: KeyEvent): Boolean = volumeShortcut?.onKeyEvent(event) ?: false
    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit
    override fun onUnbind(intent: android.content.Intent?): Boolean {
        volumeShortcut?.close();volumeShortcut=null
        if(current === this) current = null
        return super.onUnbind(intent)
    }
    override fun onDestroy() {
        volumeShortcut?.close();volumeShortcut=null
        if(current === this) current = null
        super.onDestroy()
    }

    fun targetWindow(): AccessibilityWindowInfo? = windows
        .filter {it.type==AccessibilityWindowInfo.TYPE_APPLICATION && (it.isActive || it.isFocused)}
        .sortedByDescending {it.isActive}.firstOrNull {window ->
            val root=window.root
            try {root?.packageName?.toString()?.let {it!=packageName}==true}
            finally {@Suppress("DEPRECATION") root?.recycle()}
        }

    @androidx.annotation.RequiresApi(30)
    suspend fun screenshot(windowId: Int? = targetWindow()?.id): Bitmap = suspendCancellableCoroutine { cont ->
        val callback = object : TakeScreenshotCallback {
            override fun onSuccess(result: ScreenshotResult) {
                val buffer = result.hardwareBuffer
                var bitmap: Bitmap? = null
                try {
                    val wrapped = Bitmap.wrapHardwareBuffer(buffer, result.colorSpace)
                    bitmap = wrapped?.copy(Bitmap.Config.ARGB_8888, false)
                    wrapped?.recycle()
                } catch (_: Exception) { bitmap?.recycle();bitmap=null }
                finally { buffer.close() }
                val resultBitmap = bitmap
                if(resultBitmap == null) { if(cont.isActive) cont.resumeWithException(CaptureFailure(ERROR_TAKE_SCREENSHOT_INTERNAL_ERROR)); return }
                if(cont.isActive) cont.resume(resultBitmap) { _, value, _ -> value.recycle() } else resultBitmap.recycle()
            }
            override fun onFailure(errorCode: Int) { if(cont.isActive) cont.resumeWithException(CaptureFailure(errorCode)) }
        }
        try {
            if(Build.VERSION.SDK_INT >= 34 && windowId != null) takeScreenshotOfWindow(windowId, mainExecutor, callback)
            else takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, callback)
        } catch (_: SecurityException) { if(cont.isActive) cont.resumeWithException(CaptureFailure(ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS)) }
        catch (_: Exception) { if(cont.isActive) cont.resumeWithException(CaptureFailure(ERROR_TAKE_SCREENSHOT_INTERNAL_ERROR)) }
    }

    fun visibleText(): String {
        val root = targetWindow()?.root ?: rootInActiveWindow ?: return ""
        if(root.packageName?.toString()==packageName) {
            @Suppress("DEPRECATION") root.recycle()
            return ""
        }
        val lines = mutableListOf<String>()
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.add(root)
        var visited = 0
        val viewport = getSystemService(android.view.WindowManager::class.java).displayBounds(maximum = true)
        var chars=0
        try {
            while(stack.isNotEmpty() && visited++ < 1800 && chars < 16000) {
                val node = stack.removeLast()
                try {
                    val sensitive = Build.VERSION.SDK_INT >= 34 && node.isAccessibilityDataSensitive
                    if(node.isPassword || sensitive) continue
                    val bounds = Rect().also(node::getBoundsInScreen)
                    if(node.isVisibleToUser && Rect.intersects(viewport,bounds)) {
                        val value=listOfNotNull(node.text,node.contentDescription,node.hintText,
                            if(Build.VERSION.SDK_INT>=30) node.stateDescription else null)
                            .map {it.toString().trim()}.filter {it.isNotBlank()}.distinct().joinToString(" ").take(1200)
                        if(value.isNotBlank() && lines.lastOrNull()!=value) {lines.add(value);chars+=value.length}
                    }
                    // WebView/virtual containers can have empty bounds while their children are visible.
                    for(i in node.childCount - 1 downTo 0) node.getChild(i)?.let(stack::add)
                } finally {@Suppress("DEPRECATION") node.recycle()}
            }
        } finally {stack.forEach {@Suppress("DEPRECATION") it.recycle()}}
        return lines.joinToString("\n").take(16000)
    }
}
