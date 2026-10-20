package com.local.screenstudy.capture

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.Context
import android.os.Build
import kotlinx.coroutines.delay

class CaptureRouter(private val context: Context) {
    suspend fun capture(afterTimestamp: Long?, fullDisplay: Boolean=false, requireText: Boolean=false,
        hideOverlay: () -> Unit = {}, restoreOverlay: () -> Unit = {}): CaptureResult {
        if(context.getSystemService(KeyguardManager::class.java).isKeyguardLocked)
            return CaptureResult.Blocked("请先解锁手机")
        val service=ScreenAccessibilityService.current
        val projection=ProjectionForegroundService.current
        val sources=mutableListOf<CapturePipeline.Source>()
        suspend fun accessibility(windowId: Int?) = CapturePipeline.timedCapture {
            try {service!!.screenshot(windowId)}
            catch(e: CaptureFailure) {
                if(e.code!=AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) throw e
                delay(400)
                service!!.screenshot(windowId)
            }
        }
        if(service!=null) {
            val windowId=service.targetWindow()?.id
            if(!fullDisplay && Build.VERSION.SDK_INT>=34 && windowId!=null)
                sources.add(CapturePipeline.Source("窗口截图",false) {accessibility(windowId)})
            sources.add(CapturePipeline.Source("整屏截图",true) {accessibility(null)})
        }
        if(projection!=null)
            sources.add(CapturePipeline.Source("系统屏幕共享",false) {
                CapturePipeline.timedCapture {projection.capture(afterTimestamp)}
            })
        sources.add(CapturePipeline.Source("Root 验证截图",true) {RootCapture.capture()})
        val wrapped=sources.map {source -> source.copy(capture={
            hideOverlay()
            try {delay(180);source.capture()} finally {restoreOverlay()}
        })}
        return CapturePipeline(wrapped,
            readText={service?.visibleText().orEmpty()},
            recognize={ScreenTextRecognizer(context).read(it)},
            needsProjection=projection==null,
            isAllowed={!context.getSystemService(KeyguardManager::class.java).isKeyguardLocked},
        ).capture(requireText)
    }
}
