package com.local.screenstudy.capture

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.util.Base64
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.local.screenstudy.StudyException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import kotlin.math.max

object ContentPreparer {
    suspend fun loadImage(context: Context, uri: Uri): Bitmap = withContext(Dispatchers.IO) {
        if(uri.scheme != "content") throw StudyException("请通过系统图片选择器导入图片")
        try {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver,uri)) { decoder,info,_ ->
                decoder.allocator=ImageDecoder.ALLOCATOR_SOFTWARE
                val scale= minOf(1f, 2048f/max(info.size.width, info.size.height))
                decoder.setTargetSize(max(1,(info.size.width*scale).toInt()),max(1,(info.size.height*scale).toInt()))
            }
        } catch (_: Exception) { throw StudyException("图片无法打开，请换一张截图") }
    }
    suspend fun imageData(bitmap: Bitmap): String = withContext(Dispatchers.Default) {
        val scale=minOf(1f,2048f/max(bitmap.width,bitmap.height))
        val resized=if(scale < 1f) Bitmap.createScaledBitmap(bitmap,max(1,(bitmap.width*scale).toInt()),max(1,(bitmap.height*scale).toInt()),true) else bitmap
        try {
            val stream=ByteArrayOutputStream()
            resized.compress(Bitmap.CompressFormat.PNG,100,stream)
            var mime="image/png"
            if(stream.size() > 4*1024*1024) {
                stream.reset(); resized.compress(Bitmap.CompressFormat.JPEG,90,stream); mime="image/jpeg"
            }
            if(stream.size() > 4*1024*1024) throw StudyException("图片过大，请缩小选区")
            "data:$mime;base64,"+Base64.encodeToString(stream.toByteArray(),Base64.NO_WRAP)
        } finally { if(resized !== bitmap) resized.recycle() }
    }
    suspend fun ocr(bitmap: Bitmap): String {
        val recognizer=TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
        // ML Kit's Task outlives a cancelled coroutine. Give it a separate bitmap
        // so cancelling a scan can safely release the caller's original image.
        val owned=bitmap.copy(Bitmap.Config.ARGB_8888,false)
        val task=try { recognizer.process(InputImage.fromBitmap(owned,0)) }
        catch(e: Exception) { owned.recycle();recognizer.close();throw e }
        task.addOnCompleteListener { owned.recycle();recognizer.close() }
        try {
            val text=task.await().text
            if(text.isBlank()) throw StudyException("未识别到文字，请框选清晰题目或使用支持图片的模型")
            return text
        } catch(e: kotlinx.coroutines.CancellationException) { throw e }
        catch(e: StudyException) { throw e }
        catch(_: Exception) { throw StudyException("本地文字识别失败，请重试或手动输入") }
    }
    fun looksBlank(bitmap: Bitmap): Boolean {
        // A filtered thumbnail includes thin glyphs that a sparse point grid can miss.
        val thumb=Bitmap.createScaledBitmap(bitmap,minOf(96,bitmap.width),minOf(160,bitmap.height),true)
        try {
            var low=255;var high=0
            for(y in 0 until thumb.height) for(x in 0 until thumb.width) {
                val c=thumb.getPixel(x,y)
                val value=(((c shr 16) and 255)*77+((c shr 8) and 255)*150+(c and 255)*29) shr 8
                low=minOf(low,value);high=maxOf(high,value)
            }
            return high-low<=2
        } finally {if(thumb!==bitmap) thumb.recycle()}
    }
}
