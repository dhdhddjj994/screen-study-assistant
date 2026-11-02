package com.local.screenstudy

import com.local.screenstudy.automation.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class QuizFrameworkTest {
    private val box=ScreenRect(0,0,500,900)
    private fun node(id: String,text: String,role: String="TextView",check: Boolean=false,click: Boolean=false,edit: Boolean=false) =
        ScreenNode(id,text,role,box,click,edit,false,check,false,false,true,value=if(edit) "" else text)
    private val question=node("0.1","第1题：2+3=?")
    private val options=listOf(node("0.2","A. 4","RadioButton",true,true),node("0.3","B. 5","RadioButton",true,true),node("0.4","C. 6","RadioButton",true,true))
    private val submit=node("0.5","提交答案","Button",click=true)
    private val screen=ScreenSnapshot("quiz.app",7,500,1000,box,listOf(question)+options+submit)
    private val plan="""{"action":"plan","mode":"single","complete":true,"reuse":true,"question":["0.1"],"options":["0.2","0.3","0.4"],"inputs":[],"submit":"0.5","scroll":null,"answer":{"selected":[2],"values":[]}}"""
    private fun selected(value: ScreenSnapshot=screen,ids: Set<String> = setOf("0.3")) = value.copy(nodes=value.nodes.map {if(it.checkable) it.copy(checked=it.id in ids) else it})
    private fun nextAction(framework: QuizFramework,s: ScreenSnapshot) = (framework.next(s) as QuizFramework.Decision.Act).action
    private fun rejects(body: () -> Unit) {try {body();fail("Expected rejection")} catch(_: StudyException) {}}

    @Test fun oneAnalysisDrivesSelectionVerificationAndSubmission() {
        val engine=QuizFramework();engine.install(plan,screen)
        val choose=nextAction(engine,screen)
        assertEquals("0.3",choose.target);assertEquals("answer",choose.purpose)
        engine.executed(choose,screen,true)
        val submitAction=nextAction(engine,selected())
        assertEquals("0.5",submitAction.target);assertEquals("navigate",submitAction.purpose)
    }
    @Test fun unchangedOrWrongSelectionReturnsToAnalysisBeforeSubmit() {
        val engine=QuizFramework();engine.install(plan,screen)
        engine.executed(nextAction(engine,screen),screen,true)
        assertTrue(engine.next(screen) is QuizFramework.Decision.Analyze)
        engine.install(plan,screen);engine.executed(nextAction(engine,screen),screen,true)
        assertTrue(engine.next(selected(ids=setOf("0.2"))) is QuizFramework.Decision.Analyze)
    }
    @Test fun newQuestionReusesRecipeButAlwaysAsksForNewAnswerIncludingReorderedOptions() {
        val engine=QuizFramework();engine.install(plan,screen)
        engine.executed(nextAction(engine,screen),screen,true)
        engine.executed(nextAction(engine,selected()),selected(),true)
        val next=screen.copy(nodes=screen.nodes.map {when(it.id) {"0.1" -> it.copy(text="第2题：6+1=?");"0.2" -> it.copy(text="A. 7");else -> it}})
        val solve=engine.next(next) as QuizFramework.Decision.Solve
        val payload=solve.question.payload().toString()
        assertTrue(payload.contains("6+1"));assertTrue(payload.contains("A. 7"));assertFalse(payload.contains("0.3"))
        engine.acceptAnswer("""{"status":"answer","selected":[1],"values":[]}""",solve.question)
        assertEquals("0.2",nextAction(engine,next).target)
    }
    @Test fun changedQuestionDuringAnswerNeverReceivesOldSubmit() {
        val engine=QuizFramework();engine.install(plan,screen)
        engine.executed(nextAction(engine,screen),screen,true)
        val next=selected().copy(nodes=selected().nodes.map {if(it.id=="0.1") it.copy(text="新题：9+9=?") else it})
        assertTrue(engine.next(next) is QuizFramework.Decision.Analyze)
    }
    @Test fun newLayoutPackageRotationAndVisualContentCannotReuseRecipe() {
        for(changed in listOf(screen.copy(packageName="other.app"),screen.copy(width=1000),screen.copy(requiresVisual=true),
            screen.copy(nodes=screen.nodes+node("0.6","新条件")),screen.copy(nodes=screen.nodes.map {if(it.id=="0.5") it.copy(text="支付") else it}))) {
            val engine=QuizFramework();engine.install(plan,screen)
            assertTrue(engine.next(changed) is QuizFramework.Decision.Analyze)
        }
    }
    @Test fun multipleChoiceCorrectsExtraSelectionBeforeSubmitting() {
        val multi=screen.copy(nodes=screen.nodes.map {if(it.checkable) it.copy(role="CheckBox",checked=it.id=="0.4") else it})
        val engine=QuizFramework();engine.install(plan.replace("single","multiple").replace("[2]","[1,2]"),multi)
        var current=multi
        for(target in listOf("0.2","0.3","0.4")) {
            val action=nextAction(engine,current);assertEquals(target,action.target)
            engine.executed(action,current,true)
            current=current.copy(nodes=current.nodes.map {if(it.id==target) it.copy(checked=!it.checked) else it})
        }
        assertEquals("navigate",nextAction(engine,current).purpose)
    }
    @Test fun inputUsesExactValueRatherThanHintAndSubmitsOnlyAfterReadback() {
        val field=node("0.2","填写42个字符","EditText",edit=true,click=true)
        val input=screen.copy(nodes=listOf(question,field,submit))
        val inputPlan="""{"action":"plan","mode":"input","complete":true,"reuse":true,"question":["0.1"],"options":[],"inputs":["0.2"],"submit":"0.5","answer":{"selected":[],"values":["42"]}}"""
        val engine=QuizFramework();engine.install(inputPlan,input)
        val action=nextAction(engine,input);assertEquals(ActionKind.INPUT,action.kind);assertEquals("42",action.text)
        engine.executed(action,input,true)
        val after=input.copy(nodes=listOf(question,field.copy(text="42 填写42个字符",value="42"),submit))
        assertEquals("navigate",nextAction(engine,after).purpose)
    }
    @Test fun rejectedActionAndDisabledSubmitFallBackWithoutAnotherClick() {
        val engine=QuizFramework();engine.install(plan,screen)
        engine.executed(nextAction(engine,screen),screen,false)
        assertTrue(engine.next(screen) is QuizFramework.Decision.Analyze)
        val disabled=selected().copy(nodes=selected().nodes.map {if(it.id=="0.5") it.copy(enabled=false) else it})
        engine.install(plan,disabled)
        assertTrue(engine.next(disabled) is QuizFramework.Decision.Analyze)
    }
    @Test fun hiddenSubmitAllowsOnlyOneLocalScrollThenAnalyzesFreshTargets() {
        val scroller=node("0.6","","ScrollView").copy(scrollable=true)
        val hidden=screen.copy(nodes=(screen.nodes-submit)+scroller)
        val json=JSONObject(plan).put("submit",JSONObject.NULL).put("scroll","0.6").toString()
        val engine=QuizFramework();engine.install(json,hidden)
        engine.executed(nextAction(engine,hidden),hidden,true)
        val checked=selected(hidden)
        val scroll=nextAction(engine,checked);assertEquals(ActionKind.SCROLL,scroll.kind)
        engine.executed(scroll,checked,true)
        val bottom=screen.copy(nodes=listOf(scroller,submit))
        assertTrue(engine.next(bottom) is QuizFramework.Decision.Analyze)
    }
    @Test fun alreadySubmittedQuestionIsNeverBlindlySubmittedAgain() {
        val engine=QuizFramework();engine.install(plan,selected())
        val submitAction=nextAction(engine,selected())
        engine.executed(submitAction,selected(),true)
        val reset=screen
        assertTrue(engine.next(reset) is QuizFramework.Decision.Analyze)
        rejects {engine.install(plan,reset)}
    }
    @Test fun acceptedSubmitWithoutVisibleChangeCannotBeReinstalledAsAnotherPlan() {
        val engine=QuizFramework();engine.install(plan,selected())
        engine.executed(nextAction(engine,selected()),selected(),true)
        assertTrue(engine.next(selected()) is QuizFramework.Decision.Analyze)
        rejects {engine.install(plan,selected())}
    }
    @Test fun malformedOrIncompletePlansCannotCreateExecutableWork() {
        for(invalid in listOf(plan.replace("[2]","[4]"),plan.replace("[2]","[2,2]"),plan.replace("[2]","[\"2\"]"),
            plan.replace("\"complete\":true","\"complete\":false"),plan.replace("\"0.4\"", "\"0.9\""),
            plan.replace("\"0.2\",\"0.3\",\"0.4\"", "\"0.2\",\"0.3\""),plan.replace("\"0.5\"","\"0.3\""))) {
            rejects {QuizFramework().install(invalid,screen)}
        }
        rejects {QuizFramework().install(plan,screen.copy(requiresVisual=true))}
        rejects {QuizFramework().install(plan,screen.copy(sensitive=true))}
    }
    @Test fun noPersistentAnswerCacheAndReuseCanBeDisabled() {
        val engine=QuizFramework();engine.install(plan.replace("\"reuse\":true","\"reuse\":false"),screen)
        engine.executed(nextAction(engine,screen),screen,true)
        engine.executed(nextAction(engine,selected()),selected(),true)
        val changed=screen.copy(nodes=screen.nodes.map {if(it.id=="0.1") it.copy(text="新题") else it})
        assertTrue(engine.next(changed) is QuizFramework.Decision.Analyze)
        assertTrue(QuizFramework().next(screen) is QuizFramework.Decision.Analyze)
    }
    @Test fun explicitQuestionTypeChangeInvalidatesIdenticalControlStructure() {
        val engine=QuizFramework();engine.install(plan,screen)
        engine.executed(nextAction(engine,screen),screen,true)
        engine.executed(nextAction(engine,selected()),selected(),true)
        val changed=screen.copy(nodes=screen.nodes.map {if(it.id=="0.1") it.copy(text="多选：选出所有质数") else it})
        assertTrue(engine.next(changed) is QuizFramework.Decision.Analyze)
    }
    @Test fun insufficientCompactQuestionEvictsRecipeInsteadOfRepeatedlyRequestingIt() {
        val engine=QuizFramework();engine.install(plan,screen)
        engine.executed(nextAction(engine,screen),screen,true)
        engine.executed(nextAction(engine,selected()),selected(),true)
        val next=screen.copy(nodes=screen.nodes.map {if(it.id=="0.1") it.copy(text="新题：请看图") else it})
        val solve=engine.next(next) as QuizFramework.Decision.Solve
        engine.rejectQuestion(solve.question,"NEEDS_ANALYSIS")
        assertTrue(engine.next(next) is QuizFramework.Decision.Analyze)
        engine.analyzed()
        assertTrue(engine.next(next) is QuizFramework.Decision.Analyze)
    }
}
