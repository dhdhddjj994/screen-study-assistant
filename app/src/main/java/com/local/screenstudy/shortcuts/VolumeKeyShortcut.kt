package com.local.screenstudy.shortcuts

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.KeyEvent
import android.widget.Toast
import android.util.Log
import androidx.core.content.ContextCompat
import com.local.screenstudy.StudyGraph
import com.local.screenstudy.BuildConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

class VolumeKeyShortcut(private val service: AccessibilityService, private val graph: StudyGraph) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val handler = Handler(Looper.getMainLooper())
    private val gesture = VolumeHoldGesture()
    private val power = service.getSystemService(PowerManager::class.java)
    private val keyguard = service.getSystemService(KeyguardManager::class.java)
    private var pending: Runnable? = null
    private var pressControl: Control? = null
    private var lastControl: Control? = null
    private var shortcutRunning = false
    private var statusToast: Toast? = null
    private data class Control(val running: Boolean, val automatic: Boolean, val busy: Boolean, val paused: Boolean)
    private fun control() = graph.state.value.let {Control(it.running,it.automaticMode,it.busy,it.paused)}
    private fun enabled() = graph.settings.loaded.value && graph.settings.settings.value.volumeKeyShortcut &&
        graph.state.value.running && power.isInteractive && !keyguard.isKeyguardLocked
    private fun sameControl() = enabled() && pressControl == control()
    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if(intent.action == Intent.ACTION_SCREEN_OFF) cancelPending()
            refreshFilter()
        }
    }

    fun start() {
        ContextCompat.registerReceiver(service,screenReceiver,IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF);addAction(Intent.ACTION_SCREEN_ON);addAction(Intent.ACTION_USER_PRESENT)
        },ContextCompat.RECEIVER_NOT_EXPORTED)
        scope.launch {
            combine(graph.settings.loaded,graph.settings.settings,graph.state) { _,_,_ -> control() }.collect { current ->
                if(lastControl != current) trace("STATE $current")
                if(shortcutRunning && !graph.state.value.busy) {
                    shortcutRunning = false
                    showStatus("已停止")
                }
                if(lastControl != current || !enabled()) cancelPending()
                lastControl = current
                refreshFilter()
            }
        }
    }

    private fun refreshFilter() {
        // Keep filtering held repeats until key-up, even if settings change mid-press.
        val wanted = enabled() || gesture.press != null
        val info = service.serviceInfo ?: return
        val flag = AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS
        val flags = if(wanted) info.flags or flag else info.flags and flag.inv()
        if(info.flags != flags) { info.flags = flags;service.serviceInfo = info }
    }

    fun onKeyEvent(event: KeyEvent): Boolean {
        if(event.keyCode != KeyEvent.KEYCODE_VOLUME_UP) {
            // A second volume key belongs to a system chord, not this shortcut.
            if(event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN && event.action == KeyEvent.ACTION_DOWN) cancelPending()
            return false
        }
        val key = VolumeHoldGesture.Press(event.deviceId,event.downTime)
        when(event.action) {
            KeyEvent.ACTION_DOWN -> {
                val disposition=gesture.down(key,event.repeatCount != 0,enabled())
                if(disposition == VolumeHoldGesture.Down.WATCH) {
                    pending?.let(handler::removeCallbacks)
                    pressControl = control()
                    val hold = Runnable {
                        pending = null
                        if(gesture.hold(key,SystemClock.uptimeMillis(),sameControl())) trigger("timer")
                    }
                    pending = hold
                    handler.postAtTime(hold,maxOf(SystemClock.uptimeMillis(),key.downTime + gesture.holdMillis))
                }
                // Native first down preserves OEM volume routing. Suppress repeats only.
                return disposition.consume
            }
            KeyEvent.ACTION_UP -> {
                val result = gesture.up(key,event.eventTime,sameControl(),event.isCanceled)
                if(result == VolumeHoldGesture.Release.PASS) return false
                pending?.let(handler::removeCallbacks);pending = null
                when(result) {
                    VolumeHoldGesture.Release.LONG_PRESS -> trigger("release")
                    else -> Unit
                }
                pressControl = null
                refreshFilter()
                return false // Pair the native down with its native up, including cancellation.
            }
            else -> return false
        }
    }

    private fun trigger(source: String) {
        if(!sameControl()) return
        val wasBusy = graph.state.value.busy
        trace("TRIGGER source=$source beforeBusy=$wasBusy")
        graph.overlay?.shortcutFeedback()
        graph.onOrbClick()
        val state = graph.state.value
        shortcutRunning = state.busy
        showStatus(when {
            state.busy -> "运行中"
            wasBusy -> "已停止"
            else -> state.message
        })
    }
    private fun showStatus(message: String) {
        // Replace an earlier popup so rapid start/stop always shows the latest state.
        statusToast?.cancel()
        statusToast = Toast.makeText(service,message,Toast.LENGTH_SHORT).also { it.show() }
    }
    private fun trace(message: String) {
        if(BuildConfig.DEBUG) Log.d("StudyVolumeQA",message)
    }
    private fun cancelPending() {
        gesture.cancel()
        pending?.let(handler::removeCallbacks);pending = null
    }
    fun close() {
        scope.cancel();cancelPending();gesture.reset()
        statusToast?.cancel();statusToast=null;shortcutRunning=false
        runCatching { service.unregisterReceiver(screenReceiver) }
    }
}
