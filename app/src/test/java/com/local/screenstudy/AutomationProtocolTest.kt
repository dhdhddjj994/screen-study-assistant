package com.local.screenstudy

import com.local.screenstudy.automation.*
import org.junit.Assert.*
import org.junit.Test

class AutomationProtocolTest {
    private val button=ScreenNode("0.1","B. 42","RadioButton",ScreenRect(20,40,200,100),true,false,false,true,false,false,true)
    private val field=button.copy(id="0.2",text="",role="EditText",editable=true,checkable=false)
    private val screen=ScreenSnapshot("quiz",7,500,1000,ScreenRect(0,20,500,950),listOf(button,field))
    private fun rejects(body: () -> Unit) { try {body();fail("Expected rejection")} catch(_: StudyException) {} }
    @Test fun acceptsTypedAnswerAndExplicitStop() {
        val action=AutomationProtocol.parse("""{"action":"input","purpose":"answer","target":"0.2","text":"42","summary":"填写答案"}""")
        AutomationProtocol.validate(action,screen,false)
        assertEquals("42",action.text)
        val stop=AutomationProtocol.parse("""{"action":"stop","purpose":"stop","summary":"操作两次失败，无法继续"}""")
        assertEquals(ActionKind.STOP,stop.kind)
    }
    @Test fun rejectsUnsupportedOperationsAndMalformedArguments() {
        for(json in listOf(
            """{"action":"shell","purpose":"answer","summary":"x"}""",
            """{"action":"tap","purpose":"answer","target":"0.1","x":0.5,"y":0.4,"summary":"x"}""",
            """{"action":"tap","purpose":"answer","x":-0.2,"y":0.4,"summary":"x"}""",
            """{"action":"tap","purpose":"purchase","target":"0.1","summary":"x"}""",
            """{"action":"input","purpose":"answer","target":"0.2","text":"","summary":"x"}""",
            """{"action":"scroll","purpose":"reveal","direction":"diagonal","summary":"x"}""",
            """{"action":"done","purpose":"finish","x":0.5,"summary":"x"}"""
        )) rejects {AutomationProtocol.parse(json)}
    }
    @Test fun rejectsMissingDisabledAndWrongRoleTargets() {
        val action=AgentAction(ActionKind.INPUT,target="0.1",text="42",purpose="answer",summary="填写")
        rejects {AutomationProtocol.validate(action,screen,true)}
        rejects {AutomationProtocol.validate(action.copy(target="0.9"),screen,true)}
        rejects {AutomationProtocol.validate(action.copy(target="0.2"),screen.copy(nodes=listOf(field.copy(enabled=false))),true)}
        rejects {AutomationProtocol.validate(action.copy(target="0.2"),screen.copy(sensitive=true),true)}
    }
    @Test fun requiresVisionAndAppBoundsForCoordinateTap() {
        val action=AgentAction(ActionKind.TAP,x=.5,y=.5,purpose="answer",summary="选择")
        AutomationProtocol.validate(action,screen,true)
        rejects {AutomationProtocol.validate(action,screen,false)}
        rejects {AutomationProtocol.validate(action.copy(y=.99),screen,true)}
    }
    @Test fun fingerprintDetectsQuestionSelectionWindowAndGeometryChanges() {
        assertNotEquals(screen.fingerprint,screen.copy(nodes=listOf(button.copy(checked=true),field)).fingerprint)
        assertNotEquals(screen.fingerprint,screen.copy(nodes=listOf(button.copy(text="B. 43"),field)).fingerprint)
        assertNotEquals(screen.fingerprint,screen.copy(windowId=8).fingerprint)
        assertNotEquals(screen.fingerprint,screen.copy(width=1000).fingerprint)
        val timer=button.copy(text="02:11")
        assertEquals(screen.copy(nodes=listOf(timer)).fingerprint,screen.copy(nodes=listOf(timer.copy(text="02:12"))).fingerprint)
    }
    @Test fun boundsConsecutiveFailuresEvenWhenTargetsDiffer() {
        val guard=ProgressGuard()
        repeat(2) {guard.record("screen$it",AgentAction(ActionKind.TAP,target="0.$it",purpose="answer",summary="选择"),false)}
        rejects {guard.record("third",AgentAction(ActionKind.SCROLL,direction=ScrollDirection.DOWN,purpose="reveal",summary="找选项"),false)}
    }
    @Test fun detectsAlternatingScrollLoopAndRepeatedNoOp() {
        val guard=ProgressGuard()
        val down=AgentAction(ActionKind.SCROLL,direction=ScrollDirection.DOWN,purpose="reveal",summary="向下")
        val up=down.copy(direction=ScrollDirection.UP)
        repeat(2) {guard.record("top",down,true);guard.record("bottom",up,true)}
        rejects {guard.record("top",down,true)}
    }
    @Test fun permitsProgressAcrossDifferentQuestions() {
        val guard=ProgressGuard()
        repeat(50) { guard.record("question$it",AgentAction(ActionKind.TAP,target="0.1",purpose="answer",summary="选择"),true) }
    }
    @Test fun formatFeedbackNamesTheInvalidInputFieldWithoutEchoingResponse() {
        val invalid="""{"action":"input","purpose":"answer","target":"0.2","text":42,"summary":"private-content"}"""
        try {AutomationProtocol.parse(invalid);fail("Expected rejection")}
        catch(e: StudyException) {
            assertTrue(e.userMessage.contains("text 必须为字符串"))
            assertFalse(e.userMessage.contains("private-content"))
        }
        val noTarget="""{"action":"input","purpose":"answer","text":"42","summary":"填写"}"""
        try {AutomationProtocol.parse(noTarget);fail("Expected rejection")}
        catch(e: StudyException) {assertTrue(e.userMessage.contains("editable 控件 target"))}
    }
    @Test fun scrollContextKeepsHiddenQuestionAndSelectionWithoutActionableIds() {
        val context=screen.copy(nodes=listOf(button.copy(checked=true),field)).scrollContext()
        assertTrue(context.contains("B. 42 [checked=true]"))
        assertFalse(context.contains("0.1"))
        assertTrue(screen.copy(nodes=listOf(button.copy(text="x".repeat(9000)))).scrollContext().length<=6000)
    }
}
