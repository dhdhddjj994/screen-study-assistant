package com.local.screenstudy.capture

import android.content.Context
import android.graphics.Bitmap
import android.graphics.RectF
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.coroutineContext

data class RecognizedText(val text: String,val method: String)
internal data class OcrLine(val text: String,val bounds: RectF)

internal class ScreenTextRecognizer(
    private val context: Context,
    private val primary: suspend (Bitmap) -> List<OcrLine> = {mlKit(it)},
) {
    suspend fun read(bitmap: Bitmap): RecognizedText? {
        var best: RecognizedText?=null
        var bestScore=0
        fun keep(text: String,method: String) {
            val candidate=text.trim().take(16000)
            val score=QuestionText.score(candidate)
            if(score>bestScore) {
                best=RecognizedText(candidate,method)
                bestScore=score
            }
        }
        fun readRows(lines: List<OcrLine>) = QuestionText.inReadingOrder(lines.map {
            QuestionText.Fragment(it.text, it.bounds.left, it.bounds.centerY(), it.bounds.height())
        })
        withTimeoutOrNull(7500) {
            val original=attempt(bitmap)
            keep(readRows(original),"本地 OCR")
            val small=original.any {it.bounds.height() in 1f..18f}
            if(!small && !QuestionText.needsMore(best?.text.orEmpty())) return@withTimeoutOrNull
            withEnhanced(bitmap) {enhanced ->
                keep(readRows(attempt(enhanced)),"增强 OCR")
            }
            if(small || QuestionText.needsMore(best?.text.orEmpty())) {
                val tileLines=mutableListOf<OcrLine>()
                for(rect in OcrImageVariants.tiles(bitmap.width,bitmap.height)) {
                    coroutineContext.ensureActive()
                    val crop=Bitmap.createBitmap(bitmap,rect.left,rect.top,rect.width(),rect.height())
                    try {
                        withEnhanced(crop) {tile ->
                            val sx=rect.width().toFloat()/tile.width;val sy=rect.height().toFloat()/tile.height
                            for(line in attempt(tile)) {
                                val b=line.bounds
                                val mapped=OcrLine(line.text,RectF(rect.left+b.left*sx,rect.top+b.top*sy,rect.left+b.right*sx,rect.top+b.bottom*sy))
                                if(tileLines.none {it.text==mapped.text && RectF.intersects(it.bounds,mapped.bounds)}) tileLines.add(mapped)
                            }
                        }
                    } finally {if(crop!==bitmap)crop.recycle()}
                }
                keep(readRows(tileLines),"分区放大 OCR")
            }
        }
        if(best==null) {
            withEnhanced(bitmap) {prepared ->
                val fallback=withTimeoutOrNull(6500) {TesseractOcr.read(context,prepared)}
                if(fallback!=null) keep(fallback,"Tesseract 备用 OCR")
            }
        }
        return best
    }

    // Keep allocation and disposal inside the same dispatcher scope: cancellation while
    // returning from withContext must not strand an undelivered native bitmap.
    private suspend fun <T> withEnhanced(bitmap: Bitmap, block: suspend (Bitmap) -> T): T =
        withContext(Dispatchers.Default) {
            val prepared=OcrImageVariants.enhance(bitmap,true)
            try {block(prepared)} finally {prepared.recycle()}
        }

    private suspend fun attempt(bitmap: Bitmap): List<OcrLine> = try {
        withTimeoutOrNull(3500) {primary(bitmap)}.orEmpty()
    } catch(e: CancellationException) {throw e}
    catch(_: Exception) {emptyList()}

    internal companion object {
        suspend fun mlKit(bitmap: Bitmap): List<OcrLine> {
            val recognizer=TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
            val owned=bitmap.copy(Bitmap.Config.ARGB_8888,false)
            val task=try {recognizer.process(InputImage.fromBitmap(owned,0))}
            catch(e: Exception) {owned.recycle();recognizer.close();throw e}
            task.addOnCompleteListener {owned.recycle();recognizer.close()}
            return task.await().textBlocks.flatMap {it.lines}.mapNotNull {line ->
                line.boundingBox?.let {OcrLine(line.text,RectF(it))}
            }
        }
    }
}
