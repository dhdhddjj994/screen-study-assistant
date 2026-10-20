package com.local.screenstudy.capture

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** A failed/empty source must not prevent the next independent source from running. */
internal class CapturePipeline(
    private val sources: List<Source>,
    private val readText: () -> String,
    private val recognize: suspend (Bitmap) -> RecognizedText?,
    private val needsProjection: Boolean,
    private val isAllowed: () -> Boolean = {true},
) {
    data class Source(val name: String, val displayCoordinates: Boolean, val capture: suspend () -> Bitmap?)

    suspend fun capture(requireText: Boolean): CaptureResult {
        for(source in sources) {
            if(!isAllowed()) return CaptureResult.Blocked("请先解锁手机")
            var bitmap: Bitmap?=null
            try {
                val frame=source.capture() ?: continue
                bitmap=frame
                if(!isAllowed()) return CaptureResult.Blocked("请先解锁手机")
                if(withContext(Dispatchers.Default) {ContentPreparer.looksBlank(frame)}) continue
                val text=if(requireText) recognize(frame) else null
                if(requireText && text?.text.isNullOrBlank()) continue
                val result=CaptureResult.Image(frame,source.name,source.displayCoordinates,text)
                bitmap=null // Transfer ownership only after the whole source succeeded.
                return result
            } catch(e: CaptureFailure) {
                if(e.code==AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW)
                    return CaptureResult.Blocked("此页面受系统保护，无法截屏；可手动输入题目")
            } catch(e: CancellationException) {throw e}
            catch(_: Exception) { /* The next source has an independent failure boundary. */ }
            finally {bitmap?.recycle()}
        }
        if(!isAllowed()) return CaptureResult.Blocked("请先解锁手机")
        val text=runCatching(readText).getOrDefault("")
        if(text.isNotBlank()) return CaptureResult.Text(text,"可见控件文字")
        return if(needsProjection) CaptureResult.NeedsProjection
        else CaptureResult.Blocked("多种识别方法均未取得有效内容，请框选、分享截图或手动输入")
    }

    companion object {
        suspend fun timedCapture(block: suspend () -> Bitmap): Bitmap? = withTimeoutOrNull(3000) {block()}
    }
}
