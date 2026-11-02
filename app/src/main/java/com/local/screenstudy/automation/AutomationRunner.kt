package com.local.screenstudy.automation

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import com.local.screenstudy.BuildConfig
import com.local.screenstudy.AppSettings
import com.local.screenstudy.StudyException
import com.local.screenstudy.agent.AgentClient
import com.local.screenstudy.agent.ApiException
import com.local.screenstudy.capture.CaptureResult
import com.local.screenstudy.capture.CaptureRouter
import com.local.screenstudy.capture.ContentPreparer
import com.local.screenstudy.capture.ProjectionForegroundService
import com.local.screenstudy.capture.ScreenTextRecognizer
import com.local.screenstudy.capture.RootCapture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import kotlin.coroutines.coroutineContext

class AutomationRunner(
    private val context: Context,
    private val agent: AgentClient,
    private val hideOverlay: () -> Unit,
    private val restoreOverlay: () -> Unit,
    private val progress: (Int,String) -> Unit,
) {
    private val device=AutomationDevice(context)
    private val rootSession=RootCapture.Session()
    private val prompt by lazy {context.assets.open("automation-prompt.txt").bufferedReader().use {it.readText()}}
    private val answerPrompt by lazy {context.assets.open("quiz-answer-prompt.txt").bufferedReader().use {it.readText()}}
    private var captures=0
    private data class Observation(val screen: ScreenSnapshot,val image: String?,val text: String,val visualHash: String,val coordinates: Boolean)
    private class RequestFailure(val failure: StudyException) : Exception(failure)

    suspend fun run(config: AppSettings,key: String,stillActive: () -> Boolean): String = coroutineScope {
        val pkg=device.observe().packageName
        // Synthetic test pages only: never log real questions, screenshots, or credentials.
        fun trace(message: String) { if(BuildConfig.DEBUG && pkg=="${context.packageName}.test") Log.d("StudyAutoQA",message) }
        trace("START vision=${config.visionVerified} root=${config.rootMethod}")
        var useVision=config.visionVerified
        val history=ArrayDeque<JSONObject>()
        val guard=ProgressGuard()
        var last: Pair<Observation,JSONObject>?=null
        var stale=0
        var invalid=0
        val framework=QuizFramework()
        val runStarted=SystemClock.elapsedRealtime()
        var requests=0;var analyses=0;var solves=0;var localActions=0
        var promptTokens=0L;var completionTokens=0L;var usageReported=0
        suspend fun request(kind: String,systemPrompt: String,payload: String,image: String?): String {
            requests++
            if(kind=="analyze") analyses++ else solves++
            trace("REQUEST mode=$kind chars=${systemPrompt.length+payload.length} image=${image!=null}")
            val reply=try {withTimeout(90_000) {agent.decideMeasured(config,key,systemPrompt,payload,image)}}
                catch(e: ApiException) {throw e}
                catch(e: StudyException) {throw RequestFailure(e)}
            if(reply.promptTokens!=null && reply.completionTokens!=null) {
                promptTokens+=reply.promptTokens;completionTokens+=reply.completionTokens;usageReported++
            }
            return reply.content
        }
        hideOverlay()
        delay(40) // Automatic mode keeps the overlay hidden for the whole run.
        // A window switch cancels a pending model request as well as subsequent UI actions.
        val watcher=launch {
            while(true) {
                delay(500)
                device.checkTarget(pkg)
            }
        }
        try {
            for(step in 1..200) {
                coroutineContext.ensureActive()
                if(!stillActive()) throw kotlinx.coroutines.CancellationException()
                progress(step,"正在查看题目")
                val started=SystemClock.elapsedRealtime()
                val screen=readScreen(pkg)
                val decision=framework.next(screen)
                val observation=if(decision is QuizFramework.Decision.Analyze) observe(pkg,useVision)
                    else Observation(screen,null,"","",false)
                trace("OBS step=$step ms=${SystemClock.elapsedRealtime()-started} nodes=${observation.screen.nodes.size} editable=${observation.screen.nodes.count {it.editable}} image=${observation.image!=null} root=${RootCapture.detail.value}")
                last?.let { (before,result) ->
                    val changed=before.screen.fingerprint!=observation.screen.fingerprint ||
                        (before.visualHash.isNotEmpty() && observation.visualHash.isNotEmpty() && before.visualHash!=observation.visualHash)
                    result.put("screen_changed",changed)
                    if(!changed && result.optBoolean("succeeded") && result.optString("action")!="wait")
                        result.put("error","NO_VISIBLE_CHANGE: 系统接受了操作，但页面未见变化；重新检查目标或停止，不要重复同一步")
                }
                var fromFramework=false
                val action=try {
                    when(decision) {
                        is QuizFramework.Decision.Act -> {
                            fromFramework=true
                            decision.action
                        }
                        is QuizFramework.Decision.Solve -> {
                            progress(step,"复用操作流程 · DeepSeek 正在解答新题")
                            val raw=request("solve",answerPrompt,decision.question.payload().toString(),null)
                            if(runCatching {JSONObject(raw).optString("status")}.getOrNull()=="reanalyze") {
                                framework.rejectQuestion(decision.question,"NEEDS_ANALYSIS: 文字信息不足，重新查看完整页面")
                                continue
                            }
                            framework.acceptAnswer(raw,decision.question)
                            fromFramework=true
                            (framework.next(observation.screen) as? QuizFramework.Decision.Act)?.action
                                ?: throw StudyException("ANSWER_INVALID: 页面已变化，未执行答案")
                        }
                        is QuizFramework.Decision.Analyze -> {
                            val payload=JSONObject().put("observation",observation.screen.json())
                                .put("ocr",observation.text).put("coordinates_allowed",observation.coordinates)
                                .put("history",JSONArray(history.toList())).put("step",step)
                                .put("framework_error",decision.reason)
                                .put("instruction","完整文字题优先返回 plan；否则根据最新页面返回单步 JSON。连续失败或无法解决时返回 stop。")
                            progress(step,"DeepSeek 正在分析页面与题目")
                            val raw=request("analyze",prompt,payload.toString(),observation.image)
                            framework.analyzed()
                            if(runCatching {JSONObject(raw).optString("action")}.getOrNull()=="plan") {
                                framework.install(raw,observation.screen)
                                fromFramework=true
                                (framework.next(observation.screen) as? QuizFramework.Decision.Act)?.action
                                    ?: throw StudyException("PLAN_INVALID: 页面不满足本地流程条件，未执行")
                            } else AutomationProtocol.parse(raw)
                        }
                    }
                } catch(e: ApiException) {
                    if(useVision && e.statusCode in setOf(400,422)) {
                        useVision=false
                        framework.invalidate("图片请求不兼容，改用文字分析")
                        history.add(JSONObject().put("action","observe").put("succeeded",false).put("error","图片请求不兼容，已切换 OCR 和控件文字；不得使用坐标点击"))
                        continue
                    }
                    throw e
                } catch(e: RequestFailure) {
                    throw e.failure // Network failures are not malformed model output; do not resend automatically.
                } catch(e: StudyException) {
                    trace("INVALID step=$step reason=${e.userMessage}")
                    if(decision is QuizFramework.Decision.Solve) framework.rejectQuestion(decision.question,e.userMessage)
                    else framework.invalidate(e.userMessage)
                    invalid++
                    if(invalid>=2) throw e
                    history.add(JSONObject().put("action","invalid").put("succeeded",false).put("error","INVALID_ACTION_JSON: ${e.userMessage}。只纠正该字段，根据本次控件重新决定，未执行任何动作"))
                    continue
                }
                coroutineContext.ensureActive()
                invalid=0
                trace("ACTION step=$step totalMs=${SystemClock.elapsedRealtime()-started} kind=${action.kind} direction=${action.direction} local=$fromFramework")
                val current=try {device.observe(pkg)} catch(_: StaleObservation) {null}
                if(current==null || current.fingerprint!=observation.screen.fingerprint) {
                    framework.invalidate("STALE_SCREEN: 页面变化，旧答案与流程已丢弃")
                    if(++stale>=3) throw StudyException("页面持续变化，无法确认操作位置，已暂停")
                    history.add(JSONObject().put("action",action.kind.name.lowercase()).put("succeeded",false).put("error","STALE_SCREEN: 页面已变化，旧决定未执行。根据新页面重新判断"))
                    continue
                }
                if(action.kind in setOf(ActionKind.DONE,ActionKind.STOP))
                    return@coroutineScope (if(action.kind==ActionKind.DONE) "已结束：${action.summary}（AI $requests 次 · 本地 $localActions 步）" else "Agent 已停止：${action.summary}")
                val feedback=JSONObject().put("action",action.kind.name.lowercase()).put("target",action.target)
                    .put("direction",action.direction?.name?.lowercase()).put("summary",action.summary)
                if(action.kind==ActionKind.INPUT) feedback.put("answer",action.text)
                if(action.kind==ActionKind.SCROLL) feedback.put("context_before_scroll",observation.screen.scrollContext())
                progress(step,action.summary)
                val success=try {
                    AutomationProtocol.validate(action,observation.screen,observation.coordinates)
                    if(action.kind==ActionKind.WAIT) {delay(1200);true}
                    else {
                        // Canvas-only controls need a second visual check because the node tree may be static.
                        if(action.x!=null && observe(pkg,useVision).visualHash!=observation.visualHash) throw StaleObservation()
                        hideOverlay()
                        try {
                            withTimeout(2500) {device.execute(action,observation.screen,observation.coordinates,stillActive)}
                        } finally {restoreOverlay()}
                    }
                } catch(_: StaleObservation) {
                    if(++stale>=3) throw StudyException("页面持续变化，自动作答已暂停")
                    feedback.put("error","STALE_SCREEN: 页面已变化，动作未执行")
                    false
                } catch(e: StudyException) {
                    feedback.put("error",e.userMessage)
                    false
                }
                feedback.put("succeeded",success)
                if(fromFramework) {
                    localActions++
                    framework.executed(action,observation.screen,success)
                }
                trace("RESULT step=$step success=$success stale=$stale")
                if(success) stale=0
                else if(!feedback.has("error")) feedback.put("error","ACTION_REJECTED: 系统未能执行此动作，请换一种合理方法或返回 stop")
                history.add(feedback)
                while(history.size>10) history.removeFirst()
                last=observation to feedback
                // Every failure is returned on the next model call. This local bound also stops
                // models that ignore the feedback or alternate between the same stale pages.
                guard.record(observation.screen.fingerprint+"|"+observation.visualHash,action,success)
                progress(step,if(success) "已执行 · ${action.summary}" else "操作未成功，正在回传给 Agent")
                delay(250)
            }
            "已达到本次 200 步上限，已暂停；可再次点击继续"
        } catch(e: Exception) {
            trace("FAIL type=${e.javaClass.simpleName} at=${e.stackTrace.take(4).joinToString()}")
            throw e
        } finally {
            trace("STATS requests=$requests analyses=$analyses solves=$solves local=$localActions captures=$captures promptTokens=$promptTokens completionTokens=$completionTokens usageReported=$usageReported ms=${SystemClock.elapsedRealtime()-runStarted}")
            watcher.cancel();rootSession.close();restoreOverlay()
        }
    }

    private suspend fun readScreen(pkg: String): ScreenSnapshot {
        repeat(3) {attempt ->
            try {return device.observe(pkg)} catch(_: StaleObservation) {
                if(attempt==2) throw StudyException("页面持续变化，请待页面稳定后重新开始")
                delay(150)
            }
        }
        throw StudyException("无法读取稳定页面，已暂停")
    }

    private suspend fun observe(pkg: String,vision: Boolean): Observation {
        repeat(3) { attempt ->
            try {return observeOnce(pkg,vision)}
            catch(_: StaleObservation) {
                if(attempt==2) throw StudyException("页面持续变化，请待页面稳定后重新开始")
                delay(300)
            }
        }
        throw StudyException("无法读取稳定页面，已暂停")
    }
    private suspend fun observeOnce(pkg: String,vision: Boolean): Observation {
        val before=device.observe(pkg)
        val watermark=ProjectionForegroundService.current?.frameWatermark()
        captures++
        val result=CaptureRouter(context).capture(watermark,true,requireText=!vision,
            hideOverlay=hideOverlay,restoreOverlay=restoreOverlay,rootSession=rootSession,overlayWaitMs=0)
        var image: String?=null
        var text=""
        var hash=""
        var coordinates=false
        when(result) {
            is CaptureResult.Image -> {
                try {
                    if(ContentPreparer.looksBlank(result.bitmap)) throw StudyException("画面为空或受保护，自动作答已暂停")
                    hash=withContext(Dispatchers.Default) {frameHash(result.bitmap,before)}
                    if(vision) {
                        image=ContentPreparer.imageData(result.bitmap)
                        coordinates=result.displayCoordinates && result.bitmap.width==before.width && result.bitmap.height==before.height
                    } else text=result.recognized?.text ?: ScreenTextRecognizer(context).read(result.bitmap)?.text.orEmpty()
                } finally {result.bitmap.recycle()}
            }
            is CaptureResult.Text -> text=result.text
            is CaptureResult.Blocked -> throw StudyException(result.reason)
            CaptureResult.NeedsProjection -> if(before.nodes.isEmpty()) throw StudyException("无法读取题目，请先授权屏幕共享")
        }
        val after=device.observe(pkg)
        if(after.fingerprint!=before.fingerprint) {
            // Do not pair old pixels with new target IDs.
            throw StaleObservation()
        }
        return Observation(after,image,text,hash,coordinates)
    }

    private fun frameHash(bitmap: Bitmap,screen: ScreenSnapshot): String {
        val area=screen.bounds
        val value=StringBuilder()
        // Sample only the app content, excluding system clocks and navigation bars.
        for(y in 1..24) for(x in 1..16) {
            val px=((area.left+area.width*x/17f)/screen.width*bitmap.width).toInt().coerceIn(0,bitmap.width-1)
            val py=((area.top+area.height*y/25f)/screen.height*bitmap.height).toInt().coerceIn(0,bitmap.height-1)
            value.append((bitmap.getPixel(px,py) and 0x00f0f0f0).toString(16)).append(',')
        }
        return value.toString().hashCode().toString()
    }
}
