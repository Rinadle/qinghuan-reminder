# 轻唤 · 安卓原生版（Kotlin APK 工程）

这是与 Web/PWA 版「轻唤」同源极简风格的**真正安卓原生 App 工程**，使用安卓底层能力实现：

- **锁屏必响全屏模拟来电**：采用 `AlarmManager.setExactAndAllowWhileIdle` + `FullScreenIntent` + `setShowWhenLocked` + `setTurnScreenOn`，即使 App 被划掉、手机锁屏休眠，也能准点亮屏响铃并触发真实马达多段震动。
- **离线中文语音轻声播报**：调用安卓原生 `TextToSpeech` 中文语音，响铃时轻声念出提醒事项。
- **3 步极简引导新建 + 全部日常功能**：一句话自然语言识别时间、生活小场景预设、1 小时内秒级倒计时、出门可勾选小清单、灵活周期重复（每天/工作日/每周/每月/每 N 天）、提前 5 分钟预警、自定义来电称呼、夜间免打扰时段与开机自动恢复闹钟。

## 零环境配置：3 分钟云端免费生成 `.apk` 安装包（推荐）

你无需在 Windows 上安装几个 G 的 Android Studio 或 Java SDK，本工程已内置 GitHub Actions 云端自动编译配置（`.github/workflows/build-apk.yml`）：

1. 在 GitHub 上新建一个免费仓库，把整个 `qinghuan-android` 文件夹上传（推送）到仓库根目录。
2. 点击仓库顶部的 **Actions** 标签页 → 选择 **Build QingHuan Android APK**（每次上传会自动触发，也可以点 **Run workflow** 手动触发）。
3. 等待约 2~3 分钟构建变绿后，点击底部 Artifacts 里的 **`qinghuan-android-apk`** 即可下载 `app-debug.apk`。
4. 把 `app-debug.apk` 发到安卓手机微信或文件管理器，直接点击安装即可使用！

> 首次在安卓手机打开后，请允许「通知权限」并在右上角 `···` 设置中点一下「检查安卓精准闹钟权限」，即可享受 100% 锁屏必响体验。
