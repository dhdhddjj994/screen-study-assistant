package com.local.screenstudy.overlay

import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.local.screenstudy.AssistantStatus
import com.local.screenstudy.StudyApplication
import com.local.screenstudy.stealth.TriggerHook
import com.local.screenstudy.capture.ProjectionForegroundService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class AssistantForegroundService : Service() {
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private val graph get() = (application as StudyApplication).graph
    private var overlay: OverlayController?=null
    private var stopReason = "已停止"
    private var lastHookActive = false
    private val hookReceiver=object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if(intent.action != TriggerHook.ACTION_EVENT) return
            when(intent.getStringExtra("event")) {
                "capture" -> graph.stealthCapture()
                "send" -> graph.stealthSend()
                "copy" -> graph.copyAnswer()
                "toggle" -> graph.stealthToggle()
            }
        }
    }
    private fun setHookActive(active: Boolean) {
        if(lastHookActive == active) return
        lastHookActive = active
        val action=if(active) TriggerHook.ACTION_ACTIVE else TriggerHook.ACTION_INACTIVE
        runCatching { sendBroadcast(Intent(action).setPackage("android")) }
    }
    private fun fail(message: String) {
        stopReason = message
        stopSelf()
    }
    private val lockReceiver=object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if(intent.action == Intent.ACTION_SCREEN_OFF) {
                graph.cancel("手机已锁定"); overlay?.setScreenVisible(false)
                graph.stealthBridge?.send("HIDE")
                setHookActive(false)
                stopService(Intent(context,ProjectionForegroundService::class.java))
            } else if(intent.action == Intent.ACTION_USER_PRESENT) {
                overlay?.setScreenVisible(true)
                graph.stealthBridge?.send("SHOW")
                if(graph.state.value.status == AssistantStatus.NATIVE) setHookActive(true)
            }
        }
    }
    override fun onBind(intent: Intent?): IBinder?=null
    override fun onCreate() {
        super.onCreate()
        ServiceCompat.startForeground(this,101,ServiceNotifications.assistant(this),if(Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0)
        ContextCompat.registerReceiver(this,lockReceiver,IntentFilter().apply { addAction(Intent.ACTION_SCREEN_OFF);addAction(Intent.ACTION_USER_PRESENT) },ContextCompat.RECEIVER_NOT_EXPORTED)
        val hookFilter=IntentFilter(TriggerHook.ACTION_EVENT)
        if(Build.VERSION.SDK_INT >= 33) registerReceiver(hookReceiver,hookFilter,TriggerHook.EVENT_PERMISSION,null,Context.RECEIVER_EXPORTED)
        else registerReceiver(hookReceiver,hookFilter,TriggerHook.EVENT_PERMISSION,null)
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if(intent?.action == "STOP") { stopSelf(); return START_NOT_STICKY }
        if(intent?.action == "PAUSE") {
            if(graph.state.value.running) graph.togglePause()
            return START_NOT_STICKY
        }
        if (graph.state.value.status != AssistantStatus.STOPPED) return START_NOT_STICKY
        graph.cancel()
        graph.setStatus(AssistantStatus.STARTING, "正在启动助手")
        if(graph.settings.settings.value.stealthMode) {
            graph.startStealth(::fail)
        } else {
            if(!Settings.canDrawOverlays(this)) {
                fail("请先允许显示悬浮窗")
                return START_NOT_STICKY
            }
            try {
                overlay=OverlayController(this,graph)
                graph.overlay=overlay
                overlay?.show()
                graph.setStatus(AssistantStatus.OVERLAY, "悬浮窗已启动，点击悬浮球扫描")
            } catch(_: Exception) {
                fail("无法显示悬浮窗，请检查系统权限")
                return START_NOT_STICKY
            }
        }
        scope.launch {
            graph.state.collect { state ->
                try {
                    overlay?.render(state)
                    setHookActive(state.status == AssistantStatus.NATIVE)
                    getSystemService(NotificationManager::class.java).notify(101,
                        ServiceNotifications.assistant(this@AssistantForegroundService,state))
                } catch(_: Exception) { fail("悬浮窗或通知服务异常，请检查权限") }
            }
        }
        return START_NOT_STICKY
    }
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) { super.onConfigurationChanged(newConfig); graph.cancel("屏幕方向已变化，请重新扫描");overlay?.reposition() }
    override fun onDestroy() {
        // Stop the state observer before publishing teardown state, otherwise it can re-post
        // notification 101 after Android has already removed the foreground notification.
        scope.cancel()
        graph.cancel(stopReason); graph.setStatus(AssistantStatus.STOPPED, stopReason)
        graph.overlay=null;overlay?.destroy();overlay=null
        graph.stopStealth()
        setHookActive(false)
        stopService(Intent(this,ProjectionForegroundService::class.java))
        runCatching { unregisterReceiver(lockReceiver) }
        runCatching { unregisterReceiver(hookReceiver) }
        stopForeground(STOP_FOREGROUND_REMOVE)
        getSystemService(NotificationManager::class.java).cancel(101)
        super.onDestroy()
    }
}
