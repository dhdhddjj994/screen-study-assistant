# ScreenStudy · 屏幕学习助手

Android 10 及以上的手动问答工具，当前版本 0.6.4。可使用 DeepSeek 或兼容 Chat Completions 的 HTTPS 服务。仓库不含可用的 API Key。

## 使用

1. 在 GitHub Actions 成功的 build-apk 任务中下载 ScreenStudy-debug-apk，解压并安装 app-debug.apk。也可按下文自行构建。
2. 在“连接”页填写 API 地址、模型 ID 和自己的 API Key。连接测试会发送自造样例，可能产生费用。
3. 确认发送说明。在“输入”页可直接输入题目或导入截图。需要跨应用扫描时，在“开始”页启动助手。
4. 普通悬浮球点按扫描，再点取消。长按打开工具，可框选题目、打开输入页或授权系统屏幕共享。开启增强识别和快捷键后，长按音量加可开始或取消一次扫描。
5. 切换模式会停止当前助手。无痕模式需要 Root 与 LSPosed，选择模式后再点击“启动无痕助手”，随后用音量键操作：音量+ 截屏、音量- 发送、长按音量+ 收起、长按音量- 复制。应用会分别显示等待启动、正在启动、运行或启动失败的具体信息。详见[模式说明](docs/stealth.md)。

## 请求和回复

每次手动提问使用固定问句“答案是什么？”。文字题附上本次输入或本地识别出的文字。图片能力测试通过时可直接附图。图片接口返回 400 或 422 时，应用改用本地 OCR 文字。模型返回的正常回复保留原文、空格和换行，在应用内和已启动的悬浮窗显示。自动复制可在设置中关闭。

普通模式可使用系统屏幕共享、无障碍截图或可见控件文字，Root 截图为可选通道。文字识别使用 ML Kit，按需增强或分区放大，必要时使用 Tesseract。详情见[识别方案](docs/capture-research.txt)。

## 权限和隐私

- 每次扫描由用户主动触发。无障碍服务用于截图、读取可见文字和可选的音量快捷键，不代替用户点击或填写页面。
- 截图只在内存中处理。发给所选服务的图片或文字可能包含个人信息，建议仅框选题目。服务商按其政策处理请求。
- 密钥通过 Android Keystore 保护。更换服务地址后检查授权和连接。运行通知可暂停或停止助手。
- 普通悬浮窗需要系统授权。其他应用可能察觉遮挡或限制悬浮窗。实验性模式也不能保证不可检测。

## 从源码构建

使用 Android Studio 打开项目，或准备以下环境后使用 Gradle Wrapper：

- JDK 21（已验证）。
- Android SDK Platform 35 和对应构建工具；最低运行版本为 Android 10 / API 29。
- Gradle 8.11.1、Android Gradle Plugin 8.9.2、Kotlin 2.1.20，由项目配置管理。
- 首次构建需联网下载 Gradle 和 Maven 依赖；独立 OCR 的 AAR 与语言模型已固定版本并纳入仓库。

在本机的 `local.properties` 中设置 `sdk.dir`，或使用 `ANDROID_HOME`。不要提交本机路径、密钥或签名文件。

Windows PowerShell：

```powershell
.\build.ps1 -JdkPath '你的 JDK 21 目录'
```

脚本执行完整构建、单元测试、lint 和测试 APK 构建，成功后将本地产物放入 `dist/`，该目录不会进入仓库。

Linux / macOS 或其他已配置 JDK 的环境：

```sh
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug :app:assembleDebugAndroidTest
```

主 APK 输出到 `app/build/outputs/apk/debug/app-debug.apk`；这是本地开发签名包。发布渠道的签名、应用商店审核与安装包分发不在本仓库范围内。

中文 Windows 路径保留 `file.encoding=COMPAT` 配置。若发现增量 DEX 产物滞后，请先运行 `clean` 再构建；PowerShell 脚本已包含此步骤。

## 测试

单元测试覆盖提问格式、原文返回、模式状态、网络异常、识别排序与按键行为。真机检查项目见[测试说明](docs/testing.txt)。
