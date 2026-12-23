# 无痕模式（Stealth）设计与使用说明

## 使用边界

无痕模式需要 Root 与 LSPosed（作用域勾选“系统框架”）。不同机型行为可能不同，不能保证其他应用检测不到悬浮窗或截图。只有用户主动触发才会向已配置的服务提问。

## 架构

```
ScreenStudy App（大脑）
  ├─ 设置 / API Key / 模型        ── 原有逻辑，不变
  ├─ StealthBridge               ── su 启动 root 服务 → 抽象本地 socket
  ├─ RootCapture（screencap）      ── 截屏，root 专用通道
  └─ AgentClient + 剪贴板          ── AI 请求、复制答案
          │ 行协议（AUTH token 认证）
          ▼
StealthService（app_process，root）
  ├─ SurfaceControl$Builder + setFlags(0x40)  ── 从第一帧起跳过截图
  ├─ Transaction.setTrustedOverlay(true)      ── Android 12+ 跳过录屏/屏幕捕获
  ├─ setLayerStack / setLayer(2,000,000)      ── 绑定屏幕并置顶
  └─ Surface.lockHardwareCanvas               ── Canvas 绘制状态与答案

TriggerHook（LSPosed，作用域：系统框架）
  └─ PhoneWindowManager 音量键拦截（吞掉音量事件，不出现音量界面）
       音量+ 短按 = 截屏    音量- 短按 = 发送
       音量+ 长按 = 收起/显示   音量- 长按 = 复制
```

答案图层不注册 WindowManager，因此无障碍 `getWindows`、窗口列表等 API 看不到它；`eSkipScreenshot` 与 `trusted overlay` 使普通截图与录屏保留完整底图。

## 使用

1. 在“开始”页选择无痕模式，点击“无痕环境自检”确认 Root、SurfaceControl、防截屏图层与 LSPosed 模块均可用。
2. 在 LSPosed 中启用本应用，作用域勾选“系统框架”，重启后生效（自检会给出提示）。
3. 点击“启动无痕助手”。运行后按音量键操作：音量+ 截屏，音量- 发送；长按音量+ 收起/显示，长按音量- 复制。
4. 锁屏、停止助手或重新截屏时清除暂存的画面。

## 版本兼容

| Android | 跳过截图（eSkipScreenshot） | 跳过录屏（trusted overlay） |
| --- | --- | --- |
| 10–11 | 视 ROM 而定 | 不支持，浮层会出现在录屏中 |
| 12–17 | 是 | 是 |

无痕模式建议使用 Android 12 及以上。

## 常见问题

- 自检中“SurfaceControl 接口不可用”或“防截屏图层创建失败”：多为 ROM 的 SELinux 禁止 root 域连接 SurfaceFlinger。刷入 `module/` 打包的模块可加载 `sepolicy.rule` 放行；如仍失败，请查看 logcat 中 `avc: denied` 行并补充规则。
- 音量键无反应：确认 LSPosed 模块已启用、作用域包含系统框架，且无痕助手运行中。
