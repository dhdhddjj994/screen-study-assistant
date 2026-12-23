package com.local.screenstudy

import android.app.KeyguardManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import com.local.screenstudy.agent.AgentClient
import com.local.screenstudy.agent.ApiProtocol
import com.local.screenstudy.agent.ApiException
import com.local.screenstudy.capture.CaptureResult
import com.local.screenstudy.capture.CaptureRouter
import com.local.screenstudy.capture.ContentPreparer
import com.local.screenstudy.capture.ProjectionForegroundService
import com.local.screenstudy.capture.RecognizedText
import com.local.screenstudy.capture.ScreenTextRecognizer
import com.local.screenstudy.overlay.OverlayController
import com.local.screenstudy.storage.CredentialStore
import com.local.screenstudy.storage.SettingsStore
import com.local.screenstudy.stealth.StealthBridge
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.coroutines.coroutineContext

class StudyGraph(private val context: Context) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val settings = SettingsStore(context,scope)
    val credentials = CredentialStore(context)
    val agent = AgentClient()
    val state = MutableStateFlow(SessionState())
    val projectionActive = MutableStateFlow(false)
    var overlay: OverlayController? = null
    var stealthBridge: StealthBridge? = null
    private var stealthBitmap: Bitmap? = null
    private var stealthObserver: Job? = null
    private val gate = RequestGate()
    private var task: Job? = null
    fun report(message: String) { state.update { it.copy(message=message) } }
    fun setStatus(status: AssistantStatus, message: String) {
        state.update { it.copy(status=status, paused=false, message=message) }
    }
    fun cancel(message: String="已取消") {
        gate.invalidate(); task?.cancel(); task=null
        recycleStealthBitmap()
        overlay?.cancelSelection()
        state.update { it.copy(phase=Phase.IDLE,message=message,answer="",copyMessage="") }
        overlay?.restoreAfterCapture()
    }
    fun togglePause() {
        val pause=!state.value.paused
        cancel(if(pause) "已暂停" else "准备就绪")
        if(pause) context.stopService(Intent(context,ProjectionForegroundService::class.java))
        state.update { it.copy(paused=pause) }
    }

    fun startStealth(onFailure: (String) -> Unit) {
        if (stealthBridge != null) return
        val bridge = StealthBridge(context)
        stealthBridge = bridge
        bridge.onEvent = { line ->
            if (stealthBridge === bridge) {
                if (line == "DISCONNECTED") onFailure("无痕组件连接中断，请重新启动助手")
                else handleStealthLine(line)
            }
        }
        bridge.start { ok, message ->
            // Ignore a late callback after a stop or a mode change.
            if (stealthBridge !== bridge) return@start
            if (!ok) {
                onFailure(message)
                return@start
            }
            setStatus(AssistantStatus.NATIVE, "无痕助手已连接，点击悬浮球开始")
            stealthObserver = scope.launch(Dispatchers.IO) { state.collect { bridge.pushState(it) } }
        }
    }

    fun stopStealth() {
        stealthObserver?.cancel()
        stealthObserver = null
        val bridge = stealthBridge
        stealthBridge = null
        bridge?.onEvent = null
        bridge?.stop()
        recycleStealthBitmap()
    }

    private fun recycleStealthBitmap() {
        stealthBitmap?.let { if (!it.isRecycled) it.recycle() }
        stealthBitmap = null
    }

    private fun handleStealthLine(line: String) {
        when {
            line.startsWith("BTN ") -> when (line.substring(4)) {
                "capture" -> stealthCapture()
                "send" -> stealthSend()
                "copy" -> copyAnswer()
                "close" -> Unit
                else -> Unit
            }
            line == "ORB_TAP" -> Unit
            line == "PANEL_CLOSED" -> Unit
            else -> Unit
        }
    }

    /** Manual stealth step 1: capture the screen through the root-only channel. */
    fun stealthCapture() {
        if (state.value.busy || stealthBridge?.active != true) return
        recycleStealthBitmap()
        launchRequest { id, _ ->
            state.update { it.copy(phase = Phase.CAPTURING, message = "无痕截屏中", answer = "", copyMessage = "") }
            val result = CaptureRouter(context).capture(
                null,
                rootOnly = true,
                requireText = false,
                hideOverlay = {},
                restoreOverlay = {},
            )
            when (result) {
                is CaptureResult.Image -> {
                    if (gate.isCurrent(id)) {
                        stealthBitmap = result.bitmap
                        state.update { it.copy(phase = Phase.CAPTURED, message = "已截取，点击发送给 AI") }
                    } else result.bitmap.recycle()
                }
                is CaptureResult.Blocked -> throw StudyException(result.reason)
                else -> throw StudyException("无痕截屏未成功，请检查 Root 截图通道")
            }
        }
    }

    /** Manual stealth step 2: send the held screenshot to the configured AI. */
    fun stealthSend() {
        val bitmap = stealthBitmap ?: run {
            report("请先点击截屏")
            return
        }
        if (state.value.busy) return
        stealthBitmap = null
        launchRequest(onComplete = { bitmap.recycle() }) { id, config ->
            solveImage(id, config, bitmap, "无痕截屏")
        }
    }

    fun onOrbClick() {
        if(state.value.busy) {
            cancel("已取消当前扫描")
            return
        }
        state.update { it.copy(paused=false) }
        scan()
    }

    private fun validate(): AppSettings {
        if(!settings.loaded.value) throw StudyException("配置仍在加载，请稍后")
        val config=settings.settings.value
        if(config.consentOrigin != ApiProtocol.origin(config.baseUrl)) throw StudyException("请先在主界面确认屏幕内容发送说明")
        if(!credentials.hasKey(config.baseUrl)) throw StudyException("请先配置 API Key")
        if(config.model.isBlank()) throw StudyException("请先填写模型名称")
        if(state.value.paused) throw StudyException("已暂停，请先恢复")
        if(context.getSystemService(KeyguardManager::class.java).isKeyguardLocked) throw StudyException("请先解锁手机")
        return config
    }

    fun scan(crop: Boolean=false) {
        if(state.value.busy) { cancel(); return }
        launchRequest { id,config ->
            state.update { it.copy(phase=Phase.CAPTURING,message="正在读取屏幕") }
            val afterTimestamp=ProjectionForegroundService.current?.frameWatermark()
            val result=CaptureRouter(context).capture(afterTimestamp,requireText=!config.visionVerified && !crop,
                hideOverlay={overlay?.hideForCapture()},restoreOverlay={if(gate.isCurrent(id)) overlay?.restoreAfterCapture()})
            when(result) {
                is CaptureResult.Image -> {
                    var bitmap=result.bitmap
                    try {
                        if(crop) {
                            val selected=overlay?.selectRegion(bitmap) ?: throw StudyException("请先启用悬浮球再框选")
                            if(selected !== bitmap) { bitmap.recycle(); bitmap=selected }
                        }
                        solveImage(id,config,bitmap,result.channel,if(crop)null else result.recognized)
                    } finally { bitmap.recycle() }
                }
                is CaptureResult.Text -> {
                    if(crop) throw StudyException("当前只有文字通道，框选需要截图授权")
                    requestAnswer(id,config,result.text,null,result.channel)
                }
                is CaptureResult.Blocked -> throw StudyException(result.reason)
                CaptureResult.NeedsProjection -> {
                    if(gate.isCurrent(id)) state.update { it.copy(phase=Phase.NEEDS_PERMISSION,message="需要屏幕授权，或开启增强识别") }
                }
            }
        }
    }
    fun submitText(text: String) {
        if(state.value.busy) return
        launchRequest { id,config ->
            if(text.isBlank()) throw StudyException("请输入题目")
            if(text.length > 16000) throw StudyException("文字过长，请每次输入一页题目")
            requestAnswer(id,config,text,null,"手动输入")
        }
    }
    fun submitImage(bitmap: Bitmap) {
        if(state.value.busy) { bitmap.recycle(); return }
        launchRequest(onComplete = { if(!bitmap.isRecycled) bitmap.recycle() }) { id,config -> solveImage(id,config,bitmap,"导入图片") }
    }
    private fun launchRequest(onComplete: () -> Unit = {}, body: suspend (Long,AppSettings) -> Unit) {
        val id=gate.next()
        task=scope.launch {
            try {
                state.update { it.copy(phase=Phase.PREPARING,message="正在准备",answer="",copyMessage="",channel="") }
                val config=validate()
                withTimeout(90_000) { body(id,config) }
            } catch(_: TimeoutCancellationException) {
                if(gate.isCurrent(id)) state.update { it.copy(phase=Phase.FAILED,message="任务超时，请重新扫描") }
            } catch(e: CancellationException) { throw e }
            catch(e: Exception) {
                if(gate.isCurrent(id)) state.update { it.copy(phase=Phase.FAILED,message=(e as? StudyException)?.userMessage ?: "处理失败，请重试或手动输入",answer="",copyMessage="") }
            } finally {
                onComplete()
                if(gate.isCurrent(id)) overlay?.restoreAfterCapture()
            }
        }
    }
    private suspend fun solveImage(id: Long, config: AppSettings, bitmap: Bitmap, channel: String, recognized: RecognizedText?=null) {
        if(withContext(Dispatchers.Default) { ContentPreparer.looksBlank(bitmap) }) throw StudyException("画面为空或受保护，请框选或手动输入")
        state.update { it.copy(phase=Phase.PREPARING,message="正在准备图片",channel=channel) }
        if(config.visionVerified) {
            val image=ContentPreparer.imageData(bitmap)
            try {
                requestAnswer(id,config,"",image,channel)
                return
            } catch(e: ApiException) {
                if(e.statusCode !in setOf(400,422)) throw e
                state.update { it.copy(phase=Phase.PREPARING,message="图片请求不兼容，正在切换本地文字识别") }
            }
        }
        val text=recognized ?: ScreenTextRecognizer(context).read(bitmap)
            ?: throw StudyException("图片中没有读到文字，请重新框选或输入题目")
        requestAnswer(id,config,text.text,null,"$channel · ${text.method}")
    }
    private suspend fun requestAnswer(
        id: Long, config: AppSettings, text: String, image: String?, channel: String,
    ) {
        state.update { it.copy(phase=Phase.REQUESTING,message="正在生成答案",channel=channel) }
        val key=withContext(Dispatchers.IO) { credentials.read(config.baseUrl) }
        val answer=agent.askQuestion(config,key,text,image)
        if(!canPublish(id)) return
        val copyMessage=if(config.autoCopy) copyToClipboard(answer) else "可点按复制"
        state.update { it.copy(phase=Phase.COMPLETED,message="回答完成",answer=answer,copyMessage=copyMessage,channel=channel) }
    }
    private suspend fun canPublish(id: Long): Boolean {
        coroutineContext.ensureActive()
        if(!gate.isCurrent(id)) return false
        if(context.getSystemService(KeyguardManager::class.java).isKeyguardLocked) {
            cancel("手机已锁定，请解锁后重新扫描")
            return false
        }
        return true
    }
    fun copyAnswer() {
        val answer=state.value.answer
        if(answer.isBlank()) return
        state.update { it.copy(copyMessage=copyToClipboard(answer)) }
    }
    private fun copyToClipboard(answer: String): String = try {
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("答案",answer))
        "已复制"
    } catch(_: Exception) { "自动复制未成功，请点按复制" }
}
