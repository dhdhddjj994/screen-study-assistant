# 无痕模式（Stealth）设计与使用说明

## 目标

在保持「点按悬浮球 → 截屏 → 发送 AI → 答案显示并复制」的手动流程不变的前提下，
让悬浮窗和截屏动作不被普通应用检测到：

- 悬浮层不注册进 WindowManager，应用层无法枚举、无法通过包名/无障碍服务定位。
- Android 12+ 上图层标记为 trusted overlay，系统截图/录屏管线直接跳过它。
- 截屏只走 root 通道（`screencap`，UID 0），不经过 MediaProjection、无障碍或窗口截图。

## 架构

```
ScreenStudy App（大脑）
  ├─ 设置 / API Key / 模型        ── 原有逻辑，不变
  ├─ StealthBridge                ── 提取二进制 → su 启动守护进程 → 本地 socket
  ├─ RootCapture（screencap）      ── 截屏，root 专用通道
  └─ AgentClient + 剪贴板          ── AI 请求、复制答案
          │ 127.0.0.1 行协议（端口随机 + token 认证）
          ▼
stealth_daemon（C++，root）
  ├─ SurfaceComposerClient 私有 ABI → 无 WindowManager 注册的图层
  ├─ Transaction: setTrustedOverlay / setLayer / setPosition / show
  ├─ EGL + OpenGL ES 3 + stb_truetype（系统 CJK 字体）
  └─ /dev/input 非独占触摸旁听
```

行协议（UTF-8 文本字段用 base64 传输）：

- App → daemon：`AUTH <token>`、`SIZE <w> <h> <density>`、`PHASE <phase>`、
  `MSG <b64>`、`ANSWER <b64>`、`COPY <b64>`、`CLEAR`、`SHOW`、`HIDE`、`QUIT`
- daemon → App：`READY`、`ORB_TAP`、`BTN capture|send|copy|close`、`PANEL_CLOSED`

## 防检测对照

| 检测面 | 普通悬浮窗 | 本实现 |
| --- | --- | --- |
| WindowManager 窗口列表 / getWindows() | 可见 | 无记录 |
| 已安装包 / 无障碍服务 / 悬浮窗权限 | 可扫到 | 浮层与任何包无关 |
| 系统截图 / 录屏画面 | 会入镜 | Android 12+ 不入镜（trusted overlay） |
| Android 14+ 应用级截屏回调 | 可能触发 | root screencap 直采，需真机验证 |
| /proc 进程扫描 | 可见 | hidepid 下普通应用读不到 root 进程，进程名中性化 |
| /dev/input 占用 | — | 非独占读取，不抢事件 |

已知边界：持有 root/内核权限的检测方仍可枚举 SurfaceFlinger 图层；FLAG_SECURE
页面在「安全图层通道」之外的截屏拿不到内容。这是技术上限，不是 bug。

## 构建

**方式一（推荐，无需本地环境）**：直接使用仓库自带的 GitHub Actions
（`.github/workflows/build.yml`）。推送代码后 CI 会自动编译无痕组件并打包 APK，
在 Actions 页面下载 `ScreenStudy-debug-apk` 构件安装即可。

**方式二（本地构建）**：

1. 安装 Android NDK（r26+），设置 `ANDROID_NDK_HOME`。
2. `stealth/build.ps1`（Windows）或 `stealth/build.sh`（Linux/macOS）：
   交叉编译 `stealth_daemon` 到 arm64-v8a 并复制进
   `app/src/main/assets/native/stealth_daemon`。
3. 照常 `gradlew :app:assembleDebug`，二进制会随 APK 发布。

## 使用

1. 手机已 root（Magisk / KernelSU / APatch），并在 root 管理器授权本应用。
2. 设置页开启「无痕模式」。
3. 开始页点「启用无痕助手」，返回题目页面。
4. 点悬浮球展开面板：截屏 → 发送 → 答案滚入聊天区并复制到剪贴板。

悬浮球可以拖动。锁屏自动隐藏，解锁恢复。

## 真机验收清单

1. `dumpsys window windows` 看不到本浮层；`dumpsys SurfaceFlinger --list` 能看到中性图层名（需要 shell/root 才能执行）。
2. 系统截图、录屏、`adb exec-out screencap` 的画面里没有悬浮球。
3. 悬浮窗检测类 App 扫不到浮层、包名、无障碍服务。
4. 目标 App 在浮层下触摸正常（不丢事件）。
5. 截屏 → 发送 → 答案出现在浮层聊天区且剪贴板已更新。
6. 挂机 24 小时无崩溃、无内存异常增长；锁屏/解锁、旋转屏幕正常。

## 版本兼容

| Android | trusted overlay | createSurface 符号 | 截屏 |
| --- | --- | --- | --- |
| 10 (29) | 无 | 29 专用 | root screencap |
| 11 (30) | 无 | 30 专用 | root screencap |
| 12–13 | 有 | 12/13 共用 | root screencap |
| 14–16 | 有 | 14+ 共用 | root screencap（17 起需适配新 ScreenCapture API） |

低于 12 的版本浮层功能正常，但会被截进系统截图。

## 路线图

- v0.1（当前）：无痕浮层 + 手动截屏/发送/复制 + App 集成。
- v0.2：流式回答、多轮问答、面板拖拽、截图缩略预览。
- v0.3：Android 17 截屏 API 适配、模块开机自启联动、多机型符号表回归。
