package com.local.screenstudy.automation

import android.content.Context
import android.graphics.Bitmap
import com.local.screenstudy.AppSettings
import com.local.screenstudy.StudyException
import com.local.screenstudy.agent.AgentClient
import com.local.screenstudy.agent.ApiException
import com.local.screenstudy.capture.CaptureResult
import com.local.screenstudy.capture.CaptureRouter
import com.local.screenstudy.capture.ContentPreparer
import com.local.screenstudy.capture.ProjectionForegroundService
import com.local.screenstudy.capture.ScreenTextRecognizer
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
    private val prompt by lazy {context.assets.open("automation-prompt.txt").bufferedReader().use {it.readText()}}
    private data class Observation(val screen: ScreenSnapshot,val image: String?,val text: String,val visualHash: String,val coordinates: Boolean)

    suspend fun run(config: AppSettings,key: String,stillActive: () -> Boolean): String = coroutineScope {
        val pkg=device.observe().packageName
        var useVision=config.visionVerified
        val history=ArrayDeque<JSONObject>()
        val guard=ProgressGuard()
        var last: Pair<Observation,JSONObject>?=null
        var stale=0
        var invalid=0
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
                val observation=observe(pkg,useVision)
                last?.let { (before,result) ->
                    val changed=before.screen.fingerprint!=observation.screen.fingerprint || before.visualHash!=observation.visualHash
                    result.put("screen_changed",changed)
                    if(!changed && result.optBoolean("succeeded") && result.optString("action")!="wait")
                        result.put("error","NO_VISIBLE_CHANGE: 系统接受了操作，但页面未见变化；重新检查目标或停止，不要重复同一步")
                }
                val payload=JSONObject().put("observation",observation.screen.json())
                    .put("ocr",observation.text).put("coordinates_allowed",observation.coordinates)
                    .put("history",JSONArray(history.toList())).put("step",step)
                    .put("instruction","请根据最新页面和上次执行反馈返回下一步 JSON；连续失败或无法解决时返回 stop。")
                progress(step,"DeepSeek 正在判断下一步")
                val raw=try {
                    withTimeout(90_000) {agent.decide(config,key,prompt,payload.toString(),observation.image)}
                } catch(e: ApiException) {
                    if(useVision && e.statusCode in setOf(400,422)) {
                        useVision=false
                        history.add(JSONObject().put("action","observe").put("succeeded",false).put("error","图片请求不兼容，已切换 OCR 和控件文字；不得使用坐标点击"))
                        continue
                    }
                    throw e
                }
                coroutineContext.ensureActive()
                val action=try { AutomationProtocol.parse(raw) } catch(e: StudyException) {
                    invalid++
                    if(invalid>=2) throw e
                    history.add(JSONObject().put("action","invalid").put("succeeded",false).put("error","INVALID_ACTION_JSON: 没有执行。请按指定 JSON 格式重试一次，否则返回 stop"))
                    continue
                }
                invalid=0
                if(device.observe(pkg).fingerprint!=observation.screen.fingerprint) {
                    if(++stale>=3) throw StudyException("页面持续变化，无法确认操作位置，已暂停")
                    history.add(JSONObject().put("action",action.kind.name.lowercase()).put("succeeded",false).put("error","STALE_SCREEN: 页面已变化，旧决定未执行。根据新页面重新判断"))
                    continue
                }
                if(action.kind in setOf(ActionKind.DONE,ActionKind.STOP))
                    return@coroutineScope (if(action.kind==ActionKind.DONE) "已结束：${action.summary}" else "Agent 已停止：${action.summary}")
                val feedback=JSONObject().put("action",action.kind.name.lowercase()).put("target",action.target)
                    .put("direction",action.direction?.name?.lowercase()).put("summary",action.summary)
                if(action.kind==ActionKind.INPUT) feedback.put("answer",action.text)
                progress(step,action.summary)
                val success=try {
                    AutomationProtocol.validate(action,observation.screen,observation.coordinates)
                    if(action.kind==ActionKind.WAIT) {delay(1200);true}
                    else {
                        // Canvas-only controls need a second visual check because the node tree may be static.
                        if(action.x!=null && observe(pkg,useVision).visualHash!=observation.visualHash) throw StaleObservation()
                        hideOverlay()
                        try {
                            delay(80)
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
                if(success) stale=0
                else if(!feedback.has("error")) feedback.put("error","ACTION_REJECTED: 系统未能执行此动作，请换一种合理方法或返回 stop")
                history.add(feedback)
                while(history.size>10) history.removeFirst()
                last=observation to feedback
                // Every failure is returned on the next model call. This local bound also stops
                // models that ignore the feedback or alternate between the same stale pages.
                guard.record(observation.screen.fingerprint+"|"+observation.visualHash,action,success)
                progress(step,if(success) "已执行 · ${action.summary}" else "操作未成功，正在回传给 Agent")
                delay(650)
            }
            "已达到本次 200 步上限，已暂停；可再次点击继续"
        } finally {watcher.cancel();restoreOverlay()}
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
        val result=CaptureRouter(context).capture(watermark,true,requireText=!vision,
            hideOverlay=hideOverlay,restoreOverlay=restoreOverlay)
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
