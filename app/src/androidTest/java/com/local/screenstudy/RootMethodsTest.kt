package com.local.screenstudy

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.local.screenstudy.capture.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class RootMethodsTest {
    private val context=ApplicationProvider.getApplicationContext<Context>()
    private suspend fun fixture(secure: Boolean) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("authorizedRoot")=="true")
        assumeTrue(Build.VERSION.SDK_INT==29)
        context.startActivity(Intent().setClassName("com.local.screenstudy.test","com.local.screenstudy.QuestionFixtureActivity")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            .putExtra("canvas",true).putExtra("secure",secure))
        delay(2000)
    }
    private fun record(name: String,bitmap: Bitmap?) {
        val dir=File(context.getExternalFilesDir(null),"root-comparison").apply {mkdirs()}
        if(bitmap!=null) File(dir,"$name.png").outputStream().use {bitmap.compress(Bitmap.CompressFormat.PNG,100,it)}
        val summary="$name: ${RootCapture.detail.value}"
        File(dir,"results.txt").appendText(summary+"\n")
        InstrumentationRegistry.getInstrumentation().sendStatus(2,Bundle().apply {putString("root_method",summary)})
    }
    @Test fun automaticSessionReturnsFreshFramesAndClosesHelper()=runBlocking {
        fixture(false)
        val session=RootCapture.Session()
        RootCapture.retry()
        try {
            val first=RootCapture.capture(true,RootMethod.SURFACE,context,session)
            try {
                assertNotNull(first)
                assertEquals(android.graphics.Color.rgb(24,24,24),first!!.getPixel(540,1000))
                record("session-first",first)
            } finally {first?.recycle()}
            assertTrue(session.isRunning)
            context.startActivity(Intent().setClassName("com.local.screenstudy.test","com.local.screenstudy.QuestionFixtureActivity")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK).putExtra("question","9 + 8 = ?"))
            delay(800)
            val next=RootCapture.capture(true,RootMethod.SURFACE,context,session)
            try {
                assertNotNull(next)
                assertEquals(android.graphics.Color.WHITE,next!!.getPixel(540,1000))
                assertTrue(ContentPreparer.ocr(next).contains("9"))
                record("session-next",next)
            } finally {next?.recycle()}
        } finally {session.close()}
        assertFalse(session.isRunning)
    }
    @Test fun normalCanvasAllMethodsHaveCorrectPixelsAndText()=runBlocking {
        fixture(false)
        for(method in RootMethod.entries) {
            RootCapture.retry()
            val bitmap=RootCapture.capture(true,method,context)
            try {
                record("normal-${method.name}",bitmap)
                assertNotNull(method.name,bitmap)
                assertEquals(1080,bitmap!!.width);assertEquals(2160,bitmap.height)
                val text=ContentPreparer.ocr(bitmap)
                assertTrue("${method.name}: $text",text.contains("12") && text.contains("30"))
                assertEquals("Background color must preserve RGB channels",android.graphics.Color.rgb(24,24,24),bitmap.getPixel(540,1000))
            } finally {bitmap?.recycle()}
        }
    }
    @Test fun secureCanvasSurfaceAndProductionRouterCaptureQuestion()=runBlocking {
        fixture(true)
        for(method in listOf(RootMethod.PNG,RootMethod.RAW)) {
            RootCapture.retry()
            val bitmap=RootCapture.capture(true,method,context)
            try {record("secure-${method.name}",bitmap)} finally {bitmap?.recycle()}
        }
        val graph=(context.applicationContext as StudyApplication).graph
        graph.settings.loaded.first {it}
        val original=graph.settings.settings.value
        try {
            graph.settings.save(original.copy(rootMethod="SURFACE",rootFirst=true))
            RootCapture.retry()
            val result=CaptureRouter(context).capture(null,fullDisplay=true)
            assertTrue("Surface route must produce an image",result is CaptureResult.Image)
            val frame=result as CaptureResult.Image
            try {
                record("secure-SURFACE",frame.bitmap)
                assertEquals("Root · SurfaceControl 安全图层",frame.channel)
                val text=ContentPreparer.ocr(frame.bitmap)
                assertTrue("Secure question is actually visible: $text",text.contains("12") && text.contains("30"))
            } finally {frame.bitmap.recycle()}
        } finally {
            graph.settings.save(original)
            context.startActivity(Intent(context,MainActivity::class.java).putExtra("tab","settings")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
            delay(1000)
        }
    }
}
