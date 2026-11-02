package com.local.screenstudy

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.local.screenstudy.capture.RootCapture
import com.local.screenstudy.capture.RootMethod
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.io.FileInputStream

class DrmBoundaryCaptureTest {
    @Test fun compareSelfGeneratedGpuProtectionLevels()=runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("authorizedRoot")=="true")
        val inst=InstrumentationRegistry.getInstrumentation()
        val context=ApplicationProvider.getApplicationContext<Context>()
        val dir=File(context.getExternalFilesDir(null),"drm-boundary").apply {mkdirs()}
        fun record(line: String) {
            File(dir,"captures.txt").appendText(line+"\n")
            inst.sendStatus(2,Bundle().apply {putString("boundary",line)})
        }
        for(mode in listOf("gpu_plain","gpu_secure","gpu_protected")) {
            context.startActivity(Intent().setClassName("com.local.screenstudy.test","com.local.screenstudy.DrmBoundaryActivity")
                .putExtra("mode",mode).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            delay(3500)
            val path="/sdcard/Android/data/com.local.screenstudy.test/files/$mode.txt"
            val state=inst.uiAutomation.executeShellCommand("cat $path").use {pfd->FileInputStream(pfd.fileDescriptor).bufferedReader().readText()}
            record("$mode state=$state")
            assertTrue("Fixture must render before capture: $state",state.contains("RENDER_OK"))
            if(mode=="gpu_protected") {
                assertTrue(state.contains("contextProtected=1"));assertTrue(state.contains("surfaceProtected=1"))
            }
            val rect=Regex("rect=(\\d+),(\\d+),(\\d+),(\\d+)").find(state)!!.groupValues.drop(1).map {it.toInt()}
            for(method in RootMethod.entries) {
                RootCapture.retry()
                val image=RootCapture.capture(true,method,context)
                try {
                    val colors=if(image==null)"no image" else {
                        File(dir,"$mode-${method.name}.png").outputStream().use {image.compress(Bitmap.CompressFormat.PNG,100,it)}
                        listOf(image.getPixel(rect[0]+rect[2]/4,rect[1]+rect[3]/4),
                            image.getPixel(rect[0]+rect[2]*3/4,rect[1]+rect[3]/4),
                            image.getPixel(rect[0]+rect[2]/2,rect[1]+rect[3]*7/8)).joinToString {"%08x".format(it)}
                    }
                    record("$mode ${method.name}: ${RootCapture.detail.value}; red/green/blue=$colors")
                    if(mode=="gpu_plain" || (mode=="gpu_secure" && method==RootMethod.SURFACE))
                        assertEquals("Control colors must be rendered and captured","ffff0000, ff00ff00, ff0000ff",colors)
                } finally {image?.recycle()}
            }
        }
    }
}
