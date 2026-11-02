package com.local.screenstudy

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import com.local.screenstudy.capture.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class CaptureFallbackTest {
    private fun image(color: Int=Color.WHITE)=Bitmap.createBitmap(240,160,Bitmap.Config.ARGB_8888).apply {
        eraseColor(color)
        Canvas(this).drawRect(40f,40f,120f,100f,Paint().apply {this.color=Color.BLACK})
    }
    @Test fun emptyAndOcrFailureAdvanceToIndependentSource()=runBlocking {
        val blank=Bitmap.createBitmap(100,100,Bitmap.Config.ARGB_8888).apply {eraseColor(Color.WHITE)}
        val unreadable=image();val working=image()
        val pipeline=CapturePipeline(listOf(
            CapturePipeline.Source("empty",false) {blank},
            CapturePipeline.Source("unreadable",false) {unreadable},
            CapturePipeline.Source("working",true) {working}),
            readText={error("No text fallback expected")},
            recognize={if(it===working) RecognizedText("12 + 30","test") else null},
            needsProjection=false)
        val result=pipeline.capture(true) as CaptureResult.Image
        try {
            assertEquals("working",result.channel)
            assertTrue(result.displayCoordinates)
            assertTrue(blank.isRecycled);assertTrue(unreadable.isRecycled)
            assertFalse(working.isRecycled)
        } finally {result.bitmap.recycle()}
    }
    @Test fun protectedWindowContinuesToWorkingRootSource()=runBlocking {
        var calls=0
        val result=CapturePipeline(listOf(
            CapturePipeline.Source("secure",true) {throw CaptureFailure(AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW)},
            CapturePipeline.Source("root",true) {calls++;image()}),
            readText={calls++;"private"},recognize={null},needsProjection=false).capture(false)
        assertTrue(result is CaptureResult.Image)
        assertEquals(1,calls)
        (result as CaptureResult.Image).bitmap.recycle()
    }
    @Test fun timeoutFallsThroughButUserCancellationDoesNot()=runBlocking {
        var calls=0
        val timed=CapturePipeline(listOf(CapturePipeline.Source("timeout",false) {
            withTimeoutOrNull(30) {delay(1000);image()}
        }),readText={calls++;"visible"},recognize={null},needsProjection=false).capture(false)
        assertEquals("visible",(timed as CaptureResult.Text).text)
        val task=launch {
            CapturePipeline(listOf(CapturePipeline.Source("cancel",false) {delay(1000);image()}),
                readText={calls++;"wrong"},recognize={null},needsProjection=false).capture(false)
        }
        delay(30);task.cancelAndJoin()
        assertEquals(1,calls)
    }
    @Test fun failedChannelsUseTextAndLockStopsFurtherReading()=runBlocking {
        val result=CapturePipeline(listOf(CapturePipeline.Source("failed",false) {throw IllegalStateException()}),
            readText={"控件题目 6 × 7"},recognize={null},needsProjection=true).capture(true)
        assertTrue(result is CaptureResult.Text)
        val locked=CapturePipeline(emptyList(),readText={error("Locked")},recognize={null},
            needsProjection=true,isAllowed={false}).capture(false)
        assertTrue(locked is CaptureResult.Blocked)
    }
    @Test fun blackWhiteAndDarkTextAreDistinguished() {
        for(color in listOf(Color.WHITE,Color.BLACK)) {
            val blank=Bitmap.createBitmap(500,1000,Bitmap.Config.ARGB_8888).apply {eraseColor(color)}
            try {assertTrue(ContentPreparer.looksBlank(blank))} finally {blank.recycle()}
        }
        val dark=Bitmap.createBitmap(500,1000,Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.BLACK)
            Canvas(this).drawText("12 + 30 = ?",25f,300f,Paint().apply {color=Color.WHITE;textSize=24f})
        }
        try {assertFalse(ContentPreparer.looksBlank(dark))} finally {dark.recycle()}
    }
}
