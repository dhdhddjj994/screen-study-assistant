package com.local.screenstudy

import com.local.screenstudy.capture.RawFrame
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class RawFrameTest {
    private fun frame(w: Int,h: Int,format: Int,payload: Int,headerSize: Int=16)=
        ByteArray(headerSize+payload).also {ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putInt(w).putInt(h).putInt(format)}
    @Test fun supportsExactLegacyAndDataspaceHeaders() {
        assertEquals(16,RawFrame.header(frame(2,3,1,24))!!.offset)
        assertEquals(12,RawFrame.header(frame(2,3,1,24,12))!!.offset)
        assertEquals(2,RawFrame.header(frame(2,3,4,12))!!.bpp)
    }
    @Test fun rejectsTruncatedOversizedAndUnknownFrames() {
        assertNull(RawFrame.header(frame(2,3,1,23)))
        assertNull(RawFrame.header(frame(Int.MAX_VALUE,Int.MAX_VALUE,1,0)))
        assertNull(RawFrame.header(frame(2,3,99,24)))
        assertNull(RawFrame.header(ByteArray(8)))
    }
}
