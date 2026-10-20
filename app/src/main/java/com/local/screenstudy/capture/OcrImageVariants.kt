package com.local.screenstudy.capture

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import kotlin.math.max
import kotlin.math.sqrt

internal object OcrImageVariants {
    /** Gray, contrast-normalized, light background. Never overwrites the original. */
    fun enhance(source: Bitmap, enlarge: Boolean): Bitmap {
        val wanted=if(enlarge) 2f else 1f
        val scale=minOf(wanted,2400f/max(source.width,source.height),
            sqrt(4_000_000f/(source.width.toFloat()*source.height))).coerceAtLeast(.1f)
        val sized=Bitmap.createScaledBitmap(source,max(1,(source.width*scale).toInt()),max(1,(source.height*scale).toInt()),true)
        val pixels=IntArray(sized.width*sized.height)
        sized.getPixels(pixels,0,sized.width,0,0,sized.width,sized.height)
        val histogram=IntArray(256)
        for(i in pixels.indices) {
            val c=pixels[i]
            val gray=(Color.red(c)*77+Color.green(c)*150+Color.blue(c)*29) shr 8
            pixels[i]=(gray*Color.alpha(c)+255*(255-Color.alpha(c)))/255
            histogram[pixels[i]]++
        }
        fun percentile(f: Float): Int {
            val target=(pixels.size*f).toInt()
            var n=0
            for(i in histogram.indices) {n+=histogram[i];if(n>target)return i}
            return 255
        }
        val low=percentile(.005f);val high=percentile(.995f)
        val invert=percentile(.5f)<128
        for(i in pixels.indices) {
            var g=if(high-low>=8) ((pixels[i]-low)*255/(high-low)).coerceIn(0,255) else pixels[i]
            if(invert) g=255-g
            pixels[i]=Color.rgb(g,g,g)
        }
        val output=Bitmap.createBitmap(pixels,sized.width,sized.height,Bitmap.Config.ARGB_8888)
        if(sized!==source) sized.recycle()
        return output
    }

    fun tiles(width: Int,height: Int): List<Rect> {
        if(max(width,height)<1000) return emptyList()
        val overlap=40
        val xs=if(width>1800) listOf(0 to (width/2+overlap), (width/2-overlap) to width) else listOf(0 to width)
        val ys=if(height>1200) listOf(0 to (height/2+overlap), (height/2-overlap) to height) else listOf(0 to height)
        return ys.flatMap { (top,bottom) -> xs.map { (left,right) -> Rect(left,top,right,bottom) } }
            .takeIf {it.size>1}.orEmpty()
    }
}
