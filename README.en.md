# Galaxy Settings Tools

[日本語](README.md) · English · [한국어](docs/README.ko.md) · [简体中文](docs/README.zh-CN.md) · [繁體中文](docs/README.zh-TW.md) · [Русский](docs/README.ru.md) · [Português (Brasil)](docs/README.pt-BR.md) · [Bahasa Indonesia](docs/README.id.md) · [Türkçe](docs/README.tr.md) · [Español](docs/README.es.md)

A Vector module that extends Samsung's Settings app.

## Features

- **App audio playback**: Adds a per-app audio playback permission/mute screen under **Sound and vibration**, using the stock app list with Personal/Work profile switching and an **Enable all apps** action to unmute all muted apps at once.
- **Battery health details**: Displays battery health (%), maximum battery capacity (ASOC), effective battery health (`FullCapRep` ÷ initial peak `CAP_MAX` and internal aging factor `batt_capacity_max`), actual full charge capacity (`FullCapRep` + daily range), nominal full charge capacity (`FullCapNom`), cycle count, manufacture date, and first used date in **About phone → Battery information**.
- **Running services memory & scroll fix**: Reconciles System, Apps/Cached, and Free memory totals in Developer options → **Running services** against `/proc/meminfo` and the service list totals, dynamically detects bottom scroll clipping so the list scrolls all the way to the bottom, and provides a direct shortcut from the module UI.
- **Developer animation scales**: Adjusts all three Developer options animation scales in `0.01` steps.
- **Stock Apps list optimization**: Eliminates redundant work when applying filters in the stock **Apps** list, and also optimizes storage size calculation on Android 17+.
- **Navigation, theme, and startup optimizations**: Speeds up gesture/button navigation bar switching (reusing existing notification views when System UI is enabled), coalesces hidden shade layouts and reuses the Edge panel handle during light/dark theme switches, and reduces Settings startup overhead.
- **Crash protection (CrashGuard)**: Automatically pauses hooks for a host that repeatedly crashes right after startup. It ignores background ANRs and resets automatically when the module or host is updated. Tap **Reset crash protection** in the app to immediately re-enable hooks on running hosts.
- **Material 3**: On supported devices, the in-app **Material You** switch instantly toggles between wallpaper-based Dynamic Color (on) and the default blue theme (off).
- **Full-screen license viewer**: Lists the app and its open-source libraries together. Search by name, license, or ID and copy the full license text.

## Requirements

Requires an `arm64-v8a` Samsung Galaxy running Android 15 (API 35) or later and Vector (or another libxposed API 102 manager). The app uses `targetSdk 37`.

- **Android 15 / One UI 7 and Android 16 / One UI 8 (including 8.5)** support the developer animation scale editor, stock Apps filter optimization, battery health details, and Running services memory and scrolling fixes. Settings applies manual light and dark mode changes in the background.
- **Android 17 / One UI 9 or later** also supports storage calculation, per-app audio playback, faster navigation switching, theme transition optimizations in System UI and One UI Home, and faster Settings startup.

To account for differences between devices and firmware versions, the module uses DexKit to resolve hook targets dynamically for each feature and stores the results in a persistent cache. It enables only features for which it can verify the host app's classes, method parameter and return types, and field types.

## Supported languages

The app UI supports **10 locales**:

- English (`en`), 日本語 (`ja`), 한국어 (`ko`), 简体中文 (`zh-CN`), 繁體中文 (`zh-TW`), Русский (`ru`), Português (Brasil) (`pt-BR`), Bahasa Indonesia (`id`), Türkçe (`tr`), and Español (`es`).

By default, the app follows your device language. On Android 13 and later, you can set a per-app language under **Settings → Apps → Galaxy Settings Tools → Language**.

## Setup

Install or update the stable release through [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) or [GitHub Releases](https://github.com/OneUI-Mods/GalaxySettingsTools/releases/latest).

1. Enable this module for **Settings** in Vector and reload the Settings app.
2. To enable notification reuse during navigation bar switching, also enable **System UI** and reload System UI once.
3. To enable Edge panel theme transition optimization, also enable **One UI Home** and reload Home.

When migrating from One UI Home Tweaks, update it to 0.21.279 or later to avoid overlapping Settings hooks. If you also use Edge panel optimization, use 0.21.288 or later. Per-app audio playback states are stored by Android.

## Build and license

Point `GALAXY_SETTINGS_SIGNING_PROPERTIES` to a signing properties file outside the repository (or ignored by Git) and run `./gradlew :app:assembleRelease :app:testDebugUnitTest :app:lintRelease`.

To reduce APK size, release builds use R8 code shrinking and resource shrinking, target only `arm64-v8a`, and include only the 10 supported locales listed above.

Galaxy Settings Tools is distributed under the [MIT License](LICENSE).

## Support development

If this project helps you, consider supporting my work on [GitHub Sponsors](https://github.com/sponsors/ryuya0124).

[![Support development](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
