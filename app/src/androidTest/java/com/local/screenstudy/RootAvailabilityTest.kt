package com.local.screenstudy

import android.os.Bundle
import androidx.test.platform.app.InstrumentationRegistry
import com.local.screenstudy.capture.RootCapture
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Both our unrooted phone and stock AOSP app UID must fail closed. */
class RootAvailabilityTest {
    @Test fun unavailableRootIsRejectedWithoutBreakingOrdinaryCapture()=runBlocking {
        RootCapture.retry()
        val frame=RootCapture.capture()
        try {
            assertNull("Do not run this negative test with an app-authorized su manager",frame)
            assertEquals("未授权或不可用",RootCapture.status.value)
            InstrumentationRegistry.getInstrumentation().sendStatus(2,Bundle().apply {
                putString("root_app_uid","rejected as expected")
            })
        } finally {frame?.recycle()}
    }
}
