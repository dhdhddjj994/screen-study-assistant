package com.local.screenstudy

data class AppSettings(
    val baseUrl: String = "https://api.deepseek.com",
    val model: String = "deepseek-flash",
    val visionVerified: Boolean = false,
    val autoCopy: Boolean = true,
    val consentOrigin: String = "",
    val volumeKeyShortcut: Boolean = true,
    val rootMethod: String = "PNG",
    val rootFirst: Boolean = true,
    val stealthMode: Boolean = false,
)

enum class Phase { IDLE, CAPTURING, CAPTURED, PREPARING, REQUESTING, COMPLETED, NEEDS_PERMISSION, FAILED }

enum class AssistantStatus { STOPPED, STARTING, OVERLAY, NATIVE }

data class SessionState(
    val status: AssistantStatus = AssistantStatus.STOPPED,
    val paused: Boolean = false,
    val phase: Phase = Phase.IDLE,
    val message: String = "准备就绪",
    val answer: String = "",
    val copyMessage: String = "",
    val channel: String = "",
) {
    val running: Boolean get() = status == AssistantStatus.OVERLAY || status == AssistantStatus.NATIVE
    val busy: Boolean get() = phase in setOf(Phase.CAPTURING, Phase.PREPARING, Phase.REQUESTING)

    fun assistantTitle(stealthSelected: Boolean): String = when {
        paused && running -> "助手已暂停"
        status == AssistantStatus.STARTING -> "助手启动中…"
        status == AssistantStatus.NATIVE -> "无痕助手运行中"
        status == AssistantStatus.OVERLAY -> "普通悬浮窗运行中"
        stealthSelected -> "已选无痕模式，等待启动"
        else -> "普通悬浮窗，等待启动"
    }
}

open class StudyException(val userMessage: String) : Exception(userMessage)

/** Only the most recent request can commit UI or clipboard side effects. */
class RequestGate {
    private var generation = 0L
    @Synchronized fun next(): Long = ++generation
    @Synchronized fun invalidate() { generation++ }
    @Synchronized fun isCurrent(id: Long): Boolean = id == generation
}
