package com.local.screenstudy.capture

import com.local.screenstudy.displayBounds

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.WindowManager
import androidx.core.app.ServiceCompat
import com.local.screenstudy.StudyApplication
import com.local.screenstudy.StudyException
import com.local.screenstudy.overlay.ServiceNotifications
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class ProjectionForegroundService : Service() {
    companion object { @Volatile var current: ProjectionForegroundService? = null; private set }
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private val handler = Handler(Looper.getMainLooper())
    private val graph get() = (application as StudyApplication).graph
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if(intent?.action == "STOP") { stopSelf(); return START_NOT_STICKY }
        if(projection != null) return START_NOT_STICKY
        try {
            ServiceCompat.startForeground(this, 102, ServiceNotifications.projection(this), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
            val data = if(Build.VERSION.SDK_INT >= 33) intent?.getParcelableExtra("result_data", Intent::class.java)
                else @Suppress("DEPRECATION") (intent?.getParcelableExtra("result_data") as? Intent)
            if(data == null) { stopSelf(); return START_NOT_STICKY }
            projection = getSystemService(MediaProjectionManager::class.java).getMediaProjection(intent?.getIntExtra("result_code", 0) ?: 0, data)
            projection!!.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() { graph.projectionActive.value = false; stopSelf() }
                override fun onCapturedContentResize(width: Int, height: Int) { resize(width,height) }
            },handler)
            val bounds = getSystemService(WindowManager::class.java).displayBounds(maximum = true)
            reader = newReader(bounds.width(),bounds.height())
            display = projection!!.createVirtualDisplay("StudyCapture", bounds.width(),bounds.height(),resources.configuration.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,reader!!.surface,null,handler)
            current = this; graph.projectionActive.value = true
            graph.report("屏幕共享已就绪，返回题目后点击悬浮球")
        } catch (_: Exception) { graph.report("屏幕共享启动失败，请重新授权"); stopSelf() }
        return START_NOT_STICKY
    }
    private fun newReader(width: Int, height: Int): ImageReader = ImageReader.newInstance(width.coerceAtLeast(1),height.coerceAtLeast(1), PixelFormat.RGBA_8888,3)
    private fun resize(width: Int, height: Int) {
        if(width <= 0 || height <= 0 || display == null) return
        if(reader?.width == width && reader?.height == height) return
        val previous = reader
        reader = newReader(width,height)
        display?.resize(width,height,resources.configuration.densityDpi)
        display?.surface = reader!!.surface
        previous?.close()
    }
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        if(Build.VERSION.SDK_INT < 34) {
            val bounds=getSystemService(WindowManager::class.java).displayBounds(maximum = true)
            resize(bounds.width(),bounds.height())
        }
    }
    fun frameWatermark(): Long? = runCatching { reader?.acquireLatestImage()?.use { it.timestamp } }.getOrNull()
    suspend fun capture(afterTimestamp: Long?): Bitmap = suspendCancellableCoroutine { cont ->
        val activeReader=reader
        if(activeReader == null || projection == null) { cont.resumeWithException(StudyException("屏幕共享已结束，请重新授权")); return@suspendCancellableCoroutine }
        cont.invokeOnCancellation { handler.post { runCatching { activeReader.setOnImageAvailableListener(null,null) } } }
        fun consume(source: ImageReader) {
            val frame=runCatching { source.acquireLatestImage() }.getOrNull() ?: return
            frame.use { image ->
                if(!cont.isActive) return@use
                // Image timestamps belong to their producer's clock. Compare frames
                // from this reader, never compare with elapsedRealtime (includes sleep).
                if(afterTimestamp != null && image.timestamp > 0 && image.timestamp <= afterTimestamp) return@use
                try {
                    val plane=image.planes[0]
                    val rowPadding=plane.rowStride-plane.pixelStride*image.width
                    val padded=Bitmap.createBitmap(image.width+rowPadding/plane.pixelStride,image.height, Bitmap.Config.ARGB_8888)
                    padded.copyPixelsFromBuffer(plane.buffer)
                    val bitmap=Bitmap.createBitmap(padded,0,0,image.width,image.height)
                    if(bitmap !== padded) padded.recycle()
                    source.setOnImageAvailableListener(null,null)
                    cont.resume(bitmap) { _, value, _ -> value.recycle() }
                } catch (_: Exception) {
                    source.setOnImageAvailableListener(null,null)
                    if(cont.isActive) cont.resumeWithException(StudyException("截图暂不可用，请重试"))
                }
            }
        }
        activeReader.setOnImageAvailableListener({ consume(it) },handler)
        // The frame produced by hiding the overlay may already be queued. Keeping
        // that fresh frame also allows capture when the underlying page is static.
        consume(activeReader)
    }
    override fun onDestroy() {
        if(current === this) current = null
        graph.projectionActive.value=false
        display?.release(); display=null
        reader?.close(); reader=null
        projection?.stop(); projection=null
        super.onDestroy()
    }
}
