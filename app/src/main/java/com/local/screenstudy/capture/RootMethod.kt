package com.local.screenstudy.capture

enum class RootMethod(val label: String, val description: String) {
    PNG("PNG 无损截图", "su · UID 0，系统 screencap 编码 PNG"),
    RAW("RAW 原始像素", "su · UID 0，读取像素后在应用内解码；与 PNG 共用系统截图接口"),
    SURFACE("SurfaceControl 安全图层", "Android 10 专用，Root 启动 system UID 1000 辅助进程，可尝试包含 FLAG_SECURE 图层");

    companion object {
        fun from(value: String): RootMethod = entries.firstOrNull { it.name == value } ?: PNG
    }
}
