package com.local.screenstudy.stealth

import android.content.Context
import android.util.Base64
import android.util.Log
import com.local.screenstudy.Phase
import com.local.screenstudy.SessionState
import com.local.screenstudy.StudyException
import com.local.screenstudy.displayBounds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.PrintWriter
import java.net.InetSocketAddress
import java.net.Socket
import java.security.SecureRandom

/**
 * Owns the native stealth overlay daemon and the localhost channel to it.
 *
 * Lifecycle: start() extracts the packaged binary, launches it as root with a
 * random localhost port + auth token, then connects. The daemon renders the
 * overlay; this class only forwards state and receives button/tap events.
 */
class StealthBridge(private val context: Context) {
    companion object {
        private const val TAG = "StealthBridge"
        private fun randomHex(chars: Int): String {
            val bytes = ByteArray((chars + 1) / 2)
            SecureRandom().nextBytes(bytes)
            return bytes.joinToString("") { "%02x".format(it) }.take(chars)
        }
    }

    /** Called on the main thread. Events: READY, ORB_TAP, BTN capture|send|copy|close, PANEL_CLOSED, DISCONNECTED. */
    var onEvent: ((String) -> Unit)? = null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var socket: Socket? = null
    private var reader: BufferedReader? = null
    private var writer: PrintWriter? = null
    private var daemonProcess: Process? = null
    private var remotePath: String? = null
    private var readJob: Job? = null
    @Volatile private var stopped = false

    private val token = randomHex(16)
    private val port = 20000 + SecureRandom().nextInt(20000)

    val active: Boolean get() = socket?.isConnected == true && !stopped

    fun start(onResult: (Boolean, String) -> Unit) {
        if (active) {
            onResult(true, "")
            return
        }
        stopped = false
        scope.launch {
            try {
                val bytes = context.assets.open("native/stealth_daemon").use { it.readBytes() }
                if (bytes.size < 64 * 1024) throw StudyException("无痕组件未打包，请先运行 stealth/build.ps1 再构建 APK")
                val bounds = context.getSystemService(android.view.WindowManager::class.java).displayBounds()
                val path = "/data/local/tmp/.ss_" + randomHex(8)
                remotePath = path
                writeFileAsRoot(path, bytes)
                runRoot("chmod 700 $path")
                val cmd = "exec $path --port $port --token $token --w ${bounds.width()} --h ${bounds.height()} " +
                    "--density ${context.resources.displayMetrics.densityDpi}"
                val process = ProcessBuilder("su", "-c", cmd).redirectErrorStream(true).start()
                daemonProcess = process
                launch { drainLog(process) }

                val sock = connectWithRetry(attempts = 80, delayMs = 100)
                val out = PrintWriter(sock.getOutputStream(), true)
                writer = out
                socket = sock
                out.println("AUTH $token")
                out.println("SIZE ${bounds.width()} ${bounds.height()} ${context.resources.displayMetrics.densityDpi}")
                reader = BufferedReader(InputStreamReader(sock.getInputStream()))
                sock.soTimeout = 5000
                if (reader?.readLine() != "READY") throw StudyException("无痕组件未能确认启动")
                sock.soTimeout = 0
                withContext(Dispatchers.Main.immediate) { if (!stopped) onResult(true, "") }
                readJob = launch { readLoop(sock) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "stealth daemon failed", e)
                stop()
                withContext(Dispatchers.Main.immediate) {
                    onResult(false, (e as? StudyException)?.userMessage ?: "无痕组件启动失败，请确认已授予 Root")
                }
            }
        }
    }

    fun stop() {
        if (stopped) return
        stopped = true
        runCatching { send("QUIT") }
        readJob?.cancel()
        runCatching { socket?.close() }
        runCatching { daemonProcess?.destroy() }
        remotePath?.let { path ->
            runCatching {
                runRoot("kill \$(cat $path.pid 2>/dev/null) 2>/dev/null; rm -f $path $path.pid")
            }
        }
        socket = null
        reader = null
        writer = null
        daemonProcess = null
    }

    fun send(line: String) {
        synchronized(this) { runCatching { writer?.println(line) } }
    }

    private fun sendB64(command: String, text: String) {
        val encoded = Base64.encodeToString(text.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        send("$command $encoded")
    }

    private var lastPhase: Phase? = null
    private var lastMessage: String? = null
    private var lastAnswer: String? = null
    private var lastCopy: String? = null

    fun pushState(state: SessionState) {
        if (!active) return
        if (lastAnswer?.isNotEmpty() == true && state.answer.isEmpty()) {
            send("CLEAR")
            lastCopy = null
        }
        if (state.phase != lastPhase) {
            lastPhase = state.phase
            send("PHASE ${state.phase.name}")
        }
        if (state.message != lastMessage) {
            lastMessage = state.message
            sendB64("MSG", state.message)
        }
        if (state.answer != lastAnswer) {
            lastAnswer = state.answer
            if (state.answer.isNotEmpty()) sendB64("ANSWER", state.answer)
        }
        if (state.copyMessage != lastCopy) {
            lastCopy = state.copyMessage
            if (state.copyMessage.isNotEmpty()) sendB64("COPY", state.copyMessage)
        }
    }

    private suspend fun readLoop(sock: Socket) {
        try {
            while (!stopped) {
                val line = reader?.readLine() ?: break
                if (!stopped) withContext(Dispatchers.Main.immediate) { onEvent?.invoke(line) }
            }
        } catch (_: Exception) {
            // connection dropped
        }
        if (!stopped) withContext(Dispatchers.Main.immediate) { onEvent?.invoke("DISCONNECTED") }
    }

    private suspend fun drainLog(process: Process) {
        try {
            process.inputStream.bufferedReader().forEachLine { line ->
                Log.i(TAG, "[daemon] $line")
            }
        } catch (_: Exception) {
            // ignore
        }
    }

    private suspend fun connectWithRetry(attempts: Int, delayMs: Long): Socket {
        var lastError: Exception? = null
        repeat(attempts) { i ->
            if (i > 0) kotlinx.coroutines.delay(delayMs)
            try {
                val sock = Socket()
                sock.tcpNoDelay = true
                sock.connect(InetSocketAddress("127.0.0.1", port), 800)
                return sock
            } catch (e: Exception) {
                lastError = e
                if (daemonProcess?.isAlive == false) throw StudyException("无痕守护进程已退出，请检查 Root 授权")
            }
        }
        lastError?.let { Log.w(TAG, "connect failed", it) }
        throw StudyException("无法连接无痕守护进程")
    }

    private fun writeFileAsRoot(path: String, bytes: ByteArray) {
        val process = ProcessBuilder("su", "-c", "umask 077 && cat > $path").start()
        process.outputStream.use { it.write(bytes); it.flush() }
        if (process.waitFor() != 0) throw StudyException("无法写入无痕组件文件，请检查 Root 授权")
    }

    private fun runRoot(command: String) {
        val process = ProcessBuilder("su", "-c", command).redirectErrorStream(true).start()
        process.inputStream.use { it.readBytes() }
        if (process.waitFor() != 0) throw StudyException("Root 命令执行失败")
    }
}
