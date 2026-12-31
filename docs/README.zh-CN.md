# Galaxy Settings Tools

[日本語](../README.md) · [English](../README.en.md) · [한국어](README.ko.md) · 简体中文 · [繁體中文](README.zh-TW.md) · [Русский](README.ru.md) · [Português (Brasil)](README.pt-BR.md) · [Bahasa Indonesia](README.id.md) · [Türkçe](README.tr.md) · [Español](README.es.md)

一款用于扩展三星“设置”应用的 Vector 模块。

## 主要功能

- **按应用管理音频播放**：在 **声音和振动** 中新增按应用允许/静音音频播放的管理界面，沿用原生应用列表，支持个人/工作资料切换，并可通过 **启用所有应用** 一键解除全部静音。
- **电池详细信息**：在 **关于手机 → 电池信息** 中显示电池健康度（%）、电池最大容量（ASOC）、实际电池健康度（`FullCapRep` ÷ 初始峰值 `CAP_MAX` 与内部系数 `batt_capacity_max`）、实际满电容量（`FullCapRep` 及当日范围）、理论满电容量（`FullCapNom`）、循环次数、出厂日期与首次使用日期。
- **正在运行的服务修复**：使开发者选项 **正在运行的服务** 中的系统、应用/缓存与可用内存统计与 `/proc/meminfo` 及列表合计保持一致，自动检测底部裁切以便滚动到底端，并支持从模块界面一键直达。
- **开发者动画缩放**：支持以 `0.01` 为步进微调开发者选项中的三项动画缩放倍率。
- **原生“应用程序”列表优化**：减少筛选确认时的重复处理，并在 Android 17 及以上版本中减轻存储占用统计开销。
- **导航、主题与启动加速**：加速手势/按钮导航栏切换（启用 System UI 时复用既有通知视图），在浅色/深色切换时合并折叠通知栏布局并复用侧屏幕面板把手，同时减轻设置应用的启动开销。
- **崩溃保护（CrashGuard）**：目标宿主启动后若连续崩溃会自动暂停其 Hook（不计入后台 ANR），并在模块或宿主更新后自动重置；在应用内点击 **重置崩溃保护** 可在运行中的宿主上立即恢复 Hook。
- **Material 3**：支持设备可通过应用内 **Material You** 开关在壁纸动态取色与默认蓝色主题间即时切换。
- **全屏许可证查看器**：集中列出本应用与开源库许可证，支持按名称、许可证或 ID 搜索并复制全文。

## 运行环境

需要运行 Android 15（API 35）及以上的 `arm64-v8a` 三星 Galaxy 设备，以及 Vector 等支持 libxposed API 102 的管理器（`targetSdk 37`）。

- **Android 15 / One UI 7 与 Android 16 / One UI 8（含 8.5）**：支持开发者动画倍率微调、原生应用列表筛选优化、电池详细信息以及正在运行的服务内存与滚动修复；在设置中手动切换浅色/深色模式时于后台处理变更。
- **Android 17 / One UI 9 及以上**：除上述功能外，还支持容量统计优化、按应用音频播放、导航切换加速、System UI 与主屏主题切换优化及设置启动轻量化。

为适配不同机型与固件，模块通过 DexKit 为每项功能动态定位 Hook 目标并将结果持久化缓存，仅在宿主类、方法参数/返回值和字段类型验证通过后启用对应功能。

## 支持语言

应用界面支持以下 **10 种语言**：

- English (`en`)、日本語 (`ja`)、한국어 (`ko`)、简体中文 (`zh-CN`)、繁體中文 (`zh-TW`)、Русский (`ru`)、Português (Brasil) (`pt-BR`)、Bahasa Indonesia (`id`)、Türkçe (`tr`)、Español (`es`)

默认跟随系统语言。在 Android 13 及以上系统中，可在 **设置 → 应用 → Galaxy Settings Tools → 语言** 中为本应用单独设置语言。

## 安装与配置

可通过 [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) 或 [GitHub Releases](https://github.com/OneUI-Mods/GalaxySettingsTools/releases/latest) 安装和更新稳定版。

1. 在 Vector 中为 **设置** 启用本模块并重新加载设置应用。
2. 如需启用导航切换的通知复用优化，同时勾选 **System UI** 并在首次启用后重载 System UI。
3. 如需启用侧屏幕面板主题切换优化，同时勾选 **One UI 主屏幕** 并重载主屏幕。

若从 One UI Home Tweaks 迁移，请先将其更新至已分离设置 Hook 的 0.21.279 及以上版本（使用侧屏优化需 0.21.288 及以上）。按应用音频播放状态由 Android 系统保存。

## 构建与许可证

将 `GALAXY_SETTINGS_SIGNING_PROPERTIES` 指向仓库外部（或未被 Git 跟踪）的签名配置文件，运行 `./gradlew :app:assembleRelease :app:testDebugUnitTest :app:lintRelease`。

正式版 APK 通过 R8 代码与资源缩减、仅保留 `arm64-v8a` 以及仅打包上述 10 种语言资源来控制体积。

本应用基于 [MIT License](../LICENSE) 开源。

## 支持开发

如果这个项目对你有帮助，欢迎通过 [GitHub Sponsors](https://github.com/sponsors/ryuya0124) 支持我的开发工作。

[![支持开发](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
