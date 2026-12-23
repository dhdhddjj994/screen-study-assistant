package com.local.screenstudy.stealth

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.HandlerThread
import android.view.KeyEvent
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import java.util.concurrent.ConcurrentHashMap

/**
 * LSPosed module, scoped to the system framework ("android"). While the
 * stealth assistant is active it intercepts the volume keys in
 * PhoneWindowManager, swallows them (no volume change, no volume dialog) and
 * translates them into gestures for the app:
 *
 *   音量+ 短按 = 截屏   音量- 短按 = 发送
 *   音量+ 长按 = 收起/显示   音量- 长按 = 复制
 *
 * The app announces whether stealth mode is active through explicit
 * broadcasts (setPackage("android")) received here.
 */
class TriggerHook : IXposedHookLoadPackage {
    companion object {
        const val ACTION_EVENT = "com.local.screenstudy.stealth.EVENT"
        const val ACTION_PING = "com.local.screenstudy.stealth.PING"
        const val ACTION_PONG = "com.local.screenstudy.stealth.PONG"
        const val ACTION_ACTIVE = "com.local.screenstudy.stealth.ACTIVE"
        const val ACTION_INACTIVE = "com.local.screenstudy.stealth.INACTIVE"
        const val EVENT_PERMISSION = "android.permission.BROADCAST_CLOSE_SYSTEM_DIALOGS"
        const val APP_PACKAGE = "com.local.screenstudy"
        private const val HOLD_MS = 800L

        @Volatile private var stealthActive = false
    }

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        if (lpparam.packageName != "android") return
        try {
            install()
        } catch (t: Throwable) {
            XposedBridge.log("ScreenStudy: volume trigger hook failed: $t")
        }
    }

    private fun install() {
        val context = systemContext()
        context.registerReceiver(
            object : BroadcastReceiver() {
                override fun onReceive(c: Context, intent: Intent) {
                    when (intent.action) {
                        ACTION_ACTIVE -> stealthActive = true
                        ACTION_INACTIVE -> stealthActive = false
                        ACTION_PING -> {
                            try {
                                c.sendBroadcast(Intent(ACTION_PONG).setPackage(APP_PACKAGE))
                            } catch (_: Throwable) { }
                        }
                    }
                }
            },
            IntentFilter(ACTION_ACTIVE).apply {
                addAction(ACTION_INACTIVE)
                addAction(ACTION_PING)
            }
        )

        val thread = HandlerThread("screenstudy-trigger")
        thread.start()
        val handler = Handler(thread.looper)
        val holds = ConcurrentHashMap<Int, Runnable>()

        XposedHelpers.findAndHookMethod(
            "com.android.internal.policy.PhoneWindowManager",
            null,
            "interceptKeyBeforeQueueing",
            KeyEvent::class.java,
            Int::class.javaPrimitiveType,
            object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (!stealthActive) return
                    val event = param.args[0] as KeyEvent
                    val code = event.keyCode
                    if (code != KeyEvent.KEYCODE_VOLUME_UP && code != KeyEvent.KEYCODE_VOLUME_DOWN) return
                    // Consume: no volume change and no volume dialog while stealth is active.
                    param.result = 0L
                    val longAction = if (code == KeyEvent.KEYCODE_VOLUME_UP) "toggle" else "copy"
                    val shortAction = if (code == KeyEvent.KEYCODE_VOLUME_UP) "capture" else "send"
                    when (event.action) {
                        KeyEvent.ACTION_DOWN -> {
                            if (event.repeatCount != 0 || holds.containsKey(code)) return
                            val runnable = Runnable {
                                holds.remove(code)
                                sendEvent(longAction)
                            }
                            holds[code] = runnable
                            handler.postDelayed(runnable, HOLD_MS)
                        }
                        KeyEvent.ACTION_UP -> {
                            val pending = holds.remove(code)
                            if (pending != null) {
                                handler.removeCallbacks(pending)
                                sendEvent(shortAction)
                            }
                        }
                    }
                }
            }
        )
        XposedBridge.log("ScreenStudy: volume trigger installed in system framework")
    }

    private fun systemContext(): Context {
        val activityThread = XposedHelpers.callStaticMethod(
            Class.forName("android.app.ActivityThread"), "currentActivityThread"
        ) ?: throw IllegalStateException("No ActivityThread in system_server")
        return XposedHelpers.callMethod(activityThread, "getSystemContext") as Context
    }

    private fun sendEvent(name: String) {
        try {
            systemContext().sendBroadcast(
                Intent(ACTION_EVENT).setPackage(APP_PACKAGE).putExtra("event", name)
            )
        } catch (t: Throwable) {
            XposedBridge.log("ScreenStudy: event broadcast failed: $t")
        }
    }
}
