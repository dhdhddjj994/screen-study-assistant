package com.local.screenstudy.automation

import com.local.screenstudy.displayBounds

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.local.screenstudy.StudyException
import com.local.screenstudy.capture.ScreenAccessibilityService
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resume

class AutomationDevice(private val context: Context) {
    private fun service() = ScreenAccessibilityService.current
        ?: throw StudyException("自动作答需要开启增强识别（无障碍）")
    private val launcherPackages by lazy {
        @Suppress("DEPRECATION")
        context.packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),0)
            .map { it.activityInfo.packageName }.toSet()
    }
    fun checkTarget(expectedPackage: String) {
        if(context.getSystemService(KeyguardManager::class.java).isKeyguardLocked)
            throw StudyException("手机已锁定，自动作答已暂停")
        val windows=service().windows
        val active=windows.firstOrNull {it.type==AccessibilityWindowInfo.TYPE_APPLICATION && it.isActive}
            ?: windows.firstOrNull {it.type==AccessibilityWindowInfo.TYPE_APPLICATION && it.isFocused}
        val root=active?.root
        val pkg=try {root?.packageName?.toString()} finally {root?.let(::release)}
        if(pkg!=expectedPackage) throw StudyException("已离开本次题目应用，自动作答已暂停")
    }
    fun observe(expectedPackage: String? = null): ScreenSnapshot {
        if(context.getSystemService(KeyguardManager::class.java).isKeyguardLocked)
            throw StudyException("手机已锁定，自动作答已暂停")
        val service = service()
        val windows = service.windows
        val window = windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.isActive }
            ?: windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.isFocused }
            ?: throw StudyException("找不到当前题目窗口，已暂停")
        val root = window.root ?: throw StudyException("当前应用未提供可操作窗口，已暂停")
        val pkg = root.packageName?.toString().orEmpty()
        if(pkg.isBlank() || pkg == context.packageName || pkg in launcherPackages ||
            pkg in setOf("com.android.settings","com.android.systemui","com.android.permissioncontroller","com.google.android.permissioncontroller") ||
            pkg.contains("packageinstaller")) {
            release(root)
            throw StudyException("请先打开题目页面，再长按音量加或通过通知开始自动作答")
        }
        if(expectedPackage != null && expectedPackage != pkg) {
            release(root)
            throw StudyException("已离开本次题目应用，自动作答已暂停")
        }
        if(windows.any { it.isActive && it.type == AccessibilityWindowInfo.TYPE_SYSTEM && it.root?.packageName?.toString() != context.packageName }) {
            release(root)
            throw StudyException("系统窗口已打开，自动作答已暂停")
        }
        val display = context.getSystemService(WindowManager::class.java).displayBounds(maximum = true)
        val area = Rect().also(window::getBoundsInScreen)
        if(!area.intersect(display)) {
            release(root)
            throw StudyException("题目窗口不在当前屏幕内，已暂停")
        }
        windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }?.let { keyboard ->
            val keyboardBounds = Rect().also(keyboard::getBoundsInScreen)
            if(keyboardBounds.top > area.top && keyboardBounds.top < area.bottom) area.bottom=keyboardBounds.top
        }
        val nodes = mutableListOf<ScreenNode>()
        val stack = ArrayDeque<Pair<String,AccessibilityNodeInfo>>()
        stack.add("0" to root)
        var visited = 0
        var sensitive = false
        var totalChars = 0
        var requiresVisual = false
        try {
            while(stack.isNotEmpty() && visited++ < 1800) {
                val (id,node) = stack.removeLast()
                try {
                    // Some Android 10 services retain the previous page even after content events.
                    // refresh() bypasses the node cache, including the list of child IDs.
                    if(!node.refresh()) throw StaleObservation()
                    for(i in node.childCount-1 downTo 0) node.getChild(i)?.let { stack.add("$id.$i" to it) }
                    val r = Rect().also(node::getBoundsInScreen)
                    val role = node.className?.toString()?.substringAfterLast('.').orEmpty()
                    val graphical = role in setOf("ImageView","WebView","SurfaceView","TextureView")
                    if(!node.isVisibleToUser || !r.intersect(area)) {
                        // A matching visible prefix does not prove the next question is complete.
                        if(graphical || node.isCheckable || node.isEditable ||
                            (!node.isClickable && !node.isScrollable &&
                                (!node.text.isNullOrBlank() || !node.contentDescription.isNullOrBlank()))) requiresVisual=true
                        continue
                    }
                    if(node.isPassword || (Build.VERSION.SDK_INT >= 34 && node.isAccessibilityDataSensitive)) {
                        sensitive=true
                        continue
                    }
                    val fullText = listOfNotNull(node.text?.toString(),node.contentDescription?.toString(),node.hintText?.toString())
                        .distinct().joinToString(" ").trim()
                    val text = fullText.take(1200)
                    // A text template cannot certify pixels inside a diagram, WebView or custom canvas.
                    if(graphical || fullText.length>1200 ||
                        (node.childCount==0 && text.isEmpty() && !node.isEditable &&
                            r.width()>area.width()/3 && r.height()>area.height()/6)) requiresVisual=true
                    if(nodes.size < 220 && totalChars < 20000 &&
                        (text.isNotEmpty() || node.isClickable || node.isEditable || node.isScrollable || node.isCheckable)) {
                        nodes.add(ScreenNode(id,text,role,
                            ScreenRect(r.left,r.top,r.right,r.bottom),node.isClickable,node.isEditable,node.isScrollable,
                            node.isCheckable,node.isChecked,node.isSelected,node.isEnabled,
                            node.viewIdResourceName.orEmpty(),if(node.isEditable) node.text?.toString().orEmpty() else ""))
                        totalChars+=text.length
                    }
                } finally { release(node) }
            }
        } finally { stack.forEach { release(it.second) } }
        if(sensitive) throw StudyException("当前页面含受保护输入，自动作答已暂停")
        if(visited>=1800 || nodes.size>=220 || totalChars>=20000) requiresVisual=true
        return ScreenSnapshot(pkg,window.id,display.width(),display.height(),ScreenRect(area.left,area.top,area.right,area.bottom),nodes,sensitive,requiresVisual)
    }

    /** Re-observe immediately before dispatch: never execute an answer against a later question. */
    suspend fun execute(action: AgentAction, observed: ScreenSnapshot, visualCoordinates: Boolean, stillActive: () -> Boolean): Boolean {
        coroutineContext.ensureActive()
        if(!stillActive()) throw kotlinx.coroutines.CancellationException()
        val fresh = observe(observed.packageName)
        if(fresh.fingerprint != observed.fingerprint) throw StaleObservation()
        AutomationProtocol.validate(action,fresh,visualCoordinates)
        val service=service()
        val node=action.target?.let { resolve(service,fresh.windowId,it) }
        if(action.target!=null && node==null) throw StaleObservation()
        try {
            coroutineContext.ensureActive()
            if(!stillActive()) throw kotlinx.coroutines.CancellationException()
            return when(action.kind) {
                ActionKind.INPUT -> node?.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,action.text)
                }) ?: false
                ActionKind.TAP -> {
                    if(node?.performAction(AccessibilityNodeInfo.ACTION_CLICK)==true) true
                    else {
                        val box=action.target?.let { id -> fresh.nodes.first { it.id==id }.bounds }
                        val x=box?.let { (it.left+it.right)/2f } ?: (action.x!!*fresh.width).toFloat()
                        val y=box?.let { (it.top+it.bottom)/2f } ?: (action.y!!*fresh.height).toFloat()
                        if(!fresh.bounds.contains(x,y)) false else gesture(service,x,y,x,y,80)
                    }
                }
                ActionKind.SCROLL -> {
                    val direction=action.direction!!
                    val nativeAction=when(direction) {
                        ScrollDirection.DOWN -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.id
                        ScrollDirection.UP -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP.id
                        ScrollDirection.LEFT -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT.id
                        ScrollDirection.RIGHT -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT.id
                    }
                    if(node?.performAction(nativeAction)==true) true
                    else {
                        val box=action.target?.let { id -> fresh.nodes.first { it.id==id }.bounds } ?: fresh.bounds
                        val cx=(box.left+box.right)/2f; val cy=(box.top+box.bottom)/2f
                        val x1=box.left+box.width*.22f; val x2=box.left+box.width*.78f
                        val y1=box.top+box.height*.25f; val y2=box.top+box.height*.75f
                        when(direction) {
                            ScrollDirection.DOWN -> gesture(service,cx,y2,cx,y1,350)
                            ScrollDirection.UP -> gesture(service,cx,y1,cx,y2,350)
                            ScrollDirection.RIGHT -> gesture(service,x2,cy,x1,cy,350)
                            ScrollDirection.LEFT -> gesture(service,x1,cy,x2,cy,350)
                        }
                    }
                }
                else -> true
            }
        } finally { node?.let(::release) }
    }

    private fun resolve(service: AccessibilityService, window: Int, path: String): AccessibilityNodeInfo? {
        var node=service.windows.firstOrNull { it.id==window }?.root ?: return null
        for(index in path.split('.').drop(1)) {
            val child=node.getChild(index.toInt())
            release(node)
            node=child ?: return null
        }
        return node
    }
    private suspend fun gesture(service: AccessibilityService, x1: Float,y1: Float,x2: Float,y2: Float,duration: Long): Boolean =
        suspendCancellableCoroutine { cont ->
            val path=Path().apply {moveTo(x1,y1);if(x1!=x2 || y1!=y2) lineTo(x2,y2)}
            val description=GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path,0,duration)).build()
            val accepted=service.dispatchGesture(description,object: AccessibilityService.GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {if(cont.isActive) cont.resume(true)}
                override fun onCancelled(gestureDescription: GestureDescription?) {if(cont.isActive) cont.resume(false)}
            },null)
            if(!accepted && cont.isActive) cont.resume(false)
            // Android exposes no cancelGesture API. A dispatched stroke finishes within 350 ms;
            // cancellation prevents every subsequent gesture and ignores this callback.
        }
    @Suppress("DEPRECATION") private fun release(node: AccessibilityNodeInfo) { node.recycle() }
}

class StaleObservation : Exception()
