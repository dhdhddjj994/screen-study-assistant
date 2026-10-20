package com.local.screenstudy.capture

import android.content.Context
import android.graphics.Bitmap
import com.googlecode.tesseract.android.TessBaseAPI
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/** Independent offline engine. Work and image ownership survive caller cancellation safely. */
internal object TesseractOcr {
    private val worker=Executors.newSingleThreadExecutor {r->Thread(r,"study-tesseract").apply {isDaemon=true}}
    private val canceller=Executors.newSingleThreadScheduledExecutor {r->Thread(r,"study-ocr-cancel").apply {isDaemon=true}}
    suspend fun read(context: Context,bitmap: Bitmap): String? = suspendCancellableCoroutine {cont ->
        val owned=bitmap.copy(Bitmap.Config.ARGB_8888,false)
        worker.execute {
            var api: TessBaseAPI?=null
            var engine: TessBaseAPI?=null
            val lock=Any()
            val poll=canceller.scheduleWithFixedDelay({
                if(!cont.isActive) synchronized(lock) {api?.stop()}
            },100,100,TimeUnit.MILLISECONDS)
            try {
                if(!cont.isActive) return@execute
                val directory=File(context.filesDir,"ocr-4.1.0/tessdata").apply {mkdirs()}
                for(language in listOf("chi_sim","eng")) {
                    val destination=File(directory,"$language.traineddata")
                    if(!destination.exists()) {
                        val temporary=File(directory,"$language.tmp")
                        context.assets.open("tessdata/$language.traineddata").use {input ->
                            temporary.outputStream().use {input.copyTo(it)}
                        }
                        check(temporary.renameTo(destination))
                    }
                }
                val tess=TessBaseAPI()
                engine=tess
                if(!tess.init(directory.parentFile!!.absolutePath,"chi_sim+eng",TessBaseAPI.OEM_LSTM_ONLY)) return@execute
                if(!cont.isActive) return@execute
                tess.pageSegMode=TessBaseAPI.PageSegMode.PSM_SPARSE_TEXT
                tess.setImage(owned)
                synchronized(lock) {api=tess}
                // getUTF8Text alone cannot be interrupted; hOCR runs the cancellable recognition.
                tess.getHOCRText(0)
                if(cont.isActive) {
                    val text=tess.getUTF8Text()?.takeIf {it.isNotBlank() && tess.meanConfidence()>=35}
                    cont.resume(text)
                }
            } catch(_: Exception) {if(cont.isActive) cont.resume(null)}
            catch(_: LinkageError) {if(cont.isActive) cont.resume(null)}
            finally {
                poll.cancel(false)
                synchronized(lock) {api=null;engine?.recycle()}
                owned.recycle()
                if(cont.isActive) cont.resume(null)
            }
        }
    }
}
