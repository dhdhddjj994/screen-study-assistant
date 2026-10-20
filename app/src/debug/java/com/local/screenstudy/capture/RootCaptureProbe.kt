package com.local.screenstudy.capture

import kotlinx.coroutines.runBlocking

/** Read-only command-line fixture for the isolated AOSP emulator. No Android component is exported. */
object RootCaptureProbe {
    @JvmStatic fun main(args: Array<String>)=runBlocking {
        val bitmap=RootCapture.capture()
        if(bitmap==null) error("Root capture rejected: ${RootCapture.status.value}")
        try {
            check(bitmap.width>100 && bitmap.height>100)
            check(!ContentPreparer.looksBlank(bitmap))
            println("ROOT_CAPTURE_PASS width=${bitmap.width} height=${bitmap.height} status=${RootCapture.status.value}")
        } finally {bitmap.recycle()}
    }
}
