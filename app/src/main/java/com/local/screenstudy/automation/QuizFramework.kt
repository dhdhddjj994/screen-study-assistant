package com.local.screenstudy.automation

import com.local.screenstudy.StudyException
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/** Session-only recipes contain selectors and roles, never executable code or cached answers. */
internal class QuizFramework {
    sealed interface Decision {
        data class Analyze(val reason: String = "") : Decision
        data class Solve(val question: Question) : Decision
        data class Act(val action: AgentAction) : Decision
    }
    enum class Mode { SINGLE, MULTIPLE, INPUT }
    data class Slot(val path: String, val role: String, val viewId: String) {
        fun resolve(screen: ScreenSnapshot) = screen.nodes.singleOrNull {
            it.id==path && it.role==role && it.viewId==viewId
        }
    }
    data class Recipe(
        val shape: String, val mode: Mode, val questions: List<Slot>, val options: List<Slot>,
        val inputs: List<Slot>, val submit: Slot?, val submitText: String?, val scroll: Slot?, val reuse: Boolean,
    ) {
        fun read(screen: ScreenSnapshot): Question? {
            if(screen.sensitive || screen.requiresVisual || shape!=shape(screen)) return null
            fun readAll(slots: List<Slot>): List<ScreenNode>? = slots.map {it.resolve(screen) ?: return null}
            val questionNodes=readAll(questions) ?: return null
            val optionNodes=readAll(options) ?: return null
            val inputNodes=readAll(inputs) ?: return null
            if(questionNodes.any {it.text.isBlank()} || optionNodes.any {it.text.isBlank()}) return null
            val questionText=questionNodes.joinToString("\n") {it.text}
            val explicitModes=buildSet {
                if(Regex("多选|多项选择|select all|multiple answers",RegexOption.IGNORE_CASE).containsMatchIn(questionText)) add(Mode.MULTIPLE)
                if(Regex("单选|单项选择|single choice|choose one",RegexOption.IGNORE_CASE).containsMatchIn(questionText)) add(Mode.SINGLE)
                if(Regex("填空|简答题|fill in the blank",RegexOption.IGNORE_CASE).containsMatchIn(questionText)) add(Mode.INPUT)
            }
            if(explicitModes.any {it!=mode}) return null
            if(submit!=null && submit.resolve(screen)?.text!=submitText) return null
            // Include surrounding text as well: captions/conditions must not be lost by a narrow model selector.
            val context=screen.nodes.filter {it.text.isNotBlank() && !it.editable && !it.checkable && !it.clickable && !it.scrollable}
                .map {it.text.replace(Regex("^(?:\\d{1,2}:){1,2}\\d{2}$"),"<timer>")}
            val key=hash(screen.packageName+"|"+mode+"|"+context.joinToString("\n")+"|"+
                questionNodes.joinToString("\n") {it.text}+"|"+optionNodes.joinToString("\n") {it.text}+"|"+inputs.size)
            return Question(this,screen,key,questionNodes.map {it.text},context,optionNodes,inputNodes)
        }
    }
    data class Question(
        val recipe: Recipe, val screen: ScreenSnapshot, val key: String, val text: List<String>,
        val context: List<String>, val options: List<ScreenNode>, val inputs: List<ScreenNode>,
    ) {
        fun payload() = JSONObject().put("mode",recipe.mode.name.lowercase())
            .put("question",JSONArray(text)).put("context",JSONArray(context))
            .put("options",JSONArray(options.mapIndexed {i,n -> JSONObject().put("index",i+1).put("text",n.text)}))
            .put("inputs",JSONArray(inputs.mapIndexed {i,n -> JSONObject().put("index",i+1).put("label",n.text)}))
    }
    data class Answer(val selected: Set<Int>, val values: List<String>)
    private data class Attempt(val action: AgentAction, val fingerprint: String)
    private data class Pending(val question: Question, val answer: Answer, var attempt: Attempt? = null)
    private val recipes=ArrayDeque<Recipe>()
    private val submitted=linkedSetOf<String>()
    private var pending: Pending?=null
    private var reason=""

    fun next(screen: ScreenSnapshot): Decision {
        val active=pending
        if(active!=null) {
            val before=active.question
            val attempt=active.attempt
            if(attempt!=null) {
                active.attempt=null
                if(attempt.fingerprint==screen.fingerprint) return invalidate(if(attempt.action.purpose=="navigate")
                    "NO_VISIBLE_CHANGE: 答案已提交但页面未变化，禁止再建plan重复提交；检查反馈、等待或停止"
                    else "NO_VISIBLE_CHANGE: 本地操作后页面未变化，已放弃旧流程")
                if(attempt.action.purpose=="navigate") {
                    pending=null
                    return next(screen)
                }
                if(attempt.action.kind==ActionKind.SCROLL) return invalidate("答案已核验；滚动后需识别当前提交按钮，不复用旧位置",removeRecipe=false)
            }
            val current=before.recipe.read(screen)
                ?: return invalidate("LAYOUT_CHANGED: 页面结构已变化，旧流程已丢弃")
            if(current.key!=before.key) return invalidate("QUESTION_CHANGED: 题目已变化，旧答案已丢弃",removeRecipe=false)
            if(attempt!=null) {
                val target=screen.nodes.find {it.id==attempt.action.target}
                val expected=before.options.indexOfFirst {it.id==attempt.action.target}+1
                val verified=when(attempt.action.kind) {
                    ActionKind.INPUT -> target?.value==attempt.action.text
                    ActionKind.TAP -> target!=null && target.checked==(expected in active.answer.selected)
                    else -> false
                }
                if(!verified) return invalidate("VERIFY_FAILED: 选择或填写结果与预期不符，已停止本地流程")
            }
            when(before.recipe.mode) {
                Mode.SINGLE,Mode.MULTIPLE -> {
                    val mismatch=current.options.withIndex().firstOrNull { (i,n) ->
                        n.checked!=((i+1) in active.answer.selected) &&
                            (before.recipe.mode==Mode.MULTIPLE || (i+1) in active.answer.selected)
                    }
                    if(mismatch!=null) return Decision.Act(AgentAction(ActionKind.TAP,target=mismatch.value.id,
                        purpose="answer",summary=if((mismatch.index+1) in active.answer.selected) "选择答案" else "取消多余选项"))
                    if(current.options.withIndex().any {(i,n) -> n.checked!=((i+1) in active.answer.selected)})
                        return invalidate("VERIFY_FAILED: 单选控件未清除旧选项，需重新分析")
                }
                Mode.INPUT -> {
                    val mismatch=current.inputs.withIndex().firstOrNull {(i,n) -> n.value!=active.answer.values[i]}
                    if(mismatch!=null) return Decision.Act(AgentAction(ActionKind.INPUT,target=mismatch.value.id,
                        text=active.answer.values[mismatch.index],purpose="answer",summary="填写答案"))
                }
            }
            val submit=before.recipe.submit?.resolve(screen)
            if(submit!=null && submit.enabled) return Decision.Act(AgentAction(ActionKind.TAP,target=submit.id,
                purpose="navigate",summary="答案已核验，提交并继续"))
            val scroll=before.recipe.scroll?.resolve(screen)
            if(submit==null && scroll!=null && scroll.enabled) return Decision.Act(AgentAction(ActionKind.SCROLL,
                target=scroll.id,direction=ScrollDirection.DOWN,purpose="reveal",summary="答案已核验，查找提交按钮"))
            return invalidate("答案已核验；尚无可用提交按钮，需要重新查看页面",removeRecipe=false)
        }
        if(reason.isNotEmpty()) return Decision.Analyze(reason)
        for(recipe in recipes.reversed()) {
            val question=recipe.read(screen) ?: continue
            if(question.key in submitted) return Decision.Analyze("ALREADY_SUBMITTED: 仍是已提交的题目，请检查结果，不要重复提交")
            if(recipe.reuse) return Decision.Solve(question)
        }
        return Decision.Analyze()
    }

    fun install(raw: String, screen: ScreenSnapshot) {
        try {
            require(raw.length<=16000 && !screen.sensitive && !screen.requiresVisual)
            val json=JSONObject(raw)
            require(json.getString("action")=="plan" && json.get("complete")==true)
            val mode=Mode.valueOf(json.getString("mode").uppercase())
            fun slot(id: String): Slot {
                val node=screen.nodes.single {it.id==id}
                return Slot(node.id,node.role,node.viewId)
            }
            fun slots(name: String): List<Slot> {
                val array=json.getJSONArray(name)
                require(array.length()<=16)
                return (0 until array.length()).map { require(array.get(it) is String);slot(array.getString(it)) }
                    .also { require(it.distinct().size==it.size) }
            }
            fun optional(name: String) = json.opt(name)?.takeIf {it!=JSONObject.NULL}?.let {
                require(it is String);slot(it)
            }
            val questions=slots("question");val options=slots("options");val inputs=slots("inputs")
            require(questions.isNotEmpty() && questions.all {
                val n=it.resolve(screen)!!;n.text.isNotBlank() && !n.editable && !n.checkable && !n.clickable && !n.scrollable
            })
            require((questions+options+inputs).distinct().size==questions.size+options.size+inputs.size)
            require(options.all {it.resolve(screen)!!.let {n -> n.checkable && n.enabled && n.text.isNotBlank()}})
            require(inputs.all {it.resolve(screen)!!.let {n -> n.editable && n.enabled}})
            require(options.map {it.path}.toSet()==screen.nodes.filter {it.checkable}.map {it.id}.toSet())
            require(inputs.map {it.path}.toSet()==screen.nodes.filter {it.editable}.map {it.id}.toSet())
            when(mode) {
                Mode.SINGLE,Mode.MULTIPLE -> require(options.size in 2..12 && inputs.isEmpty())
                Mode.INPUT -> require(inputs.size in 1..8 && options.isEmpty())
            }
            val submit=optional("submit");val scroll=optional("scroll")
            require(submit==null || submit.resolve(screen)!!.let {
                it.clickable && !it.editable && !it.checkable && it.text.trim().lowercase() in submitLabels
            })
            require(scroll==null || scroll.resolve(screen)!!.scrollable)
            require(json.get("reuse") is Boolean)
            val recipe=Recipe(shape(screen),mode,questions,options,inputs,submit,submit?.resolve(screen)?.text,scroll,json.getBoolean("reuse"))
            val question=recipe.read(screen) ?: error("unreadable")
            if(question.key in submitted) throw StudyException("ALREADY_SUBMITTED: 此题已提交，不能再建plan；请检查反馈，返回等待、停止或单步纠正")
            val answer=parseAnswer(json.getJSONObject("answer"),question)
            recipes.removeAll {it.shape==recipe.shape}
            recipes.addLast(recipe)
            while(recipes.size>8) recipes.removeFirst()
            pending=Pending(question,answer);reason=""
        } catch(e: StudyException) {throw e}
        catch(_: Exception) {
            throw StudyException("PLAN_INVALID: 流程必须包含当前完整文字题的 question/options/inputs、complete=true 和有效答案；无法建立流程时请返回单步动作")
        }
    }

    fun acceptAnswer(raw: String, question: Question) {
        try {
            require(raw.length<=12000)
            val json=JSONObject(raw)
            require(json.getString("status")=="answer")
            pending=Pending(question,parseAnswer(json,question));reason=""
        } catch(_: Exception) {
            throw StudyException("ANSWER_INVALID: 答案须包含有效选项序号 selected 或与输入框对应的字符串 values；已停止本地流程")
        }
    }

    fun executed(action: AgentAction, screen: ScreenSnapshot, succeeded: Boolean) {
        if(!succeeded) {invalidate("ACTION_REJECTED: 本地动作失败，需重新分析");return}
        if(action.purpose=="navigate") pending?.question?.key?.let {
            submitted.add(it)
            if(submitted.size>128) submitted.remove(submitted.first())
        }
        pending?.attempt=Attempt(action,screen.fingerprint)
    }
    fun invalidate(message: String, removeRecipe: Boolean=true): Decision.Analyze {
        if(removeRecipe) pending?.question?.recipe?.let {recipe -> recipes.remove(recipe)}
        pending=null;reason=message
        return Decision.Analyze(message)
    }
    fun analyzed() {reason=""}
    fun rejectQuestion(question: Question,message: String) {
        recipes.remove(question.recipe)
        invalidate(message)
    }

    companion object {
        private val submitLabels=setOf("提交","提交答案","提交并下一题","提交单选答案","提交多选答案","提交填空答案",
            "下一题","确定","确认","检查","检查答案","完成","交卷","完成交卷",
            "submit","submit answer","next","next question","check","check answer","confirm","finish")
        private fun shape(screen: ScreenSnapshot) = hash("${screen.packageName}|${screen.windowId}|${screen.width}|${screen.height}|"+
            screen.nodes.joinToString("|") {"${it.id}:${it.viewId}:${it.role}:${it.clickable}:${it.editable}:${it.checkable}:${it.scrollable}"})
        private fun hash(value: String) = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") {"%02x".format(it)}
        private fun parseAnswer(json: JSONObject, question: Question): Answer {
            val selected=json.getJSONArray("selected")
            val values=json.getJSONArray("values")
            require(selected.length()<=12 && values.length()<=8)
            val choices=(0 until selected.length()).map {
                val n=selected.get(it);require(n is Int && n in 1..question.options.size);n
            }
            require(choices.distinct().size==choices.size)
            val texts=(0 until values.length()).map {
                val value=values.get(it);require(value is String && value.isNotBlank() && value.length<=4000);value
            }
            when(question.recipe.mode) {
                Mode.SINGLE -> require(choices.size==1 && texts.isEmpty())
                Mode.MULTIPLE -> require(choices.isNotEmpty() && texts.isEmpty())
                Mode.INPUT -> require(choices.isEmpty() && texts.size==question.inputs.size)
            }
            return Answer(choices.toSet(),texts)
        }
    }
}
