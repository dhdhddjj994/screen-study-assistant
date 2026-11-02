package com.local.screenstudy.capture

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.content.Context
import android.os.Build
import android.view.WindowManager
import com.local.screenstudy.displayBounds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.DataInputStream
import java.util.concurrent.Executors
import kotlin.coroutines.resume

/** Only fixed, read-only commands; never accepts command text from the model or screen. */
object RootCapture {
    val status=MutableStateFlow("按需验证")
    val detail=MutableStateFlow("")
    private val mutex=Mutex()
    private val workers=Executors.newCachedThreadPool {r->Thread(r,"study-root-capture").apply {isDaemon=true}}
    @Volatile private var verified=false
    private var aospSu=false
    private val retryAfter=java.util.concurrent.ConcurrentHashMap<RootMethod,Long>()

    /** Owned by one automatic run. Closing it interrupts IO and never permits another spawn. */
    class Session : java.io.Closeable {
        private val lock=Any()
        private var process: Process?=null
        private var commandKey=""
        private var closed=false
        internal val isRunning get() = synchronized(lock) {process?.isAlive==true}
        override fun close() = synchronized(lock) {
            closed=true
            runCatching {process?.outputStream?.close()} // EOF also reaches the system-UID helper.
            process?.destroyForcibly();process=null
        }
        internal suspend fun frame(command: String): ByteArray? = withTimeoutOrNull(8000) {
            suspendCancellableCoroutine { cont ->
                cont.invokeOnCancellation { close() }
                workers.execute {
                    try {
                        val p=synchronized(lock) {
                            if(closed || !cont.isActive) null else {
                                if(commandKey!=command || process?.isAlive!=true) {
                                    process?.destroyForcibly()
                                    process=ProcessBuilder("su","-c",command).redirectError(File("/dev/null")).start()
                                    commandKey=command
                                }
                                process
                            }
                        } ?: run {if(cont.isActive) cont.resume(null);return@execute}
                        p.outputStream.write(1);p.outputStream.flush()
                        val input=DataInputStream(p.inputStream)
                        val size=input.readInt()
                        require(size in 24..32*1024*1024)
                        val frame=ByteArray(size)
                        input.readFully(frame)
                        if(cont.isActive) cont.resume(frame)
                    } catch(_: Exception) {close();if(cont.isActive) cont.resume(null)}
                }
            }
        }
    }

    suspend fun capture(requestPermission: Boolean=false, method: RootMethod=RootMethod.PNG,
        context: Context?=null, session: Session?=null): Bitmap? = mutex.withLock {
        if(SystemClock.elapsedRealtime()<(retryAfter[method] ?: 0L)) return@withLock null
        val started=SystemClock.elapsedRealtime()
        var ownedBitmap: Bitmap?=null
        detail.value="${method.label} · 检测中"
        fun failed(): Bitmap? {
            verified=false
            retryAfter[method]=SystemClock.elapsedRealtime()+60_000
            status.value="未授权或不可用"
            detail.value="${method.label} · 无有效画面 / 未授权 / 系统不支持 · ${SystemClock.elapsedRealtime()-started} ms"
            return null
        }
        try {
            if(context?.getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked==true)
                return@withLock failed()
            if(!verified) {
                aospSu=false
                var identity=command("id -u",256,if(requestPermission)10_000 else 2500)?.toString(Charsets.UTF_8)?.trim()
                if(identity!="0") {
                    aospSu=true
                    identity=command("id -u",256,1500)?.toString(Charsets.UTF_8)?.trim()
                }
                if(identity!="0") return@withLock failed()
            }
            val captureCommand=when(method) {
                RootMethod.PNG -> "exec /system/bin/screencap -p"
                RootMethod.RAW -> "exec /system/bin/screencap"
                RootMethod.SURFACE -> {
                    if(Build.VERSION.SDK_INT!=29 || context==null || aospSu) return@withLock failed()
                    val manager=context.getSystemService(WindowManager::class.java)
                    val bounds=manager.displayBounds(true)
                    @Suppress("DEPRECATION") val rotation=manager.defaultDisplay.rotation
                    val apk=context.applicationInfo.sourceDir
                    val helper="CLASSPATH=${quote(apk)} /system/bin/app_process /system/bin com.local.screenstudy.capture.SurfaceCaptureHelper ${bounds.width()} ${bounds.height()} $rotation${if(session!=null) " --stream" else ""}"
                    "exec su 1000 -c ${quote(helper)}"
                }
            }
            val bytes=(if(method==RootMethod.SURFACE && session!=null) session.frame(captureCommand)
                else command(captureCommand,if(method==RootMethod.RAW)96*1024*1024 else 32*1024*1024,
                    if(method==RootMethod.SURFACE)8000 else 5000)) ?: return@withLock failed()
            val bitmap=withContext(Dispatchers.Default) {
                (if(method==RootMethod.RAW) RawFrame.decode(bytes) else decodePng(bytes)).also {ownedBitmap=it}
            } ?: return@withLock failed()
            if(ContentPreparer.looksBlank(bitmap)) return@withLock failed()
            verified=true
            status.value="已验证可用"
            detail.value="${method.label} · ${if(method==RootMethod.SURFACE) "system UID 1000" else "root UID 0"} · ${bitmap.width}×${bitmap.height} · ${SystemClock.elapsedRealtime()-started} ms"
            ownedBitmap=null
            bitmap
        } catch(e: CancellationException) {throw e}
        catch(_: Exception) {failed()}
        finally {ownedBitmap?.recycle()}
    }

    /** Used only by the user's explicit retry button, never by the automatic loop. */
    fun retry() {retryAfter.clear();verified=false;status.value="按需验证";detail.value=""}

    private fun quote(value: String)="'"+value.replace("'","'\\''")+"'"

    private fun decodePng(bytes: ByteArray): Bitmap? {
        if(!validPng(bytes)) return null
        val bounds=BitmapFactory.Options().apply {inJustDecodeBounds=true}
        BitmapFactory.decodeByteArray(bytes,0,bytes.size,bounds)
        if(bounds.outWidth !in 1..8192 || bounds.outHeight !in 1..8192 ||
            bounds.outWidth.toLong()*bounds.outHeight>24_000_000) return null
        return BitmapFactory.decodeByteArray(bytes,0,bytes.size)
    }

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
