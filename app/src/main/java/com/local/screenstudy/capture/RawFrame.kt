package com.local.screenstudy.capture

import android.graphics.Bitmap
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** screencap's little-endian header followed by tightly packed pixel rows. */
internal object RawFrame {
    data class Header(val width: Int, val height: Int, val format: Int, val offset: Int, val bpp: Int)
    fun header(bytes: ByteArray): Header? {
        if(bytes.size < 12) return null
        val input=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val width=input.int; val height=input.int; val format=input.int
        if(width !in 1..8192 || height !in 1..8192 || width.toLong()*height>24_000_000) return null
        val bpp=when(format) {1,2,5 -> 4; 3 -> 3; 4 -> 2; else -> return null}
        val offset=bytes.size.toLong()-width.toLong()*height*bpp
        if(offset!=12L && offset!=16L) return null
        return Header(width,height,format,offset.toInt(),bpp)
    }
    fun decode(bytes: ByteArray): Bitmap? {
        val h=header(bytes) ?: return null
        val colors=IntArray(h.width*h.height)
        var p=h.offset
        fun u(i: Int)=bytes[i].toInt() and 255
        for(i in colors.indices) {
            val r: Int; val g: Int; val b: Int; val a: Int
            when(h.format) {
                4 -> { val v=u(p) or (u(p+1) shl 8); r=((v shr 11) and 31)*255/31; g=((v shr 5) and 63)*255/63; b=(v and 31)*255/31; a=255 }
                5 -> {b=u(p);g=u(p+1);r=u(p+2);a=u(p+3)}
                else -> {r=u(p);g=u(p+1);b=u(p+2);a=if(h.format==1)u(p+3) else 255}
            }
            colors[i]=(a shl 24) or (r shl 16) or (g shl 8) or b
            p+=h.bpp
        }
        return Bitmap.createBitmap(colors,h.width,h.height,Bitmap.Config.ARGB_8888)
    }
}
