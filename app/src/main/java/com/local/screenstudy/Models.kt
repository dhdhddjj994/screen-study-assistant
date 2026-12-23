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
    val reviewText: String = "",
) {
    val busy: Boolean get() = autoActive || phase in setOf(Phase.CAPTURING, Phase.PREPARING, Phase.REQUESTING)

    fun forReview(reason: String, draft: String): SessionState {
        val hint = when {
            draft.isBlank() -> "图片中未能读出题目，请重新框选或手动输入"
            reason == "未识别到问题" -> "模型没有找到题目，请校对文字或重新框选题干和选项"
            else -> "模型无法确定答案，请检查题干、选项和图中条件是否完整"
        }
        return copy(phase = Phase.FAILED, message = hint, answer = "", copyMessage = "", reviewText = draft)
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
