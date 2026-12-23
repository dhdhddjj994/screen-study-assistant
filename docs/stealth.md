# 无痕模式（Stealth）设计与使用说明

## 使用边界

无痕模式是需要 Root 的实验性悬浮窗。不同机型的行为可能不同，不能保证其他应用检测不到悬浮窗或截图。只有用户主动点击发送后才会向已配置的服务提问。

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

1. 在“开始”页选择无痕模式。切换模式会停止当前助手，选择项和实际运行状态分开显示。
2. 点击“启动无痕助手”。应用收到组件就绪确认后，显示“无痕助手运行中”。若失败，查看开始页保留的错误说明。
3. 点击悬浮球展开面板。先截屏，再点击发送。回复会显示在浮窗和应用内。可在设置中关闭自动复制。
4. 锁屏、停止助手或重新截屏时清除暂存的画面。关闭无痕模式后可启动普通悬浮窗。

## 版本兼容

| Android | trusted overlay | createSurface 符号 | 截屏 |
| --- | --- | --- | --- |
| 10 (29) | 无 | 29 专用 | root screencap |
| 11 (30) | 无 | 30 专用 | root screencap |
| 12–13 | 有 | 12/13 共用 | root screencap |
| 14–16 | 有 | 14–16 共用（metadata 按值） | root screencap |
| 17 (37) | 有 | 17 专用（metadata 改 const 引用；Transaction 析构内联、setLayer 缺失时用 setRelativeLayer 锚点回退） | root screencap |

低于 12 的版本浮层功能正常，但会被截进系统截图。

## 常见问题

若启动时报 `SurfaceComposerClient init failed`，多为 ROM 的 SELinux 禁止了
root（su）域连接 SurfaceFlinger。刷入 `module/` 目录打包的模块可加载
`sepolicy.rule` 放行该连接；如仍失败，请查看 logcat 中 `avc: denied` 与
`SurfaceComposerClient` 的报错行并据此补充规则。

## 路线图

- v0.1（当前）：无痕浮层 + 手动截屏/发送/复制 + App 集成。
- v0.2：流式回答、多轮问答、面板拖拽、截图缩略预览。
- v0.3：Android 17 截屏 API 适配、模块开机自启联动、多机型符号表回归。
