package com.local.screenstudy

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Base64
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.local.screenstudy.agent.ApiProtocol
import com.local.screenstudy.capture.ContentPreparer
import com.local.screenstudy.capture.ProjectionConsentActivity
import com.local.screenstudy.capture.ScreenAccessibilityService
import com.local.screenstudy.capture.RootCapture
import com.local.screenstudy.overlay.AssistantForegroundService
import com.local.screenstudy.ui.StudyTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private val graph get()=(application as StudyApplication).graph
    private var tab by mutableStateOf("home")
    private var resumeTick by mutableIntStateOf(0)
    private var openToolsOnResume=false
    private val notificationPermission=registerForActivityResult(ActivityResultContracts.RequestPermission()) { resumeTick++ }
    private val imagePicker=registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if(uri!=null) importImage(uri) }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(statusBarStyle=SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),navigationBarStyle=SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        handleIntent(intent)
        setContent { StudyTheme { App() } }
    }
    override fun onResume() {
        super.onResume();resumeTick++
        if(openToolsOnResume) {
            openToolsOnResume=false
            window.decorView.post { openOverlayTools() }
        }
    }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent);setIntent(intent);handleIntent(intent) }
    private fun handleIntent(incoming: Intent) {
        tab=incoming.getStringExtra("tab") ?: tab
        if(incoming.getBooleanExtra("open_overlay_tools",false)) {
            openToolsOnResume=true;tab="home";incoming.removeExtra("open_overlay_tools")
        }
        if(incoming.action==Intent.ACTION_SEND) {
            tab="manual"
            if(incoming.type?.startsWith("image/")==true) {
                val uri=if(Build.VERSION.SDK_INT>=33) incoming.getParcelableExtra(Intent.EXTRA_STREAM,Uri::class.java)
                    else @Suppress("DEPRECATION") (incoming.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri)
                if(uri!=null) importImage(uri)
            } else if(incoming.type=="text/plain") incoming.getStringExtra(Intent.EXTRA_TEXT)?.let { text ->
                lifecycleScope.launch { graph.settings.loaded.first { it };graph.submitText(text.take(16001)) }
            }
            incoming.action=null
        }
    }
    private fun openOverlayTools() {
        if(getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked) return
        graph.overlay?.let {it.showTools();moveTaskToBack(true)}
    }
    private fun importImage(uri: Uri) {
        lifecycleScope.launch {
            try { graph.settings.loaded.first { it };graph.submitImage(ContentPreparer.loadImage(this@MainActivity,uri)) }
            catch(e: kotlinx.coroutines.CancellationException) {throw e}
            catch(e: Exception) { graph.report((e as? StudyException)?.userMessage ?: "无法打开图片") }
        }
    }
    private fun permission(action: String, withPackage: Boolean=false) {
        try { startActivity(Intent(action).apply { if(withPackage) data=Uri.parse("package:$packageName") }) }
        catch(_: Exception) { graph.report("无法直接打开，请在系统设置中搜索对应权限") }
    }

    @Composable private fun App() {
        val config by graph.settings.settings.collectAsStateWithLifecycle()
        val loaded by graph.settings.loaded.collectAsStateWithLifecycle()
        val session by graph.state.collectAsStateWithLifecycle()
        var showDisclosure by remember { mutableStateOf(false) }
        val hasConsent=runCatching { config.consentOrigin==ApiProtocol.origin(config.baseUrl) }.getOrDefault(false)
        val pageScroll=key(tab) {rememberScrollState()}
        DisposableEffect(tab) {
            if(tab=="connection") window.addFlags(WindowManager.LayoutParams.FLAG_SECURE) else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            onDispose { window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
        }
        Scaffold(containerColor=MaterialTheme.colorScheme.background,bottomBar={
            NavigationBar(containerColor=MaterialTheme.colorScheme.background) {
                listOf("home" to "开始","connection" to "连接","manual" to "输入","settings" to "设置").forEach { (id,label) ->
                    NavigationBarItem(selected=tab==id,onClick={tab=id},icon={Text(when(id){"home"->"◎";"connection"->"◇";"manual"->"T";else->"☷"})},label={Text(label)})
                }
            }
        }) { padding ->
            Column(Modifier.fillMaxSize().padding(padding).verticalScroll(pageScroll).padding(horizontal=24.dp,vertical=16.dp),verticalArrangement=Arrangement.spacedBy(16.dp)) {
                if(!loaded) { LinearProgressIndicator(Modifier.fillMaxWidth());Text("正在加载配置");return@Column }
                when(tab) {
                    "connection" -> Connection(config)
                    "manual" -> Manual(session)
                    "settings" -> Permissions(config,session)
                    else -> Home(config,session,hasConsent) { showDisclosure=true }
                }
                if(!hasConsent) {
                    OutlinedButton(onClick={showDisclosure=true},modifier=Modifier.fillMaxWidth()) { Text("查看屏幕内容发送说明") }
                }
                if(session.message!="准备就绪" && session.phase!=Phase.COMPLETED) Text(session.message,color=MaterialTheme.colorScheme.onSurfaceVariant)
                if(session.reviewText.isNotBlank() && tab!="manual") {
                    Button(onClick={tab="manual"}) { Text("校对题目") }
                }
                if(session.busy) { LinearProgressIndicator(Modifier.fillMaxWidth());TextButton(onClick={graph.cancel("已暂停")}) {Text(if(session.autoActive) "暂停自动作答" else "取消当前任务")} }
                if(session.automaticMode && session.autoTrace.isNotEmpty()) {
                    Text("本次操作记录 · ${session.autoStep} 步",style=MaterialTheme.typography.labelLarge)
                    session.autoTrace.forEach {Text(it,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)}
                }
                if(session.phase==Phase.COMPLETED && session.answer.isNotEmpty()) {
                    HorizontalDivider()
                    Text("最终答案",style=MaterialTheme.typography.labelLarge,color=MaterialTheme.colorScheme.onSurfaceVariant)
                    SelectionContainer { Text(session.answer,style=MaterialTheme.typography.titleLarge) }
                    Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                        Button(onClick={graph.copyAnswer()},enabled=ApiProtocol.canCopy(session.answer)) {Text("复制答案")}
                        Text(session.copyMessage,style=MaterialTheme.typography.bodySmall)
                    }
                    Text(session.channel,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        if(showDisclosure) AlertDialog(onDismissRequest={showDisclosure=false},title={Text("屏幕内容发送说明")},text={
            Text("手动模式在点击扫描、框选或提交题目时读取画面或文字，发送到 ${runCatching{ApiProtocol.base(config.baseUrl).host}.getOrDefault("配置的 AI 服务")}。\n\n自动模式隐藏悬浮球，在你启用并长按音量加或点击通知中的「开始作答」后，连续读取当前题目应用的画面和控件，由 AI 决定选择、填写、提交答案和翻页。再次长按音量加或点击通知中的「暂停作答」即可暂停。\n\n截图仅在内存处理。手动模式开启自动复制后会覆盖剪切板。运行期间显示常驻通知，可随时停止。")
        },confirmButton={TextButton(onClick={lifecycleScope.launch {graph.settings.save(config.copy(consentOrigin=ApiProtocol.origin(config.baseUrl)));showDisclosure=false}}){Text("同意并继续")}},dismissButton={TextButton(onClick={showDisclosure=false}){Text("暂不开启")}})
    }

    @Composable private fun Heading(kicker: String,title: String) {
        Text(kicker,style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
        Text(title,style=MaterialTheme.typography.headlineSmall,fontWeight=FontWeight.SemiBold)
    }
    @Composable private fun Home(config: AppSettings,session: SessionState,consent: Boolean,disclose: ()->Unit) {
        val tick=resumeTick
        val canOverlay=remember(tick){Settings.canDrawOverlays(this)}
        val needsOverlayPermission=!config.stealthMode && !canOverlay
        Heading(if(config.automaticMode) "自主判断 · 连续作答" else "点按识别 · 只显示答案","屏幕学习助手")
        Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface,RoundedCornerShape(20.dp)).padding(20.dp),verticalArrangement=Arrangement.spacedBy(14.dp)) {
            Text(if(session.running) "● 助手正在运行" else "准备开始",color=MaterialTheme.colorScheme.primary,style=MaterialTheme.typography.labelLarge)
            Text(when{session.paused->"已暂停";session.running->when{config.stealthMode->"无痕助手已启用";config.automaticMode->"自动模式 · 悬浮球已隐藏";else->"悬浮球已启用"};else->"助手未启用"},style=MaterialTheme.typography.headlineSmall)
            Text(when{config.stealthMode->"无痕模式 · 启用后返回题目页面，屏幕出现无痕悬浮球：先截屏，再发送给 AI，答案在浮窗内显示并复制。";config.automaticMode->"回到题目页面，长按音量加 1 秒或点击通知中的「开始作答」。再次长按或点击通知中的「暂停作答」即可暂停，悬浮球始终隐藏。";else->"点击悬浮球识别，答案完成后自动展开并复制。"},color=MaterialTheme.colorScheme.onSurfaceVariant)
            Button(onClick={
                when {
                    !consent -> disclose()
                    !graph.credentials.hasKey(config.baseUrl) -> { tab="connection";graph.report("请先保存 API Key") }
                    needsOverlayPermission -> permission(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,true)
                    session.running -> {if(session.paused) graph.togglePause() else moveTaskToBack(true)}
                    else -> {
                        try { ContextCompat.startForegroundService(this@MainActivity,Intent(this@MainActivity,AssistantForegroundService::class.java));graph.report(when{config.stealthMode->"无痕助手已开启，返回题目页面后使用悬浮球";config.automaticMode->"助手已开启，悬浮球已隐藏；返回题目后长按音量加或通过通知开始";else->"悬浮球已开启，返回题目页面后点击扫描"}) }
                        catch(_: Exception) {graph.report("无法启动助手，请检查后台运行设置")}
                    }
                }
            },modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)) { Text(when{!consent->"阅读说明并启用";needsOverlayPermission->"允许显示悬浮窗";session.paused->"恢复助手";session.running->"返回题目页面";config.stealthMode->"启用无痕助手";else->"启用助手"}) }
        }
        Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface,RoundedCornerShape(20.dp)).padding(18.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween) {
                Text("自动作答",style=MaterialTheme.typography.titleMedium)
                Switch(config.automaticMode,onCheckedChange={graph.setAutomaticMode(it)})
            }
            Text("由 DeepSeek 连续查看页面并执行选择、填写、提交和上下左右翻页。开启后不弹出答案窗口，需要无障碍权限。",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
            Text("手动模式可长按悬浮球进入自动模式；自动模式隐藏悬浮球，可通过此处开关或通知中的工具切回手动。",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.primary)
            if(config.automaticMode) Text("无题可答、反复失败、切换应用或锁屏时暂停。停止原因显示在此页和运行通知中。",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface,RoundedCornerShape(20.dp)).padding(18.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween) {
                Text("无痕模式（实验性）",style=MaterialTheme.typography.titleMedium)
                Switch(config.stealthMode,onCheckedChange={value->lifecycleScope.launch {
                    if(session.running) stopService(Intent(this@MainActivity,AssistantForegroundService::class.java))
                    if(value) graph.setAutomaticMode(false)
                    graph.settings.save(graph.settings.settings.value.copy(stealthMode=value))
                    graph.cancel(if(value) "无痕模式已开启" else "无痕模式已关闭")
                }})
            }
            Text("悬浮窗由 Root 原生进程直接渲染，不经过系统窗口列表，普通应用无法检测；截屏仅走 Root 通道，不触发应用层检测。需要 Root；建议 Android 12+（低于 12 时浮层可能被截进截图）。开启后自动作答不可用。",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(if(config.volumeKeyShortcut) "快捷操作：长按音量加 1 秒开始 / 暂停，需要开启增强识别。" else "音量键快捷操作已关闭，可在设置中开启。",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        if(session.running && !config.stealthMode) OutlinedButton(onClick={openOverlayTools()},modifier=Modifier.fillMaxWidth()) {Text("悬浮球工具")}
        InfoRow("当前模型",config.model)
        InfoRow("图片理解",if(config.visionVerified) "已通过能力测试" else "未验证，使用本地 OCR")
        InfoRow("增强识别",if(ScreenAccessibilityService.current!=null) "已连接" else "未开启")
        if(session.running) Row(horizontalArrangement=Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick={graph.togglePause()}) {Text(if(session.paused) "恢复" else "暂停")}
            TextButton(onClick={stopService(Intent(this@MainActivity,AssistantForegroundService::class.java))}) {Text("停止助手")}
        }
        Text(if(config.automaticMode) "单次最多 200 步 / 45 分钟 · 每步重新判断 · 截图不留存" else "仅在点按后读取屏幕 · 原截图默认不留存",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
    }
    @Composable private fun InfoRow(label: String,value: String) {
        Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(5.dp)) {
            Text(label,style=MaterialTheme.typography.labelLarge,color=MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value,style=MaterialTheme.typography.bodyLarge);HorizontalDivider(Modifier.padding(top=10.dp))
        }
    }

    @Composable private fun Connection(config: AppSettings) {
        var baseUrl by remember { mutableStateOf(config.baseUrl) }
        var model by remember { mutableStateOf(config.model) }
        var secret by remember { mutableStateOf("") }
        var message by remember { mutableStateOf("") }
        var testing by remember { mutableStateOf(false) }
        var models by remember { mutableStateOf(emptyList<String>()) }
        val scope=rememberCoroutineScope()
        fun save(test: Boolean) {
            scope.launch {
                testing=true;message=""
                try {
                    val normalized=ApiProtocol.base(baseUrl).toString().trimEnd('/')
                    if(model.isBlank()) throw StudyException("请输入模型 ID")
                    if(secret.isNotBlank()) withContext(Dispatchers.IO) {graph.credentials.save(normalized,secret)}
                    if(!graph.credentials.hasKey(normalized)) throw StudyException("请输入此服务的 API Key")
                    val old=graph.settings.settings.value
                    val same=old.baseUrl==normalized&&old.model==model.trim()
                    val value=old.copy(baseUrl=normalized,model=model.trim(),visionVerified=if(same&&secret.isBlank()) old.visionVerified else false,
                        consentOrigin=if(ApiProtocol.origin(old.baseUrl)==ApiProtocol.origin(normalized)) old.consentOrigin else "")
                    graph.cancel("连接配置已更新")
                    graph.settings.save(value);secret=""
                    message="已加密保存"
                    if(test) {
                        val key=withContext(Dispatchers.IO) {graph.credentials.read(normalized)}
                        models=try {graph.agent.models(value,key)}
                            catch(e: kotlinx.coroutines.CancellationException) {throw e}
                            catch(_: Exception) {emptyList()}
                        val answer=graph.agent.answer(value,key,"Only return the final answer.","1 + 1 = ?")
                        if(answer.trim()!="2") throw StudyException("接口可访问，但测试题未按要求回答；请检查模型")
                        val bytes=assets.open("vision-probe.png").use{it.readBytes()}
                        val data="data:image/png;base64,"+Base64.encodeToString(bytes,Base64.NO_WRAP)
                        val vision=try { graph.agent.answer(value,key,"Only return the final answer.","Answer the question in the image.",data).trim()=="42" }
                            catch(e: kotlinx.coroutines.CancellationException) {throw e}
                            catch(_: Exception) {false}
                        graph.settings.save(value.copy(visionVerified=vision))
                        message=if(vision) "连接成功 · 文字与图片均通过" else "文字连接成功 · 图片未通过，使用本地 OCR"
                    }
                } catch(e: kotlinx.coroutines.CancellationException) {throw e}
                catch(e: Exception) {message=(e as? StudyException)?.userMessage ?: "保存或测试失败，请检查设置"}
                finally {testing=false}
            }
        }
        Heading("使用自己的 API Key","AI 连接")
        OutlinedTextField(baseUrl,{baseUrl=it},label={Text("HTTPS API 地址")},singleLine=true,modifier=Modifier.fillMaxWidth(),enabled=!testing)
        OutlinedTextField(secret,{secret=it},label={Text(if(runCatching {graph.credentials.hasKey(baseUrl)}.getOrDefault(false)) "已保存 Key，留空保留" else "API Key")},singleLine=true,visualTransformation=PasswordVisualTransformation(),modifier=Modifier.fillMaxWidth(),enabled=!testing)
        OutlinedTextField(model,{model=it},label={Text("模型 ID")},singleLine=true,modifier=Modifier.fillMaxWidth(),enabled=!testing)
        if(models.isNotEmpty()) Text("可用模型：${models.joinToString("、")}",style=MaterialTheme.typography.bodySmall)
        Button(onClick={save(true)},enabled=!testing,modifier=Modifier.fillMaxWidth()) {Text(if(testing) "正在测试…" else "保存并测试连接")}
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick={save(false)},enabled=!testing) {Text("仅保存")}
            TextButton(onClick={scope.launch {graph.cancel();withContext(Dispatchers.IO){graph.credentials.delete(config.baseUrl)};graph.settings.save(config.copy(visionVerified=false));secret="";message="已删除当前服务的 Key"}},enabled=!testing) {Text("删除 Key")}
        }
        if(testing) LinearProgressIndicator(Modifier.fillMaxWidth())
        if(message.isNotEmpty()) Text(message,color=MaterialTheme.colorScheme.primary)
        Text("连接测试发送两道自造题，会消耗少量 API 额度。更换服务地址后需要重新确认内容发送说明。",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
    }

    @Composable private fun Manual(session: SessionState) {
        // A failed scan gets its own editable draft, separate from any unfinished manual input.
        var typed by remember { mutableStateOf("") }
        var draft by remember(session.reviewText) { mutableStateOf(session.reviewText) }
        val reviewing=session.reviewText.isNotBlank()
        val question=if(reviewing) draft else typed
        if(reviewing) {
            Heading(session.channel,"校对题目")
            Text("检查题干、选项和符号，必要时补充图中的条件。重新提交只发送下方文字。")
        } else Heading("输入或导入一张截图","补充题目")
        OutlinedTextField(question,{
            if(reviewing) draft=it.take(16001) else typed=it.take(16001)
        },label={Text("题目内容")},minLines=5,maxLines=12,modifier=Modifier.fillMaxWidth())
        Button(onClick={graph.submitText(question)},enabled=!session.busy&&question.isNotBlank(),modifier=Modifier.fillMaxWidth()) {
            Text(if(reviewing) "重新提交文字" else "获取答案")
        }
        if(reviewing) TextButton(onClick={graph.cancel("已清除校对内容")}) { Text("清除校对内容") }
        OutlinedButton(onClick={imagePicker.launch(arrayOf("image/*"))},enabled=!session.busy,modifier=Modifier.fillMaxWidth()) {Text("导入截图")}
        Text("图片从系统选择器读取，无需授予全部文件访问权限。",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
    }
    @Composable private fun Permissions(config: AppSettings,session: SessionState) {
        val tick=resumeTick
        val projection by graph.projectionActive.collectAsStateWithLifecycle()
        Heading("让识别有备用路径","识别与权限")
        InfoRow("显示悬浮窗",if(config.stealthMode) "无痕模式 · 不使用系统悬浮窗" else if(remember(tick){Settings.canDrawOverlays(this)}) "已允许" else "未允许")
        OutlinedButton(onClick={permission(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,true)},modifier=Modifier.fillMaxWidth(),enabled=!config.stealthMode) {Text("打开悬浮窗设置")}
        InfoRow("增强识别（无障碍）",if(ScreenAccessibilityService.current!=null) "已连接" else "未启用")
        Text("支持截屏与读取控件。自动模式还会执行点击、填写和滑动；长按音量加或点击通知中的「暂停作答」即可暂停。侧载安装时，系统可能要求先允许受限制的设置。",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedButton(onClick={permission(Settings.ACTION_ACCESSIBILITY_SETTINGS)},modifier=Modifier.fillMaxWidth()) {Text("打开增强识别设置")}
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween) {
            Text("长按音量加开始 / 暂停",modifier=Modifier.weight(1f))
            Switch(config.volumeKeyShortcut,onCheckedChange={value->lifecycleScope.launch {
                graph.settings.save(graph.settings.settings.value.copy(volumeKeyShortcut=value))
            }})
        }
        Text("按住音量加 1 秒触发一次，松手后才能再次触发。仅在助手启用、屏幕亮起且已解锁时生效。短按正常调音量；部分手机长按期间会持续调高音量，请触发后松手，也可使用通知栏操作。电源键组合由系统处理。",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        InfoRow("系统屏幕共享",if(projection) "会话有效" else "尚未授权或已结束")
        OutlinedButton(onClick={startActivity(Intent(this,ProjectionConsentActivity::class.java))},modifier=Modifier.fillMaxWidth()) {Text("授权屏幕共享")}
        Text("跨应用扫描请选择整个屏幕；只共享一个应用时，仅能读取所选应用。锁屏或停止共享后需重新授权。",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        Text("识别会自动尝试窗口截图、整屏截图、屏幕共享和可见控件文字；小字与深色页面会按需增强，文字引擎失败时启用内置备用 OCR。",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        RootCaptureControls(this,graph,config,session)
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween) {
            Text("手动模式完成后自动复制",modifier=Modifier.weight(1f))
            Switch(config.autoCopy,onCheckedChange={value->lifecycleScope.launch{graph.settings.save(config.copy(autoCopy=value))}})
        }
        if(Build.VERSION.SDK_INT>=33) OutlinedButton(onClick={notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)},modifier=Modifier.fillMaxWidth()) {Text("允许运行状态通知")}
        OutlinedButton(onClick={permission(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,true)},modifier=Modifier.fillMaxWidth()) {Text("应用信息 / 后台运行设置")}
        Text("iQOO：请在系统设置中核实后台耗电、自启动和悬浮窗。不同 OriginOS 版本入口可能不同。",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        if(session.running) TextButton(onClick={stopService(Intent(this,AssistantForegroundService::class.java))}) {Text("停止助手与屏幕共享")}
        Text("版本 ${BuildConfig.VERSION_NAME} · Android 10+",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
