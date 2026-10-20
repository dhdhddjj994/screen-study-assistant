package com.local.screenstudy

import android.content.Context
import android.graphics.*
import android.os.Bundle
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.local.screenstudy.capture.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class OcrFallbackTest {
    private val context=ApplicationProvider.getApplicationContext<Context>()
    private fun picture(size: Float=48f,dark: Boolean=false): Bitmap =
        Bitmap.createBitmap(900,450,Bitmap.Config.ARGB_8888).apply {
            eraseColor(if(dark)Color.rgb(24,24,24) else Color.WHITE)
            val paint=Paint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize=size;color=if(dark)Color.rgb(205,205,205) else Color.BLACK
                typeface=Typeface.create("sans-serif",Typeface.NORMAL)
            }
            Canvas(this).drawText("学习测试 12 + 30 = ?",30f,200f,paint)
        }
    @Test fun independentEngineRecoversWhenPrimaryThrows()=runBlocking {
        val bitmap=picture()
        try {
            val result=ScreenTextRecognizer(context,primary={throw IllegalStateException("Synthetic engine failure")}).read(bitmap)
            assertNotNull(result)
            assertEquals("Tesseract 备用 OCR",result!!.method)
            assertTrue(result.text.contains("12") && result.text.contains("30"))
            InstrumentationRegistry.getInstrumentation().sendStatus(2,Bundle().apply {putString("fallback_ocr",result.text)})
        } finally {bitmap.recycle()}
    }
    @Test fun smallDarkTextAndTileGeometry()=runBlocking {
        val bitmap=picture(13f,true)
        try {
            val baseline=ScreenTextRecognizer.mlKit(bitmap).joinToString(" ") {it.text}
            val result=ScreenTextRecognizer(context).read(bitmap)
            assertNotNull(result)
            assertTrue(result!!.text.contains("12") && result.text.contains("30"))
            InstrumentationRegistry.getInstrumentation().sendStatus(2,Bundle().apply {
                putString("small_dark_ocr","baseline=$baseline enhanced=${result.text} method=${result.method}")
            })
            val tiles=OcrImageVariants.tiles(1260,2800)
            assertEquals(2,tiles.size)
            assertEquals(0,tiles.first().top);assertEquals(2800,tiles.last().bottom)
            assertTrue(tiles.first().bottom>tiles.last().top)
        } finally {bitmap.recycle()}
    }
    @Test fun cancellationLeavesOriginalBitmapOwnedByCaller()=runBlocking {
        val bitmap=picture()
        val task=launch {ScreenTextRecognizer(context,primary={delay(10_000);emptyList()}).read(bitmap)}
        delay(30);task.cancelAndJoin()
        assertFalse(bitmap.isRecycled)
        bitmap.recycle()
    }
    @Test fun cancellationDisposesEnhancedBitmapButPreservesOriginal()=runBlocking {
        val bitmap=picture()
        val enhanced=CompletableDeferred<Bitmap>()
        val task=launch {
            ScreenTextRecognizer(context,primary={image ->
                if(image!==bitmap) {
                    enhanced.complete(image)
                    awaitCancellation()
                }
                emptyList()
            }).read(bitmap)
        }
        try {
            val owned=withTimeout(5000) {enhanced.await()}
            task.cancelAndJoin()
            assertTrue(owned.isRecycled)
            assertFalse(bitmap.isRecycled)
        } finally {task.cancelAndJoin();bitmap.recycle()}
    }
}
