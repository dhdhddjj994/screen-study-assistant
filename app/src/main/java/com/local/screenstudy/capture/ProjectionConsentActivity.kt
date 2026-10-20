package com.local.screenstudy.capture

import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import com.local.screenstudy.StudyApplication

class ProjectionConsentActivity : ComponentActivity() {
    private val launcher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if(result.resultCode == RESULT_OK && result.data != null) {
            val intent = Intent(this, ProjectionForegroundService::class.java)
                .putExtra("result_code", result.resultCode).putExtra("result_data", result.data)
            try { ContextCompat.startForegroundService(this, intent) }
            catch (_: Exception) { (application as StudyApplication).graph.report("无法启动屏幕共享，请返回主界面重新授权") }
        } else (application as StudyApplication).graph.report("已取消屏幕授权，可使用增强识别或手动输入")
        finish()
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if(savedInstanceState == null) {
            launcher.launch(getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent())
        }
    }
}
