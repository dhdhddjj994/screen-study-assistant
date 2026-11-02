package com.local.screenstudy

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import com.local.screenstudy.capture.RootCapture
import com.local.screenstudy.capture.RootMethod
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private data class CapturePreview(val method: RootMethod, val summary: String, val bitmap: Bitmap?)

@Composable
internal fun RootCaptureControls(activity: Activity, graph: StudyGraph, config: AppSettings, session: SessionState) {
    val scope=rememberCoroutineScope()
    val status by RootCapture.status.collectAsState()
    val detail by RootCapture.detail.collectAsState()
    var busy by remember {mutableStateOf(false)}
    var previews by remember {mutableStateOf<List<CapturePreview>>(emptyList())}
    var showPreview by remember {mutableStateOf(false)}
    val selected=RootMethod.from(config.rootMethod)
    val ownedPreviews=previews
    DisposableEffect(ownedPreviews) {onDispose {ownedPreviews.forEach {it.bitmap?.recycle()}}}

    Text("Root 截图方式",style=MaterialTheme.typography.titleLarge)
    Text("$status${if(detail.isNotBlank()) "\n$detail" else ""}",style=MaterialTheme.typography.bodySmall)
    RootMethod.entries.forEach {method ->
        val enabled=!busy && !session.busy && (method!=RootMethod.SURFACE || Build.VERSION.SDK_INT==29)
        Row(Modifier.fillMaxWidth().clickable(enabled=enabled) {
            scope.launch {graph.settings.save(graph.settings.settings.value.copy(rootMethod=method.name));RootCapture.retry()}
        },verticalAlignment=Alignment.CenterVertically) {
            RadioButton(selected==method,onClick=null,enabled=enabled)
            Column(Modifier.padding(start=12.dp).weight(1f)) {
                Text(method.label)
                Text(method.description,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
        Text("识别时优先使用所选 Root 方式",Modifier.weight(1f))
        Switch(config.rootFirst,enabled=!busy && !session.busy,onCheckedChange={value ->
            scope.launch {graph.settings.save(graph.settings.settings.value.copy(rootFirst=value))}
        })
    }
    Text("某个通道报告受保护或失败时，继续尝试其他通道。SurfaceControl 在 Android 10 上尝试包含安全图层；硬件保护视频仍可能没有画面。",style=MaterialTheme.typography.bodySmall)
    OutlinedButton(enabled=!busy && !session.busy,onClick={
        scope.launch {
            busy=true
            try {RootCapture.retry();RootCapture.capture(true,selected,activity)?.recycle()}
            finally {busy=false}
        }
    },modifier=Modifier.fillMaxWidth()) {Text(if(busy) "正在截图…" else "检测所选方式")}

    fun preview(all: Boolean) {
        scope.launch {
            busy=true
            val captured=mutableListOf<CapturePreview>()
            var transferred=false
            try {
                showPreview=false;previews=emptyList()
                activity.moveTaskToBack(true)
                delay(3000)
                graph.overlay?.hideForCapture()
                delay(180)
                val methods=if(all) RootMethod.entries.filter {it!=RootMethod.SURFACE || Build.VERSION.SDK_INT==29} else listOf(selected)
                for(method in methods) {
                    RootCapture.retry()
                    val bitmap=RootCapture.capture(true,method,activity)
                    captured.add(CapturePreview(method,RootCapture.detail.value,bitmap))
                }
                previews=captured.toList();transferred=true;showPreview=true
                activity.startActivity(Intent(activity,MainActivity::class.java).putExtra("tab","settings")
                    .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            } finally {
                if(!transferred) captured.forEach {it.bitmap?.recycle()}
                graph.overlay?.restoreAfterCapture();busy=false
            }
        }
    }
    Button(onClick={preview(false)},enabled=!busy && !session.busy,modifier=Modifier.fillMaxWidth()) {Text("3 秒后截屏预览")}
    OutlinedButton(onClick={preview(true)},enabled=!busy && !session.busy,modifier=Modifier.fillMaxWidth()) {Text("3 秒后对比三种方式")}
    Text("先打开目标学习页面，再回到这里点击。助手会退到后台，3 秒后截屏并返回预览；对比按顺序采集，请保持页面静止。图片仅留在本次预览内存中，不调用 AI，也不写入相册。",style=MaterialTheme.typography.bodySmall)
    if(showPreview) AlertDialog(onDismissRequest={showPreview=false;previews=emptyList()},
        title={Text("Root 截图预览")},text={
            Column(Modifier.fillMaxWidth().heightIn(max=520.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                previews.forEach {item ->
                    Text(item.summary,style=MaterialTheme.typography.bodySmall)
                    item.bitmap?.let {Image(it.asImageBitmap(),item.method.label,Modifier.fillMaxWidth().heightIn(max=360.dp))}
                }
            }
        },confirmButton={TextButton(onClick={showPreview=false;previews=emptyList()}) {Text("关闭并清除预览")}})
}
