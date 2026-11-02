package com.local.screenstudy.automation

import com.local.screenstudy.StudyException
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

data class ScreenRect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width get() = right - left
    val height get() = bottom - top
    fun contains(x: Float, y: Float) = x > left && x < right && y > top && y < bottom
    fun json() = JSONArray(listOf(left, top, right, bottom))
}

data class ScreenNode(
    val id: String, val text: String, val role: String, val bounds: ScreenRect,
    val clickable: Boolean, val editable: Boolean, val scrollable: Boolean,
    val checkable: Boolean, val checked: Boolean, val selected: Boolean, val enabled: Boolean,
    val viewId: String = "", val value: String = if(editable) text else "",
) {
    fun json() = JSONObject().put("id", id).put("text", text).put("role", role).put("bounds", bounds.json())
        .put("clickable", clickable).put("editable", editable).put("scrollable", scrollable)
        .put("checkable", checkable).put("checked", checked).put("selected", selected).put("enabled", enabled)
        .put("view_id",viewId).put("value",if(editable) value else JSONObject.NULL)
}

data class ScreenSnapshot(
    val packageName: String, val windowId: Int, val width: Int, val height: Int,
    val bounds: ScreenRect, val nodes: List<ScreenNode>, val sensitive: Boolean = false,
    val requiresVisual: Boolean = false,
) {
    // IDs and coordinates belong to this observation only. A changed page invalidates the decision.
    val fingerprint: String by lazy {
        val value = "$packageName|$windowId|$width|$height|$bounds|$sensitive|$requiresVisual|" + nodes.joinToString("|") {
            // Standalone clocks/timers must not make an otherwise unchanged question perpetually stale.
            it.copy(text=it.text.replace(Regex("^(?:\\d{1,2}:){1,2}\\d{2}$"), "<timer>")).toString()
        }
        MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
    }
    fun json() = JSONObject().put("package", packageName).put("screen_width", width).put("screen_height", height)
        .put("app_bounds", bounds.json()).put("nodes", JSONArray(nodes.map { it.json() })).put("requires_visual",requiresVisual)
    // Preserve the question when scrolling hides it, without reusing any old actionable IDs.
    fun scrollContext() = nodes.filter {it.text.isNotBlank()}.joinToString("\n") {
        it.text + if(it.checkable) " [checked=${it.checked}]" else ""
    }.take(6000)
}

enum class ActionKind { TAP, INPUT, SCROLL, WAIT, DONE, STOP }
enum class ScrollDirection { UP, DOWN, LEFT, RIGHT }
data class AgentAction(
    val kind: ActionKind,
    val target: String? = null,
    val x: Double? = null, val y: Double? = null,
    val text: String = "",
    val direction: ScrollDirection? = null,
    val purpose: String,
    val summary: String,
)

object AutomationProtocol {
    private val purposes = setOf("answer", "navigate", "reveal", "wait", "finish", "stop")
    fun parse(raw: String): AgentAction {
        try {
            if(raw.length > 12000) throw IllegalArgumentException()
            val json = JSONObject(raw)
            val kind = ActionKind.valueOf(json.getString("action").uppercase())
            val purpose = json.getString("purpose")
            require(purpose in purposes)
            val target = json.opt("target")?.takeIf { it != JSONObject.NULL }?.let {
                require(it is String && it.matches(Regex("0(?:\\.\\d+)*"))) {"target 必须为当前控件的字符串 id 或 null"}
                it
            }
            fun coordinate(key: String): Double? = json.opt(key)?.takeIf { it != JSONObject.NULL }?.let {
                require(it is Number) {"$key 必须为数字或 null"}
                it.toDouble().also { n -> require(n.isFinite() && n > 0 && n < 1) }
            }
            val x = coordinate("x"); val y = coordinate("y")
            val input = json.opt("text")?.takeIf { it != JSONObject.NULL }?.let { require(it is String) {"text 必须为字符串，数字答案也必须加双引号"}; it }.orEmpty()
            val summary = json.getString("summary").trim()
            require(summary.isNotEmpty() && summary.length <= 180 && input.length <= 4000)
            val direction = json.optString("direction").takeIf { it.isNotEmpty() && it != "null" }?.let {
                ScrollDirection.valueOf(it.uppercase())
            }
            when(kind) {
                ActionKind.TAP -> {
                    require(purpose in setOf("answer","navigate"))
                    require((target != null && x == null && y == null) || (target == null && x != null && y != null))
                }
                ActionKind.INPUT -> require(purpose == "answer" && target != null && input.isNotBlank() && x == null && y == null) {"input 需要 purpose=answer、editable 控件 target 和非空字符串 text；不能用 x/y"}
                ActionKind.SCROLL -> require(purpose == "reveal" && direction != null && x == null && y == null)
                ActionKind.WAIT -> require(purpose == "wait" && target == null)
                ActionKind.DONE -> require(purpose == "finish" && target == null)
                ActionKind.STOP -> require(purpose == "stop" && target == null)
            }
            require(kind == ActionKind.INPUT || input.isEmpty())
            require(kind == ActionKind.SCROLL || direction == null)
            if(kind in setOf(ActionKind.WAIT,ActionKind.DONE,ActionKind.STOP)) require(x == null && y == null)
            return AgentAction(kind,target,x,y,input,direction,purpose,summary)
        } catch(e: Exception) {
            // Only our fixed validation messages can be shown; never echo untrusted response content.
            val detail=if(e is IllegalArgumentException && e !is NumberFormatException &&
                e.message?.let {it.startsWith("target 必须") || it.startsWith("text 必须") || it.startsWith("input 需要") || it.startsWith("x 必须") || it.startsWith("y 必须")}==true) e.message else null
            throw StudyException(detail ?: "动作 JSON 不符合格式：检查 action、purpose、target、text 和 direction；未执行")
        }
    }

    fun validate(action: AgentAction, screen: ScreenSnapshot, visualCoordinates: Boolean) {
        if(screen.sensitive) throw StudyException("当前页面含受保护输入，自动作答已暂停")
        action.target?.let { id ->
            val node = screen.nodes.find { it.id == id } ?: throw StudyException("操作目标已失效，请重新开始")
            if(!node.enabled) throw StudyException("Agent 选择了不可用控件，已暂停")
            when(action.kind) {
                ActionKind.INPUT -> if(!node.editable) throw StudyException("目标不是可填写的答题框，已暂停")
                ActionKind.SCROLL -> if(!node.scrollable) throw StudyException("目标不是可滚动区域，已暂停")
                ActionKind.TAP -> if(!node.clickable && !node.checkable) throw StudyException("目标不是可点击控件，已暂停")
                else -> Unit
            }
        }
        if(action.x != null && action.y != null) {
            if(!visualCoordinates || !screen.bounds.contains((action.x*screen.width).toFloat(),(action.y*screen.height).toFloat()))
                throw StudyException("点击位置不在可验证的题目画面内，已暂停")
        }
    }
}

/** Limits unsuccessful loops, including alternating scrolls, without guessing quiz answers. */
class ProgressGuard {
    private val repeats = mutableMapOf<String,Int>()
    private var failures = 0
    private var waits = 0
    fun record(fingerprint: String, action: AgentAction, succeeded: Boolean) {
        failures = if(succeeded) 0 else failures+1
        waits = if(action.kind == ActionKind.WAIT) waits+1 else 0
        val key = "$fingerprint|${action.kind}|${action.target}|${action.x}|${action.y}|${action.text}|${action.direction}"
        repeats[key] = (repeats[key] ?: 0)+1
        if(failures >= 3) throw StudyException("连续三次操作未成功，已暂停")
        if(waits >= 4) throw StudyException("页面长时间没有准备好，已暂停")
        if(repeats.getValue(key) >= 3) throw StudyException("页面没有继续推进，已暂停，避免重复作答")
    }
}
