package com.local.screenstudy.stealth

import android.content.Context
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.util.Base64
import android.util.Log
import com.local.screenstudy.Phase
import com.local.screenstudy.SessionState
import com.local.screenstudy.StudyException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.security.SecureRandom
import java.util.ArrayDeque
import java.util.concurrent.TimeUnit

/**
 * Owns the root stealth service (StealthService, run through app_process) and
 * the abstract local-socket channel to it. The service renders the answer
 * layer; this class forwards session state and lifecycle commands.
 */
class StealthBridge(private val context: Context) {
    companion object {
        private const val TAG = "StealthBridge"
        private const val SOCKET_NAME = "screenstudy.stealth"

        private fun randomHex(chars: Int): String {
            val bytes = ByteArray((chars + 1) / 2)
            SecureRandom().nextBytes(bytes)
            return bytes.joinToString("") { "%02x".format(it) }.take(chars)
        }

        private fun quote(value: String) = "'" + value.replace("'", "'\\''") + "'"
    }

    var onEvent: ((String) -> Unit)? = null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var socket: LocalSocket? = null
    private var reader: BufferedReader? = null
    private var writer: BufferedWriter? = null
    private var serviceProcess: Process? = null
    private var readJob: Job? = null
    @Volatile private var stopped = false
    private val logLock = Any()
    private val logBuffer = ArrayDeque<String>()
    private val instance = randomHex(16)

    val active: Boolean get() = socket?.isConnected == true && !stopped

    fun start(onResult: (Boolean, String) -> Unit) {
        if (active) {
            onResult(true, "")
            return
        }
        stopped = false
        scope.launch {
            try {
                val apk = context.applicationInfo.sourceDir
                val cmd = "CLASSPATH=${quote(apk)} /system/bin/app_process /system/bin " +
                    "--nice-name=screenstudy-stealth " +
                    "com.local.screenstudy.stealth.StealthService serve $instance"
                val process = ProcessBuilder("su", "-c", cmd).redirectErrorStream(true).start()
                serviceProcess = process
                launch { drainLog(process) }

                val sock = connectWithRetry(attempts = 100, delayMs = 100)
                socket = sock
                writer = BufferedWriter(OutputStreamWriter(sock.outputStream))
                writer?.write("AUTH $instance\n")
                writer?.flush()
                reader = BufferedReader(InputStreamReader(sock.inputStream))
                sock.soTimeout = 5000
                val firstLine = reader?.readLine()
                if (firstLine != "READY") {
                    throw StudyException(
                        "无痕组件未能确认启动" +
                            if (firstLine.isNullOrBlank()) "" else "：$firstLine"
                    )
                }
                sock.soTimeout = 0
                withContext(Dispatchers.Main.immediate) { if (!stopped) onResult(true, "") }
                readJob = launch { readLoop(sock) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "stealth service failed", e)
                val tail = logTail()
                val base = (e as? StudyException)?.userMessage ?: "无痕组件启动失败，请确认已授予 Root"
                stop()
                withContext(Dispatchers.Main.immediate) {
                    onResult(false, if (tail.isBlank()) base else "$base\n组件输出：$tail")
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
        runCatching { serviceProcess?.destroy() }
        runCatching {
            ProcessBuilder(
                "su", "-c",
                "kill \$(cat /data/local/tmp/.ss_service.pid 2>/dev/null) 2>/dev/null; " +
                    "rm -f /data/local/tmp/.ss_service.pid"
            ).start().waitFor(2, TimeUnit.SECONDS)
        }
        socket = null
        reader = null
        writer = null
        serviceProcess = null
    }

    fun send(line: String) {
        synchronized(this) {
            runCatching {
                writer?.write(line + "\n")
                writer?.flush()
            }
        }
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

    private suspend fun readLoop(sock: LocalSocket) {
        try {
            while (!stopped) {
                val line = reader?.readLine() ?: break
                if (!stopped && line != "READY") {
                    withContext(Dispatchers.Main.immediate) { onEvent?.invoke(line) }
                }
            }
        } catch (_: Exception) {
            // connection dropped
        }
        if (!stopped) withContext(Dispatchers.Main.immediate) { onEvent?.invoke("DISCONNECTED") }
    }

    private suspend fun drainLog(process: Process) {
        try {
            process.inputStream.bufferedReader().forEachLine { line ->
                synchronized(logLock) {
                    logBuffer.addLast(line)
                    while (logBuffer.size > 60) logBuffer.removeFirst()
                }
                Log.i(TAG, "[service] $line")
            }
        } catch (_: Exception) {
            // ignore
        }
    }

    private fun logTail(): String =
        synchronized(logLock) { logBuffer.joinToString("\n").takeLast(2000) }

    private suspend fun connectWithRetry(attempts: Int, delayMs: Long): LocalSocket {
        var lastError: Exception? = null
        repeat(attempts) { i ->
            if (i > 0) delay(delayMs)
            try {
                val sock = LocalSocket()
                sock.connect(LocalSocketAddress(SOCKET_NAME, LocalSocketAddress.Namespace.ABSTRACT))
                return sock
            } catch (e: Exception) {
                lastError = e
                if (serviceProcess?.isAlive == false) {
                    val tail = logTail()
                    throw StudyException(
                        "无痕守护进程已退出，请检查 Root 授权" +
                            if (tail.isBlank()) "" else "\n组件输出：${tail.takeLast(1200)}"
                    )
                }
            }
        }
        lastError?.let { Log.w(TAG, "socket connect failed", it) }
        val tail = logTail()
        throw StudyException(
            "无法连接无痕组件" + if (tail.isBlank()) "" else "\n组件输出：${tail.takeLast(1200)}"
        )
    }
}
