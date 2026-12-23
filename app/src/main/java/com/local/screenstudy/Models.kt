package com.local.screenstudy

data class AppSettings(
    val baseUrl: String = "https://api.deepseek.com",
    val model: String = "deepseek-flash",
    val visionVerified: Boolean = false,
    val autoCopy: Boolean = true,
    val consentOrigin: String = "",
    val automaticMode: Boolean = false,
    val volumeKeyShortcut: Boolean = true,
    val rootMethod: String = "PNG",
    val rootFirst: Boolean = true,
    val stealthMode: Boolean = false,
)

enum class Phase { IDLE, CAPTURING, CAPTURED, PREPARING, REQUESTING, COMPLETED, NEEDS_PERMISSION, FAILED }

data class SessionState(
    val running: Boolean = false,
    val paused: Boolean = false,
    val phase: Phase = Phase.IDLE,
    val message: String = "准备就绪",
    val answer: String = "",
    val copyMessage: String = "",
    val channel: String = "",
    val automaticMode: Boolean = false,
    val autoActive: Boolean = false,
    val autoStep: Int = 0,
    val autoTrace: List<String> = emptyList(),
) {
    val busy: Boolean get() = autoActive || phase in setOf(Phase.CAPTURING, Phase.PREPARING, Phase.REQUESTING)
}

open class StudyException(val userMessage: String) : Exception(userMessage)

/** Only the most recent request can commit UI or clipboard side effects. */
class RequestGate {
    private var generation = 0L
    @Synchronized fun next(): Long = ++generation
    @Synchronized fun invalidate() { generation++ }
    @Synchronized fun isCurrent(id: Long): Boolean = id == generation
}
