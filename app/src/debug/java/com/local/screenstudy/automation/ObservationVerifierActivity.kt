package com.local.screenstudy.automation

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.TextView
import com.local.screenstudy.capture.ScreenAccessibilityService
import kotlinx.coroutines.*
import java.io.File

/** Debug-only ADB verifier. Runs in the real app process, without instrumentation suppressing it. */
class ObservationVerifierActivity : Activity() {
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private val fixture="com.local.screenstudy.test"
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(TextView(this).apply {text="正在验证自造题控件刷新"})
        scope.launch {
            val result=File(getExternalFilesDir(null),"observation-verification.txt")
            result.writeText("RUNNING\n")
            try {
                withTimeout(15000) {while(ScreenAccessibilityService.current==null) delay(100)}
                startActivity(Intent().setClassName(fixture,"com.local.screenstudy.QuestionFixtureActivity")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK).putExtra("auto",true))
                delay(1000)
                val device=AutomationDevice(this@ObservationVerifierActivity)
                suspend fun read(): ScreenSnapshot {
                    repeat(3) {
                        try {return device.observe(fixture)} catch(e: StaleObservation) {delay(100)}
                    }
                    error("Unstable fixture nodes")
                }
                var screen=read()
                suspend fun act(kind: ActionKind,text: String,answer: String="") {
                    val node=screen.nodes.first {it.text.contains(text)}
                    check(device.execute(AgentAction(kind,target=node.id,text=answer,
                        purpose=if(kind==ActionKind.INPUT || node.checkable) "answer" else "navigate",summary="test"),screen,false) {true})
                    delay(350);screen=read()
                }
                act(ActionKind.TAP,"B. 5")
                check(screen.nodes.first {it.text=="B. 5"}.checked) {"Selected state stale"}
                result.appendText("PASS selection refresh\n")
                act(ActionKind.TAP,"提交并下一题")
                check(screen.nodes.any {it.text.contains("第 2 / 3")}) {"Previous question still cached"}
                check(screen.nodes.none {it.text=="B. 5"})
                result.appendText("PASS replaced page\n")
                act(ActionKind.TAP,"A. 2");act(ActionKind.TAP,"B. 3")
                repeat(3) {
                    if(screen.nodes.none {it.text=="提交多选答案"}) {
                        check(device.execute(AgentAction(ActionKind.SCROLL,direction=ScrollDirection.DOWN,purpose="reveal",summary="test"),screen,false) {true})
                        delay(500);screen=read()
                    }
                }
                act(ActionKind.TAP,"提交多选答案")
                check(screen.nodes.any {it.editable})
                result.appendText("PASS scrolled submit and new input\n")
                act(ActionKind.INPUT,"填写答案","42")
                check(screen.nodes.any {it.editable && it.text.contains("42")})
                act(ActionKind.TAP,"提交填空答案")
                check(screen.nodes.any {it.text.contains("三道题已作答")})
                result.appendText("PASS input refresh and submission\nPASS all\n")
            } catch(e: Exception) {result.appendText("FAIL ${e.javaClass.simpleName}: ${e.message}\n")}
            finally {finish()}
        }
    }
    override fun onDestroy() {scope.cancel();super.onDestroy()}
}
