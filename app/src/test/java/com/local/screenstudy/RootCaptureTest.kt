package com.local.screenstudy

import com.local.screenstudy.capture.RootCapture
import org.junit.Assert.*
import org.junit.Test

class RootCaptureTest {
    @Test fun rejectsShellErrorsAndTruncatedOutputBeforeDecode() {
        assertFalse(RootCapture.validPng("permission denied".toByteArray()))
        val signature=byteArrayOf(137.toByte(),80,78,71,13,10,26,10)
        assertFalse(RootCapture.validPng(signature))
        assertTrue(RootCapture.validPng(signature+ByteArray(16)))
        assertFalse(RootCapture.validPng(byteArrayOf(0)+signature+ByteArray(16)))
    }
}
