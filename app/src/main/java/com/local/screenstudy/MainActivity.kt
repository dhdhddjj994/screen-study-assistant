package com.local.screenstudy

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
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
import com.local.screenstudy.stealth.StealthService
import com.local.screenstudy.stealth.TriggerHook
import com.local.screenstudy.ui.StudyTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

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

    private suspend fun hookPing(): Boolean {
        val deferred = CompletableDeferred<Boolean>()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if(intent.action == TriggerHook.ACTION_PONG) deferred.complete(true)
            }
        }
        val filter = IntentFilter(TriggerHook.ACTION_PONG)
        if(Build.VERSION.SDK_INT >= 33) registerReceiver(receiver,filter,TriggerHook.EVENT_PERMISSION,null,Context.RECEIVER_EXPORTED)
        else registerReceiver(receiver,filter,TriggerHook.EVENT_PERMISSION,null)
        return try {
            sendBroadcast(Intent(TriggerHook.ACTION_PING).setPackage("android"))
            withTimeoutOrNull(2500) { deferred.await() } ?: false
        } catch(_: Exception) { false }
        finally { runCatching { unregisterReceiver(receiver) } }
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
                if(session.message!="准备就绪" && session.phase!=Phase.COMPLETED && (tab!="home" || session.running)) Text(session.message,color=MaterialTheme.colorScheme.onSurfaceVariant)
                if(session.busy) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    TextButton(onClick={graph.cancel()}) { Text("取消当前任务") }
                }
                if(session.phase==Phase.COMPLETED && session.answer.isNotEmpty()) {
                    HorizontalDivider()
                    Text("AI 回复",style=MaterialTheme.typography.labelLarge,color=MaterialTheme.colorScheme.onSurfaceVariant)
                    SelectionContainer { Text(session.answer,style=MaterialTheme.typography.titleLarge) }
                    Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                        Button(onClick={graph.copyAnswer()},enabled=session.answer.isNotBlank()) {Text("复制答案")}
                        Text(session.copyMessage,style=MaterialTheme.typography.bodySmall)
                    }
                    Text(session.channel,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        if(showDisclosure) AlertDialog(onDismissRequest={showDisclosure=false},title={Text("屏幕内容发送说明")},text={
            Text("你点击扫描、框选或提交题目时，应用读取画面或文字，发送到 ${runCatching{ApiProtocol.base(config.baseUrl).host}.getOrDefault("配置的 AI 服务")}。\n\n截图仅在内存处理。开启自动复制后会覆盖剪贴板。运行期间显示常驻通知，可随时停止。")
        },confirmButton={TextButton(onClick={lifecycleScope.launch {graph.settings.update { it.copy(consentOrigin=ApiProtocol.origin(config.baseUrl)) };showDisclosure=false}}){Text("同意并继续")}},dismissButton={TextButton(onClick={showDisclosure=false}){Text("暂不开启")}})
    }

    @Composable private fun Heading(kicker: String,title: String) {
        Text(kicker,style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
        Text(title,style=MaterialTheme.typography.headlineSmall,fontWeight=FontWeight.SemiBold)
    }
    @Composable private fun Home(config: AppSettings,session: SessionState,consent: Boolean,disclose: ()->Unit) {
        val tick=resumeTick
        val canOverlay=remember(tick){Settings.canDrawOverlays(this)}
        val needsOverlayPermission=!config.stealthMode && !canOverlay
        val starting=session.status==AssistantStatus.STARTING
        var switching by remember { mutableStateOf(false) }
        Heading("手动问答","屏幕学习助手")
        Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface,RoundedCornerShape(20.dp)).padding(20.dp),verticalArrangement=Arrangement.spacedBy(14.dp)) {
            Text(session.assistantTitle(config.stealthMode),style=MaterialTheme.typography.headlineSmall)
            Text(if(config.stealthMode) "启动后：音量+ 截屏 · 音量- 发送 · 长按音量+ 收起 · 长按音量- 复制。"
                else "点悬浮球扫描一次，长按打开工具。",color=MaterialTheme.colorScheme.onSurfaceVariant)
            if(!session.running && session.phase!=Phase.COMPLETED && session.message!="准备就绪") Text(session.message,color=MaterialTheme.colorScheme.primary)
            Button(onClick={
                when {
                    !consent -> disclose()
                    !graph.credentials.hasKey(config.baseUrl) -> { tab="connection";graph.report("请先保存 API Key") }
                    needsOverlayPermission -> permission(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,true)
                    session.running -> {if(session.paused) graph.togglePause() else moveTaskToBack(true)}
                    else -> {
                        try {
                            ContextCompat.startForegroundService(this@MainActivity,Intent(this@MainActivity,AssistantForegroundService::class.java))
                        }
                        catch(_: Exception) {graph.report("无法启动助手，请检查后台运行设置")}
                    }
                }
            },enabled=!starting && !switching && !session.busy, modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)) {
                Text(when {
                    starting -> "正在启动…"
                    !consent -> "阅读发送说明"
                    !graph.credentials.hasKey(config.baseUrl) -> "配置连接"
                    needsOverlayPermission -> "允许显示悬浮窗"
                    session.paused -> "恢复助手"
                    session.running -> "返回题目页面"
                    config.stealthMode -> "启动无痕助手"
                    else -> "启动助手"
                })
            }
            if(session.running || starting) {
                Row(horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                    if(session.running) OutlinedButton(onClick={graph.togglePause()}) {Text(if(session.paused) "恢复" else "暂停")}
                    TextButton(onClick={stopService(Intent(this@MainActivity,AssistantForegroundService::class.java))}) {Text("停止助手")}
                }
            }
        }
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween) {
            Text("无痕模式（实验性）",style=MaterialTheme.typography.titleMedium)
            Switch(config.stealthMode,enabled=!starting && !switching && !session.busy,onCheckedChange={value->
                switching=true
                lifecycleScope.launch {
                    try {
                        if(session.running) stopService(Intent(this@MainActivity,AssistantForegroundService::class.java))
                        graph.settings.update { it.copy(stealthMode=value) }
                        graph.cancel(if(value) "已选择无痕模式，请点击启动" else "已选择普通模式，请点击启动")
                    } catch(_: java.io.IOException) { graph.report("保存模式失败，请重试") }
                    finally { switching=false }
                }
            })
        }
        Text("切换模式会停止当前助手。无痕模式需要 Root 与 LSPosed（勾选系统框架），答案图层不会出现在普通截图与录屏中。",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        if(config.stealthMode) {
            var checking by remember { mutableStateOf(false) }
            var checkResult by remember { mutableStateOf("") }
            OutlinedButton(
                onClick={
                    if(!checking) {
                        checking=true;checkResult=""
                        lifecycleScope.launch {
                            val lines=mutableListOf<String>()
                            lines += withContext(Dispatchers.IO) { StealthService.check(this@MainActivity) }
                            lines += if(hookPing()) "LSPosed 模块：已加载" else "LSPosed 模块：未检测到（在 LSPosed 中启用本应用并勾选系统框架）"
                            checkResult=lines.joinToString("\n")
                            checking=false
                        }
                    }
                },
                enabled=!checking,
                modifier=Modifier.fillMaxWidth()
            ) { Text(if(checking) "正在自检…" else "无痕环境自检") }
            if(checkResult.isNotBlank()) Text(checkResult,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if(session.status==AssistantStatus.OVERLAY) OutlinedButton(onClick={openOverlayTools()},modifier=Modifier.fillMaxWidth()) {Text("悬浮球工具")}
        InfoRow("当前模型",config.model)
        InfoRow("图片理解",if(config.visionVerified) "已通过能力测试" else "未验证，使用本地 OCR")
        if(!config.stealthMode) InfoRow("增强识别（可选）",if(ScreenAccessibilityService.current!=null) "已连接" else "未开启")
        Text("每次手动提问，原样显示 AI 回复。",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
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
        var question by remember {mutableStateOf("")}
        Heading("输入或导入一张截图","手动提问")
        OutlinedTextField(question,{question=it.take(16001)},label={Text("题目内容")},minLines=5,maxLines=10,modifier=Modifier.fillMaxWidth())
        Button(onClick={graph.submitText(question)},enabled=!session.busy&&question.isNotBlank(),modifier=Modifier.fillMaxWidth()) {Text("发送给 AI")}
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
        Text("仅在主动扫描时截屏或读取可见文字。侧载安装时，系统可能要求先允许受限制的设置。",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedButton(onClick={permission(Settings.ACTION_ACCESSIBILITY_SETTINGS)},modifier=Modifier.fillMaxWidth()) {Text("打开增强识别设置")}
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween) {
            Text("普通模式长按音量加扫描 / 取消（无痕模式按键由 LSPosed 处理）",modifier=Modifier.weight(1f))
            Switch(config.volumeKeyShortcut,enabled=!config.stealthMode,onCheckedChange={value->lifecycleScope.launch {
                graph.settings.update { it.copy(volumeKeyShortcut=value) }
            }})
        }
        Text("按住音量加 1 秒触发一次，松手后才能再次触发。仅在助手启用、屏幕亮起且已解锁时生效。短按正常调音量；部分手机长按期间会持续调高音量，请触发后松手，也可使用通知栏操作。电源键组合由系统处理。",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        InfoRow("系统屏幕共享",if(projection) "会话有效" else "尚未授权或已结束")
        OutlinedButton(onClick={startActivity(Intent(this,ProjectionConsentActivity::class.java))},modifier=Modifier.fillMaxWidth()) {Text("授权屏幕共享")}
        Text("跨应用扫描请选择整个屏幕；只共享一个应用时，仅能读取所选应用。锁屏或停止共享后需重新授权。",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        Text("识别会自动尝试窗口截图、整屏截图、屏幕共享和可见控件文字；小字与深色页面会按需增强，文字引擎失败时启用内置备用 OCR。",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        RootCaptureControls(this,graph,config,session)
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween) {
            Text("自动复制 AI 回复",modifier=Modifier.weight(1f))
            Switch(config.autoCopy,onCheckedChange={value->lifecycleScope.launch{graph.settings.update { it.copy(autoCopy=value) }}})
        }
        if(Build.VERSION.SDK_INT>=33) OutlinedButton(onClick={notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)},modifier=Modifier.fillMaxWidth()) {Text("允许运行状态通知")}
        OutlinedButton(onClick={permission(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,true)},modifier=Modifier.fillMaxWidth()) {Text("应用信息 / 后台运行设置")}
        Text("iQOO：请在系统设置中核实后台耗电、自启动和悬浮窗。不同 OriginOS 版本入口可能不同。",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        if(session.running) TextButton(onClick={stopService(Intent(this,AssistantForegroundService::class.java))}) {Text("停止助手与屏幕共享")}
        Text("版本 ${BuildConfig.VERSION_NAME} · Android 10+",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
