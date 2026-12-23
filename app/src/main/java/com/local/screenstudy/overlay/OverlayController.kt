package com.local.screenstudy.overlay

import com.local.screenstudy.displayBounds

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.local.screenstudy.MainActivity
import com.local.screenstudy.Phase
import com.local.screenstudy.SessionState
import com.local.screenstudy.StudyGraph
import com.local.screenstudy.capture.ProjectionConsentActivity
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.min

class OverlayController(private val context: Context, private val graph: StudyGraph) {
    private val manager=context.getSystemService(WindowManager::class.java)
    private val prefs=context.getSharedPreferences("overlay_position",Context.MODE_PRIVATE)
    private val handler=Handler(Looper.getMainLooper())
    private val accent=Color.rgb(255,181,107)
    private val ink=Color.rgb(40,24,13)
    private val text=Color.rgb(241,237,230)
    private val muted=Color.rgb(183,177,167)
    private var added=false
    private var hidden=false
    private var screenVisible=true
    private var panel: View?=null
    private var cropView: View?=null
    private var cropContinuation: CancellableContinuation<Bitmap>?=null
    private var lastPhase: Phase?=null
    private var lastAnswer=""
    private var copyStatus: TextView?=null
    private val orb=TextView(context).apply {
        setTextColor(ink);textSize=14f;gravity=Gravity.CENTER;text="扫描"
        background=round(accent,30);contentDescription="扫描当前屏幕，长按切换自动模式"
        setOnClickListener { graph.onOrbClick() }
        setOnLongClickListener {
            removePanel()
            val automatic=!graph.state.value.automaticMode
            graph.setAutomaticMode(automatic)
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            Toast.makeText(context,if(automatic) "自动模式 · 悬浮球已隐藏，长按音量加或通过通知开始" else "手动模式 · 点击扫描",Toast.LENGTH_SHORT).show()
            true
        }
    }
    private val orbParams=params(dp(52),dp(52)).apply { x=0;y=dp(200) }

    fun show() { if(!added) { updateOrbVisibility();manager.addView(orb,orbParams);added=true;reposition();drag(orb,orbParams,true) } }
    fun reposition() {
        val bounds=manager.displayBounds()
        orbParams.x=if(prefs.getBoolean("right",true)) bounds.width()-dp(60) else dp(8)
        orbParams.y=(prefs.getFloat("vertical",.45f)*bounds.height()).toInt().coerceIn(dp(36),maxOf(dp(36),bounds.height()-dp(110)))
        if(added) runCatching { manager.updateViewLayout(orb,orbParams) }
        removePanel()
    }
    fun setScreenVisible(value: Boolean) { screenVisible=value;if(!value) removePanel();updateOrbVisibility() }
    fun hideForCapture() { hidden=true;orb.visibility=View.INVISIBLE;removePanel() }
    fun restoreAfterCapture() { hidden=false;updateOrbVisibility() }
    private fun updateOrbVisibility(state: SessionState=graph.state.value) {
        orb.visibility=if(!state.automaticMode && !hidden && screenVisible && cropView==null) View.VISIBLE else View.INVISIBLE
    }
    fun render(state: SessionState) {
        updateOrbVisibility(state)
        orb.text=when {state.autoActive -> "暂停";state.busy -> "取消";state.automaticMode -> "自动";else -> "扫描" }
        orb.contentDescription=(when {state.autoActive -> "自动作答运行中，点击暂停";state.busy -> "点击取消当前扫描";state.automaticMode -> "点击开始自动作答";else -> "点击扫描当前屏幕"})+
            if(state.automaticMode) "，长按切换手动模式" else "，长按切换自动模式"
        orb.background=round(if(state.autoActive) Color.rgb(88,58,30) else accent,30).apply {
            if(state.automaticMode) setStroke(dp(2),if(state.autoActive) accent else ink)
        }
        orb.setTextColor(if(state.autoActive) accent else ink)
        if(state.busy) removePanel()
        if(!state.automaticMode && !hidden && screenVisible && cropView==null) {
            if(state.phase==Phase.COMPLETED && (lastPhase!=state.phase || lastAnswer!=state.answer)) showAnswer(state)
            else if(state.phase in setOf(Phase.FAILED,Phase.NEEDS_PERMISSION) && lastPhase!=state.phase) showError(state)
        }
        copyStatus?.text=state.copyMessage
        lastPhase=state.phase;lastAnswer=state.answer
    }
    private fun showAnswer(state: SessionState) {
        val box=panelBox()
        val heading=label("最终答案",12,muted)
        box.addView(heading)
        val scroll=ScrollView(context)
        val answerView=label(state.answer,if(state.answer.length<14) 28 else 18,text).apply { setTextIsSelectable(true);setPadding(0,dp(12),0,dp(12)) }
        scroll.addView(answerView)
        val maxHeight=(manager.displayBounds().height()*.42f).toInt()
        answerView.measure(View.MeasureSpec.makeMeasureSpec(panelWidth()-dp(36),View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED))
        box.addView(scroll,LinearLayout.LayoutParams(-1,min(answerView.measuredHeight,maxHeight)))
        box.addView(row(button("复制",true) { graph.copyAnswer() },button("重扫") { removePanel();graph.scan() },button("收起") { removePanel() }))
        val status=label(state.copyMessage,12,muted);box.addView(status)
        attachPanel(box,heading)
        copyStatus=status
    }
    private fun showError(state: SessionState) {
        val box=panelBox();val heading=label(if(state.phase==Phase.NEEDS_PERMISSION) "需要授权" else "暂时无法回答",14,muted)
        box.addView(heading);box.addView(label(state.message,17,text).apply { setPadding(0,dp(12),0,dp(12)) })
        if(state.phase==Phase.NEEDS_PERMISSION) box.addView(button("授权屏幕共享",true) { removePanel();launch(ProjectionConsentActivity::class.java) })
        if(state.reviewText.isNotBlank()) {
            box.addView(button("校对题目",true) { removePanel();openMain("manual") })
            box.addView(row(button("重新框选") { removePanel();graph.scan(true) },button("收起") { removePanel() }))
        } else {
            box.addView(row(button("手动输入") { removePanel();openMain("manual") },button("收起") { removePanel() }))
        }
        attachPanel(box,heading)
    }
    fun showTools() {
        if(graph.state.value.busy) graph.cancel("已暂停，可在工具中查看状态")
        val box=panelBox();val heading=label("学习助手",15,muted);box.addView(heading)
        val state=graph.state.value
        box.addView(label(state.message,14,text).apply {setPadding(0,dp(8),0,dp(4))})
        if(state.automaticMode) box.addView(label("本次已运行 ${state.autoStep} 步",12,muted))
        box.addView(button(if(state.automaticMode) "切换为手动扫描" else "切换为自动作答",true) { removePanel();graph.setAutomaticMode(!state.automaticMode) })
        if(!state.automaticMode) box.addView(button("框选题目") { removePanel();graph.scan(true) })
        box.addView(button("手动输入 / 导入图片") { removePanel();openMain("manual") })
        box.addView(button("授权屏幕共享") { removePanel();launch(ProjectionConsentActivity::class.java) })
        box.addView(button(if(graph.state.value.paused) "恢复" else "暂停") { graph.togglePause();removePanel() })
        box.addView(row(button("设置") { removePanel();openMain("settings") },button("停止") { context.stopService(Intent(context,AssistantForegroundService::class.java)) },button("收起") { removePanel() }))
        attachPanel(box,heading)
    }
    fun shortcutFeedback() { orb.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS) }
    private fun openMain(tab: String) { context.startActivity(Intent(context,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra("tab",tab)) }
    private fun launch(type: Class<*>) { context.startActivity(Intent(context,type).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    private fun attachPanel(box: LinearLayout, handle: View) {
        removePanel();panel=box
        val bounds=manager.displayBounds()
        val p=params(panelWidth(),WindowManager.LayoutParams.WRAP_CONTENT).apply { x=(bounds.width()-width)/2;y=maxOf(dp(40),min(orbParams.y,bounds.height()-dp(390))) }
        manager.addView(box,p);drag(handle,p,false,box)
    }
    private fun panelBox()=LinearLayout(context).apply { orientation=LinearLayout.VERTICAL;setPadding(dp(18),dp(14),dp(18),dp(14));background=round(Color.rgb(43,40,36),20);elevation=dp(8).toFloat() }
    private fun panelWidth()=min(dp(340),manager.displayBounds().width()-dp(24))
    private fun label(value: String,size: Int,color: Int)=TextView(context).apply { text=value;textSize=size.toFloat();setTextColor(color);setLineSpacing(dp(3).toFloat(),1f) }
    private fun button(value: String,primary: Boolean=false,action: ()->Unit)=Button(context).apply {
        text=value;textSize=14f;isAllCaps=false;minHeight=dp(48);minimumWidth=0;setPadding(dp(10),0,dp(10),0)
        setTextColor(if(primary) ink else this@OverlayController.text);background=round(if(primary) accent else Color.rgb(56,53,49),12)
        layoutParams=LinearLayout.LayoutParams(-1,dp(48)).apply { topMargin=dp(8) }
        setOnClickListener { action() }
    }
    private fun row(vararg buttons: Button)=LinearLayout(context).apply {
        orientation=LinearLayout.HORIZONTAL
        buttons.forEachIndexed { index,button -> addView(button,LinearLayout.LayoutParams(0,dp(48),1f).apply { topMargin=dp(8);if(index>0) marginStart=dp(6) }) }
    }
    private fun round(color: Int,radius: Int)=GradientDrawable().apply { setColor(color);cornerRadius=dp(radius).toFloat() }
    private fun params(width: Int,height: Int)=WindowManager.LayoutParams(width,height,WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,PixelFormat.TRANSLUCENT).apply { gravity=Gravity.TOP or Gravity.START }
    private fun dp(value: Int)=(resourcesDensity()*value+.5f).toInt()
    private fun resourcesDensity()=context.resources.displayMetrics.density
    private fun removePanel() { panel?.let { runCatching { manager.removeView(it) } };panel=null;copyStatus=null }

    private fun drag(handle: View,p: WindowManager.LayoutParams,snap: Boolean,target: View=handle) {
        var x=0f;var y=0f;var originalX=0;var originalY=0;var moving=false;var longPressed=false
        val longPress=Runnable { if(!moving) { longPressed=true;handle.performLongClick() } }
        handle.setOnTouchListener { _,event ->
            when(event.actionMasked) {
                MotionEvent.ACTION_DOWN -> { x=event.rawX;y=event.rawY;originalX=p.x;originalY=p.y;moving=false;longPressed=false;handler.postDelayed(longPress,500);true }
                MotionEvent.ACTION_MOVE -> {
                    if(abs(event.rawX-x)>dp(8)||abs(event.rawY-y)>dp(8)) { moving=true;handler.removeCallbacks(longPress) }
                    if(moving) {
                        val bounds=manager.displayBounds()
                        p.x=(originalX+event.rawX-x).toInt().coerceIn(0,maxOf(0,bounds.width()-target.width))
                        p.y=(originalY+event.rawY-y).toInt().coerceIn(0,maxOf(0,bounds.height()-target.height-dp(32)))
                        runCatching { manager.updateViewLayout(target,p) }
                    };true
                }
                MotionEvent.ACTION_UP -> {
                    handler.removeCallbacks(longPress)
                    if(moving&&snap) {
                        val bounds=manager.displayBounds();val right=p.x+dp(26)>bounds.width()/2
                        p.x=if(right) bounds.width()-dp(60) else dp(8)
                        prefs.edit().putBoolean("right",right).putFloat("vertical",p.y.toFloat()/bounds.height()).apply()
                        runCatching { manager.updateViewLayout(target,p) }
                    } else if(!moving&&!longPressed) handle.performClick()
                    true
                }
                MotionEvent.ACTION_CANCEL -> { handler.removeCallbacks(longPress);true }
                else -> false
            }
        }
    }
    suspend fun selectRegion(bitmap: Bitmap): Bitmap = suspendCancellableCoroutine { cont ->
        cancelSelection();cropContinuation=cont;orb.visibility=View.INVISIBLE
        val root=FrameLayout(context);cropView=root
        var region: Rect?=null
        val confirm=button("识别选区",true) {
            val r=region ?: return@button
            if(cont.isActive) {
                val selected=Bitmap.createBitmap(bitmap,r.left,r.top,r.width(),r.height())
                cropContinuation=null;removeCrop();cont.resume(selected) { _,value,_ -> if(value !== bitmap) value.recycle() }
            }
        }.apply { isEnabled=false;alpha=.5f }
        val selection=RegionSelectionView(context,bitmap) { region=it;confirm.isEnabled=it!=null;confirm.alpha=if(it!=null) 1f else .5f }
        root.addView(selection,FrameLayout.LayoutParams(-1,-1))
        root.addView(label("拖动框选题目",16,accent).apply {setPadding(dp(16),dp(16),dp(16),dp(16));setBackgroundColor(Color.rgb(20,20,20))},FrameLayout.LayoutParams(-1,dp(56),Gravity.TOP))
        val controls=row(button("取消") { graph.cancel() },confirm)
        controls.setPadding(dp(16),dp(8),dp(16),dp(16));controls.setBackgroundColor(Color.rgb(20,20,20))
        root.addView(controls,FrameLayout.LayoutParams(-1,dp(80),Gravity.BOTTOM))
        manager.addView(root,params(-1,-1))
        cont.invokeOnCancellation { handler.post { if(cropContinuation === cont) { cropContinuation=null;removeCrop() } } }
    }
    private fun removeCrop() { cropView?.let { runCatching { manager.removeView(it) } };cropView=null;restoreAfterCapture() }
    fun cancelSelection() { val previous=cropContinuation;cropContinuation=null;previous?.cancel();removeCrop() }
    fun destroy() { cancelSelection();removePanel();handler.removeCallbacksAndMessages(null);if(added) runCatching { manager.removeView(orb) };added=false }
}
