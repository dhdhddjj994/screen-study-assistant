package com.local.screenstudy

import android.content.Context
import android.content.Intent
import android.view.WindowManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.local.screenstudy.capture.*
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.delay
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Explicit opt-in: run only on the owner's app-authorized rooted device. */
class AuthorizedRootTest {
    @Test fun appUidCapturesThroughProductionRouter() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("authorizedRoot") == "true")
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.startActivity(Intent().setClassName("com.local.screenstudy.test","com.local.screenstudy.QuestionFixtureActivity")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK).putExtra("canvas",true))
        delay(2000)
        assertTrue(android.os.Process.myUid() >= 10000)
        RootCapture.retry()
        val direct = RootCapture.capture(requestPermission = true)
        assertNotNull("App UID must have usable su and a nonblank PNG", direct)
        direct!!.recycle()
        val result = CaptureRouter(context).capture(null, fullDisplay = true)
        assertTrue(result is CaptureResult.Image)
        val frame = result as CaptureResult.Image
        try {
            assertTrue(frame.channel.startsWith("Root · "))
            val bounds = context.getSystemService(WindowManager::class.java).displayBounds(true)
            assertEquals(bounds.width(), frame.bitmap.width)
            assertEquals(bounds.height(), frame.bitmap.height)
            assertFalse(ContentPreparer.looksBlank(frame.bitmap))
            assertEquals("已验证可用", RootCapture.status.value)
        } finally { frame.bitmap.recycle() }
    }
}
