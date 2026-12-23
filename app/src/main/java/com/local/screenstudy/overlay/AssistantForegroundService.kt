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
import com.local.screenstudy.StudyApplication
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
    private val lockReceiver=object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if(intent.action == Intent.ACTION_SCREEN_OFF) {
                graph.cancel("手机已锁定"); overlay?.setScreenVisible(false)
                graph.stealthBridge?.send("HIDE")
                stopService(Intent(context,ProjectionForegroundService::class.java))
            } else if(intent.action == Intent.ACTION_USER_PRESENT) {
                overlay?.setScreenVisible(true)
                graph.stealthBridge?.send("SHOW")
            }
        }
    }
    override fun onBind(intent: Intent?): IBinder?=null
    override fun onCreate() {
        super.onCreate()
        ServiceCompat.startForeground(this,101,ServiceNotifications.assistant(this),if(Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0)
        ContextCompat.registerReceiver(this,lockReceiver,IntentFilter().apply { addAction(Intent.ACTION_SCREEN_OFF);addAction(Intent.ACTION_USER_PRESENT) },ContextCompat.RECEIVER_NOT_EXPORTED)
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if(intent?.action == "STOP") { stopSelf(); return START_NOT_STICKY }
        if(intent?.action == "PAUSE") { graph.togglePause(); return START_NOT_STICKY }
        if(intent?.action == "AUTO_TOGGLE") { if(graph.state.value.running && graph.state.value.automaticMode) graph.onOrbClick(); return START_NOT_STICKY }
        if(graph.settings.settings.value.stealthMode) {
            if(graph.stealthActive.value) { graph.report("无痕助手已在运行"); return START_NOT_STICKY }
            graph.startStealth { ok,message ->
                if(!ok) { graph.report(message); stopSelf() } else graph.running(true)
            }
            scope.launch { graph.state.collect {
                try { getSystemService(NotificationManager::class.java).notify(101,ServiceNotifications.assistant(this@AssistantForegroundService,it)) }
                catch(_: Exception) { graph.report("通知服务异常");stopSelf() }
            } }
            return START_NOT_STICKY
        }
        if(!Settings.canDrawOverlays(this)) { graph.report("请先允许显示悬浮窗"); stopSelf(); return START_NOT_STICKY }
        if(overlay == null) {
            try {
                overlay=OverlayController(this,graph).also { graph.overlay=it;it.show() }
                graph.running(true)
                scope.launch { graph.state.collect {
                    try {
                        overlay?.render(it)
                        getSystemService(NotificationManager::class.java).notify(101,ServiceNotifications.assistant(this@AssistantForegroundService,it))
                    } catch(_: Exception) { graph.report("悬浮窗权限已变化，请重新开启助手");stopSelf() }
                } }
            } catch(_: Exception) { graph.report("无法显示悬浮窗，请检查系统权限"); stopSelf() }
        }
        return START_NOT_STICKY
    }
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) { super.onConfigurationChanged(newConfig); graph.cancel("屏幕方向已变化，请重新扫描");overlay?.reposition() }
    override fun onDestroy() {
        // Stop the state observer before publishing teardown state, otherwise it can re-post
        // notification 101 after Android has already removed the foreground notification.
        scope.cancel()
        graph.cancel("已停止"); graph.running(false)
        graph.overlay=null;overlay?.destroy();overlay=null
        graph.stopStealth()
        stopService(Intent(this,ProjectionForegroundService::class.java))
        runCatching { unregisterReceiver(lockReceiver) }
        stopForeground(STOP_FOREGROUND_REMOVE)
        getSystemService(NotificationManager::class.java).cancel(101)
        super.onDestroy()
    }
}
