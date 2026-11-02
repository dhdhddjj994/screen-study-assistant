package com.local.screenstudy.overlay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.local.screenstudy.MainActivity
import com.local.screenstudy.R
import com.local.screenstudy.SessionState
import com.local.screenstudy.capture.ProjectionForegroundService

object ServiceNotifications {
    private fun builder(context: Context, title: String, text: String): NotificationCompat.Builder {
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel("assistant","学习助手运行状态",NotificationManager.IMPORTANCE_LOW))
        val content=PendingIntent.getActivity(context,1,Intent(context,MainActivity::class.java),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Builder(context,"assistant").setSmallIcon(R.drawable.ic_study).setContentTitle(title).setContentText(text)
            .setContentIntent(content).setOngoing(true).setOnlyAlertOnce(true).setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
    }
    fun assistant(context: Context, state: SessionState=SessionState()): Notification {
        val toggle=PendingIntent.getService(context,2,Intent(context,AssistantForegroundService::class.java).setAction("PAUSE"),PendingIntent.FLAG_IMMUTABLE)
        val stop=PendingIntent.getService(context,3,Intent(context,AssistantForegroundService::class.java).setAction("STOP"),PendingIntent.FLAG_IMMUTABLE)
        val tools=PendingIntent.getActivity(context,5,Intent(context,MainActivity::class.java).putExtra("open_overlay_tools",true),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val title=when {state.autoActive -> "自动作答 · 第 ${state.autoStep} 步";state.automaticMode -> "自动作答待命";state.paused -> "学习助手已暂停";else -> "学习助手已启用"}
        val autoToggle=PendingIntent.getService(context,6,Intent(context,AssistantForegroundService::class.java).setAction("AUTO_TOGGLE"),PendingIntent.FLAG_IMMUTABLE)
        return builder(context,title,state.message)
            .addAction(0,"工具",tools)
            .addAction(0,if(state.automaticMode) { if(state.autoActive) "暂停作答" else "开始作答" } else if(state.paused) "恢复助手" else "暂停",if(state.automaticMode) autoToggle else toggle)
            .addAction(0,"停止",stop).build()
    }
    fun projection(context: Context): Notification {
        val stop=PendingIntent.getService(context,4,Intent(context,ProjectionForegroundService::class.java).setAction("STOP"),PendingIntent.FLAG_IMMUTABLE)
        return builder(context,"屏幕共享已授权","点击悬浮球按需取图；可随时停止") .addAction(0,"停止共享",stop).build()
    }
}
