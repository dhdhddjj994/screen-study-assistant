package com.local.screenstudy.capture

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.Executors
import kotlin.coroutines.resume

/** Only fixed, read-only commands; never accepts command text from the model or screen. */
object RootCapture {
    val status=MutableStateFlow("按需验证")
    private val mutex=Mutex()
    private val workers=Executors.newCachedThreadPool {r->Thread(r,"study-root-capture").apply {isDaemon=true}}
    private var verified=false
    private var aospSu=false
    private var retryAfter=0L

    suspend fun capture(requestPermission: Boolean=false): Bitmap? = mutex.withLock {
        if(SystemClock.elapsedRealtime()<retryAfter) return@withLock null
        fun failed(): Bitmap? {
            verified=false
            retryAfter=SystemClock.elapsedRealtime()+60_000
            status.value="未授权或不可用"
            return null
        }
        try {
            if(!verified) {
                aospSu=false
                var identity=command("id -u",256,if(requestPermission)10_000 else 2500)?.toString(Charsets.UTF_8)?.trim()
                if(identity!="0") {
                    aospSu=true
                    identity=command("id -u",256,1500)?.toString(Charsets.UTF_8)?.trim()
                }
                if(identity!="0") return@withLock failed()
            }
            val bytes=command("exec /system/bin/screencap -p",16*1024*1024,3500) ?: return@withLock failed()
            if(!validPng(bytes)) return@withLock failed()
            val bounds=BitmapFactory.Options().apply {inJustDecodeBounds=true}
            BitmapFactory.decodeByteArray(bytes,0,bytes.size,bounds)
            if(bounds.outWidth !in 1..8192 || bounds.outHeight !in 1..8192 ||
                bounds.outWidth.toLong()*bounds.outHeight>24_000_000) return@withLock failed()
            val bitmap=BitmapFactory.decodeByteArray(bytes,0,bytes.size) ?: return@withLock failed()
            if(ContentPreparer.looksBlank(bitmap)) {bitmap.recycle();return@withLock failed()}
            verified=true
            status.value="已验证可用"
            bitmap
        } catch(e: CancellationException) {throw e}
        catch(_: Exception) {failed()}
    }

    /** Used only by the user's explicit retry button, never by the automatic loop. */
    fun retry() {retryAfter=0;verified=false;status.value="按需验证"}

    internal fun validPng(bytes: ByteArray): Boolean =
        bytes.size>=24 && bytes.take(8)==listOf(137,80,78,71,13,10,26,10).map {it.toByte()}

    private suspend fun command(command: String,limit: Int,timeout: Long): ByteArray? =
        withTimeoutOrNull(timeout) {
            suspendCancellableCoroutine {cont ->
                val lock=Any()
                var process: Process?=null
                cont.invokeOnCancellation {
                    synchronized(lock) {process?.destroyForcibly()}
                }
                workers.execute {
                    var active: Process?=null
                    try {
                        synchronized(lock) {
                            if(cont.isActive) {
                                val args=if(aospSu) listOf("su","0","sh","-c",command) else listOf("su","-c",command)
                                active=ProcessBuilder(args).redirectError(File("/dev/null")).start()
                                process=active
                            }
                        }
                        val p=active ?: return@execute
                        p.outputStream.close()
                        val output=ByteArrayOutputStream()
                        p.inputStream.use {input ->
                            val buffer=ByteArray(8192)
                            while(cont.isActive) {
                                val count=input.read(buffer)
                                if(count<0) break
                                if(output.size()+count>limit) throw IllegalStateException("Capture limit")
                                output.write(buffer,0,count)
                            }
                        }
                        if(cont.isActive) cont.resume(if(p.waitFor()==0) output.toByteArray() else null)
                    } catch(_: Exception) {if(cont.isActive) cont.resume(null)}
                    finally {synchronized(lock) {active?.destroyForcibly();process=null}}
                }
            }
        }
}
