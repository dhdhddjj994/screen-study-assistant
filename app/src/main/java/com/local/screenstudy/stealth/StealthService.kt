package com.local.screenstudy.stealth

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.os.Build
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.util.Base64
import android.net.LocalServerSocket
import android.net.LocalSocket
import android.net.LocalSocketAddress
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.lang.reflect.Method
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.math.min

/**
 * Root-side stealth overlay service, executed with:
 *   su -c "CLASSPATH=<apk> /system/bin/app_process /system/bin
 *          com.local.screenstudy.stealth.StealthService serve <instance>"
 *
 * Running inside a root app_process lifts hidden-API restrictions, so the
 * answer layer can be created through the Java SurfaceControl APIs. The layer
 * is created with the eSkipScreenshot flag (0x40) and marked as a trusted
 * overlay on Android 12+, so standard screenshots and screen capture skip it.
 * It is never registered with WindowManager, so window-list APIs cannot see it.
 */
class StealthService {
    companion object {
        private const val SOCKET_NAME = "screenstudy.stealth"
        private const val PID_FILE = "/data/local/tmp/.ss_service.pid"
        private const val SKIP_SCREENSHOT = 0x40

        @JvmStatic
        fun main(args: Array<String>) {
            when (args.getOrNull(0)) {
                "serve" -> serve(args.getOrNull(1) ?: UUID.randomUUID().toString())
                "inspect" -> inspect()
                "stop" -> stopExisting()
                else -> println("USAGE: serve <instance> | inspect | stop")
            }
        }

        /** App-side helper: runs the self-check as root and returns readable lines. */
        fun check(context: Context): String {
            val output = try {
                val apk = context.applicationInfo.sourceDir
                val cmd = "CLASSPATH=${quote(apk)} /system/bin/app_process /system/bin " +
                    "com.local.screenstudy.stealth.StealthService inspect"
                val process = ProcessBuilder("su", "-c", cmd).redirectErrorStream(true).start()
                val text = process.inputStream.bufferedReader().readText()
                if (!process.waitFor(30, TimeUnit.SECONDS)) return "自检超时，请检查 Root 授权"
                text
            } catch (t: Throwable) {
                return "自检失败：${t.message ?: t.javaClass.simpleName}"
            }
            val labels = mapOf(
                "ROOT_OK" to "Root：已就绪",
                "ROOT_FAIL" to "Root：未获得",
                "SURFACECONTROL_OK" to "SurfaceControl 接口：可用",
                "SURFACECONTROL_FAIL" to "SurfaceControl 接口：不可用",
                "DISPLAY_OK" to "屏幕信息：可读取",
                "TEST_LAYER_OK" to "防截屏图层：创建成功",
                "TEST_LAYER_FAIL" to "防截屏图层：创建失败",
                "TRUSTED_OK" to "录屏排除（trusted overlay）：可用",
                "TRUSTED_SKIP" to "录屏排除：需要 Android 12+",
                "SDK_LOW" to "系统版本：需要 Android 12+",
                "SDK" to "系统 SDK",
                "DONE" to "自检完成",
            )
            return output.lineSequence()
                .filter { it.startsWith("CHECK ") }
                .mapNotNull { line ->
                    val raw = line.removePrefix("CHECK ")
                    val key = raw.substringBefore(" ")
                    val label = labels[key] ?: key
                    val extra = raw.substringAfter(" ", "").takeIf { it != raw }
                    if (extra.isNullOrBlank()) label else "$label（$extra）"
                }
                .joinToString("\n")
                .ifBlank { "自检未返回结果" }
        }

        private fun quote(value: String) = "'" + value.replace("'", "'\\''") + "'"

        private data class DisplayInfo(val w: Int, val h: Int, val stack: Int, val state: Int)

        private class Renderer {
            var layer: Any? = null
            var surface: android.view.Surface? = null
            private var lastW = -1
            private var lastH = -1
            private var lastStack = -1

            @Volatile var hidden = false
            @Volatile var phase = "IDLE"
            @Volatile var message = ""
            @Volatile var answer = ""
            @Volatile var copy = ""

            fun destroy() {
                val old = layer
                val s = surface
                layer = null
                surface = null
                if (old != null) {
                    try {
                        val scClass = Class.forName("android.view.SurfaceControl")
                        val txClass = Class.forName("android.view.SurfaceControl\$Transaction")
                        val tx = txClass.getConstructor().newInstance()
                        call(tx, "remove", arrayOf(scClass), old)
                        call(tx, "apply", emptyArray())
                        call(tx, "close", emptyArray())
                    } catch (_: Throwable) { }
                }
                try { s?.release() } catch (_: Throwable) { }
            }

            fun redraw() {
                synchronized(this) {
                    try {
                        val d = displayInfo()
                        if (surface == null || d.w != lastW || d.h != lastH || d.stack != lastStack) {
                            destroy()
                            create(d)
                            lastW = d.w; lastH = d.h; lastStack = d.stack
                        }
                        val s = surface ?: return
                        val canvas = s.lockHardwareCanvas()
                        try {
                            canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
                            if (!hidden) {
                                if (phase == "IDLE") drawHint(canvas, d)
                                else drawPanel(canvas, d)
                            }
                        } finally {
                            s.unlockCanvasAndPost(canvas)
                        }
                    } catch (t: Throwable) {
                        println("DRAW_ERR ${t.javaClass.simpleName}: ${t.message}")
                    }
                }
            }

            private fun create(d: DisplayInfo) {
                val scClass = Class.forName("android.view.SurfaceControl")
                val builderClass = Class.forName("android.view.SurfaceControl\$Builder")
                val builder = builderClass.getConstructor().newInstance()
                call(builder, "setName", arrayOf(String::class.java), "ss.answer")
                call(builder, "setBufferSize",
                    arrayOf<Class<*>>(Int::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!), d.w, d.h)
                call(builder, "setFormat", arrayOf<Class<*>>(Int::class.javaPrimitiveType!!), PixelFormat.TRANSLUCENT)
                // Skip screenshots from the very first frame. Trusted overlay below
                // additionally excludes the layer from screen capture on Android 12+.
                call(builder, "setFlags", arrayOf<Class<*>>(Int::class.javaPrimitiveType!!), SKIP_SCREENSHOT)
                val newLayer = call(builder, "build", emptyArray())
                layer = newLayer
                val surfaceCtor = android.view.Surface::class.java.getConstructor(scClass)
                surface = surfaceCtor.newInstance(newLayer) as android.view.Surface
                val txClass = Class.forName("android.view.SurfaceControl\$Transaction")
                val tx = txClass.getConstructor().newInstance()
                call(tx, "setLayerStack",
                    arrayOf<Class<*>>(scClass, Int::class.javaPrimitiveType!!), newLayer, d.stack)
                call(tx, "setLayer",
                    arrayOf<Class<*>>(scClass, Int::class.javaPrimitiveType!!), newLayer, 2_000_000)
                if (Build.VERSION.SDK_INT >= 31) {
                    call(tx, "setTrustedOverlay",
                    arrayOf<Class<*>>(scClass, Boolean::class.javaPrimitiveType!!), newLayer, true)
                }
                call(tx, "setPosition",
                    arrayOf<Class<*>>(scClass, Float::class.javaPrimitiveType!!, Float::class.javaPrimitiveType!!),
                    newLayer, 0f, 0f)
                call(tx, "show", arrayOf<Class<*>>(scClass), newLayer)
                call(tx, "apply", emptyArray())
                call(tx, "close", emptyArray())
            }

            private fun drawHint(canvas: Canvas, d: DisplayInfo) {
                val dp = min(d.w, d.h) / 1200f
                val text = "音量+ 截屏 · 音量- 发送"
                val paint = textPaint(12 * dp, Color.WHITE)
                val textW = paint.measureText(text)
                val pillW = textW + 30 * dp
                val pillH = 30 * dp
                val left = (d.w - pillW) / 2f
                val top = d.h - pillH - 30 * dp
                val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.rgb(30, 32, 40); alpha = 220
                }
                canvas.drawRoundRect(left, top, left + pillW, top + pillH, pillH / 2, pillH / 2, bg)
                canvas.drawText(text, left + 15 * dp, top + pillH * 0.68f, paint)
            }

            private fun drawPanel(canvas: Canvas, d: DisplayInfo) {
                val dp = min(d.w, d.h) / 1200f
                val padX = 18 * dp
                val padY = 14 * dp
                val width = min(d.w - 24 * dp, 460 * dp)
                val innerW = (width - padX * 2).toInt()
                val busy = phase in setOf("CAPTURING", "PREPARING", "REQUESTING")
                val statusText = when {
                    busy && message.isBlank() -> "思考中…"
                    else -> message.ifBlank { phase }
                }
                val titlePaint = textPaint(11 * dp, Color.rgb(183, 177, 167))
                val statusPaint = textPaint(12 * dp, Color.rgb(255, 181, 107))
                val answerPaint = textPaint(15 * dp, Color.rgb(241, 237, 230))
                val copyPaint = textPaint(11 * dp, Color.rgb(183, 177, 167))
                val titleH = lineHeight(titlePaint)
                val statusH = lineHeight(statusPaint)
                var answerLayout: StaticLayout? = null
                var answerH = 0f
                if (answer.isNotBlank()) {
                    answerLayout = StaticLayout.Builder
                        .obtain(answer, 0, answer.length, answerPaint, innerW)
                        .setIncludePad(false)
                        .setLineSpacing(3 * dp, 1f)
                        .setMaxLines(30)
                        .setEllipsize(TextUtils.TruncateAt.END)
                        .build()
                    answerH = answerLayout.height.toFloat()
                }
                val copyH = if (copy.isBlank()) 0f else lineHeight(copyPaint) + 3 * dp
                val panelH = min(
                    padY * 2 + titleH + 4 * dp + statusH + 4 * dp +
                        (if (answerH > 0) answerH + 6 * dp else 0f) + copyH,
                    d.h * 0.6f
                )
                val left = (d.w - width) / 2f
                val top = d.h - panelH - 20 * dp
                val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.rgb(30, 32, 40); alpha = 245
                }
                canvas.drawRoundRect(left, top, left + width, top + panelH, 18 * dp, 18 * dp, bg)
                var y = top + padY + titleH
                canvas.drawText("屏幕助手 · 无痕", left + padX, y, titlePaint)
                y += 4 * dp + statusH
                canvas.drawText(statusText, left + padX, y, statusPaint)
                y += 4 * dp
                answerLayout?.let { layout ->
                    canvas.save()
                    try {
                        canvas.clipRect(left, top, left + width, top + panelH)
                        canvas.translate(left + padX, y)
                        layout.draw(canvas)
                    } finally {
                        canvas.restore()
                    }
                    y += answerH + 6 * dp
                }
                if (copy.isNotBlank()) {
                    y += copyH
                    canvas.drawText(copy, left + padX, y, copyPaint)
                }
            }

            private fun textPaint(size: Float, color: Int) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize = size
                this.color = color
            }

            private fun lineHeight(paint: Paint): Float {
                val metrics = paint.fontMetrics
                return metrics.descent - metrics.ascent
            }
        }

        private val renderer = Renderer()

        private fun call(target: Any, name: String, types: Array<Class<*>>, vararg args: Any?): Any? {
            val method: Method = target.javaClass.getMethod(name, *types)
            method.isAccessible = true
            return method.invoke(target, *args)
        }

        private fun displayInfo(): DisplayInfo {
            val sm = Class.forName("android.os.ServiceManager")
            val binder = sm.getMethod("getService", String::class.java).invoke(null, "display") as IBinder
            val stub = Class.forName("android.hardware.display.IDisplayManager\$Stub")
            val dm = stub.getMethod("asInterface", IBinder::class.java).invoke(null, binder)
                ?: throw IllegalStateException("Display manager unavailable")
            val info = dm.javaClass.getMethod("getDisplayInfo", Int::class.javaPrimitiveType!!).invoke(dm, 0)
                ?: throw IllegalStateException("Display unavailable")
            val c = info.javaClass
            return DisplayInfo(
                w = c.getField("logicalWidth").getInt(info),
                h = c.getField("logicalHeight").getInt(info),
                stack = c.getField("layerStack").getInt(info),
                state = c.getField("state").getInt(info),
            )
        }

        private fun serve(instance: String) {
            try { Looper.prepareMainLooper() } catch (_: Throwable) { }
            try {
                Class.forName("android.app.ActivityThread").getMethod("systemMain").invoke(null)
                android.graphics.Typeface::class.java.getMethod("loadPreinstalledSystemFontMap").invoke(null)
            } catch (t: Throwable) {
                println("WARN text setup failed: ${t.javaClass.simpleName}")
            }
            runCatching { File(PID_FILE).writeText(Process.myPid().toString()) }
            println("READY root=${Process.myUid()} instance=$instance")
            Runtime.getRuntime().addShutdownHook(Thread { renderer.destroy() })
            val server = LocalServerSocket(SOCKET_NAME)
            while (true) {
                val client = server.accept()
                Thread({ handleClient(client, instance) }, "ss-client").start()
            }
        }

        private fun handleClient(client: LocalSocket, instance: String) {
            var authed = false
            try {
                client.use {
                    val reader = BufferedReader(InputStreamReader(it.inputStream))
                    val writer = BufferedWriter(OutputStreamWriter(it.outputStream))
                    while (true) {
                        val line = reader.readLine() ?: break
                        val command = line.substringBefore(" ")
                        val rest = line.substringAfter(" ", "")
                        when (command) {
                            "AUTH" -> {
                                authed = rest == instance
                                if (authed) { writer.write("READY\n"); writer.flush() }
                                else { writer.write("ERR auth\n"); writer.flush(); break }
                            }
                            "QUIT" -> {
                                writer.write("BYE\n"); writer.flush()
                                renderer.destroy()
                                runCatching { File(PID_FILE).delete() }
                                System.exit(0)
                                return
                            }
                            else -> if (authed) {
                                when (command) {
                                    "PHASE" -> { renderer.phase = rest; renderer.redraw() }
                                    "MSG" -> { renderer.message = decode(rest); renderer.redraw() }
                                    "ANSWER" -> { renderer.answer = decode(rest); renderer.copy = ""; renderer.redraw() }
                                    "COPY" -> { renderer.copy = decode(rest); renderer.redraw() }
                                    "CLEAR" -> {
                                        renderer.answer = ""; renderer.copy = ""
                                        renderer.message = ""; renderer.phase = "IDLE"; renderer.redraw()
                                    }
                                    "SHOW" -> { renderer.hidden = false; renderer.redraw() }
                                    "HIDE" -> { renderer.hidden = true; renderer.redraw() }
                                    "TOGGLE" -> { renderer.hidden = !renderer.hidden; renderer.redraw() }
                                    "HEALTH" -> { writer.write("HEALTH_OK $instance\n"); writer.flush() }
                                    else -> { writer.write("ERR unknown\n"); writer.flush() }
                                }
                            }
                        }
                    }
                }
            } catch (_: Throwable) { }
        }

        private fun decode(value: String): String = runCatching {
            String(Base64.decode(value, Base64.NO_WRAP), Charsets.UTF_8)
        }.getOrDefault("")

        private fun inspect() {
            try { Looper.prepareMainLooper() } catch (_: Throwable) { }
            println("CHECK SDK ${Build.VERSION.SDK_INT}")
            println(if (Process.myUid() == 0) "CHECK ROOT_OK" else "CHECK ROOT_FAIL uid=${Process.myUid()}")
            if (Build.VERSION.SDK_INT < 31) println("CHECK SDK_LOW")
            try {
                Class.forName("android.view.SurfaceControl")
                Class.forName("android.view.SurfaceControl\$Builder")
                Class.forName("android.view.SurfaceControl\$Transaction")
                println("CHECK SURFACECONTROL_OK")
            } catch (t: Throwable) {
                println("CHECK SURFACECONTROL_FAIL ${t.javaClass.simpleName}: ${t.message}")
            }
            try {
                val d = displayInfo()
                println("CHECK DISPLAY_OK ${d.w}x${d.h} stack=${d.stack}")
                val scClass = Class.forName("android.view.SurfaceControl")
                val builder = Class.forName("android.view.SurfaceControl\$Builder")
                    .getConstructor().newInstance()
                call(builder, "setName", arrayOf(String::class.java), "ss.selfcheck")
                call(builder, "setBufferSize",
                    arrayOf<Class<*>>(Int::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!), 1, 1)
                call(builder, "setFormat", arrayOf<Class<*>>(Int::class.javaPrimitiveType!!), PixelFormat.TRANSLUCENT)
                call(builder, "setFlags", arrayOf<Class<*>>(Int::class.javaPrimitiveType!!), SKIP_SCREENSHOT)
                val testLayer = call(builder, "build", emptyArray())
                val tx = Class.forName("android.view.SurfaceControl\$Transaction").getConstructor().newInstance()
                call(tx, "setLayerStack",
                    arrayOf<Class<*>>(scClass, Int::class.javaPrimitiveType!!), testLayer, d.stack)
                call(tx, "setLayer",
                    arrayOf<Class<*>>(scClass, Int::class.javaPrimitiveType!!), testLayer, 2_000_000)
                if (Build.VERSION.SDK_INT >= 31) {
                    call(tx, "setTrustedOverlay",
                        arrayOf<Class<*>>(scClass, Boolean::class.javaPrimitiveType!!), testLayer, true)
                }
                call(tx, "show", arrayOf<Class<*>>(scClass), testLayer)
                call(tx, "apply", emptyArray())
                println("CHECK TEST_LAYER_OK")
                println(if (Build.VERSION.SDK_INT >= 31) "CHECK TRUSTED_OK" else "CHECK TRUSTED_SKIP")
                call(tx, "remove", arrayOf<Class<*>>(scClass), testLayer)
                call(tx, "apply", emptyArray())
                call(tx, "close", emptyArray())
            } catch (t: Throwable) {
                println("CHECK TEST_LAYER_FAIL ${t.javaClass.simpleName}: ${t.message}")
            }
            println("CHECK DONE")
        }

        private fun stopExisting() {
            var stopped = false
            try {
                val socket = LocalSocket()
                socket.connect(LocalSocketAddress(SOCKET_NAME, LocalSocketAddress.Namespace.ABSTRACT))
                socket.soTimeout = 2000
                socket.outputStream.write("QUIT\n".toByteArray())
                socket.inputStream.read()
                socket.close()
                stopped = true
            } catch (_: Throwable) { }
            if (!stopped) {
                runCatching {
                    val pid = File(PID_FILE).readText().trim().toIntOrNull()
                    if (pid != null && pid > 1) Runtime.getRuntime().exec(arrayOf("kill", pid.toString()))
                    File(PID_FILE).delete()
                }
            }
            println("STOPPED")
        }
    }
}

