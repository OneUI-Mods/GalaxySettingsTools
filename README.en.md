# Galaxy Settings Tools

[日本語](README.md) · English

A Vector module that extends Samsung's Settings app.

## Features

- **App audio playback**: Adds a per-app audio playback permission/mute screen under **Sound and vibration**, using the stock app list with Personal/Work profile switching and an **Enable all apps** action to unmute all muted apps at once.
- **Battery health details**: Displays battery health (%), maximum battery capacity, cycle count, manufacture date, first used date, and estimated full charge capacity in **About phone → Battery information**.
- **Running services memory & scroll fix**: Reconciles System, Apps/Cached, and Free memory totals in Developer options → **Running services** against `/proc/meminfo` and the service list totals, dynamically detects bottom scroll clipping so the list scrolls all the way to the bottom, and provides a direct shortcut from the module UI.
- **Developer animation scales**: Adjusts all three Developer options animation scales in `0.01` steps.
- **Stock Apps list optimization**: Eliminates redundant work when applying filters in the stock **Apps** list, and also optimizes storage size calculation on Android 17+.
- **Navigation, theme, and startup optimizations**: Speeds up gesture/button navigation bar switching (reusing existing notification views when System UI is enabled), coalesces hidden shade layouts and reuses the Edge panel handle during light/dark theme switches, and reduces Settings startup overhead.
- **Crash protection & in-app reset**: Automatically pauses hooks if repeated host crashes occur right after startup. Background ANRs are excluded to prevent false positives, protection resets automatically on version changes, and you can manually clear it at any time via **Reset crash protection** in the app with live recovery on running hosts.

## Requirements

Requires Android 15 (API 35) or later and Vector (or another libxposed API 102 manager).

- **Android 15 / One UI 7 & Android 16 / One UI 8**: Developer animation scale editor, stock Apps filter optimization, battery health details, and Running services memory/scroll fix.
- **Android 17 / One UI 9 or later**: All of the above, plus storage calculation, app audio playback, navigation switching optimization, theme transition optimization, and Settings startup optimization.

## Setup

Each feature verifies the host app's classes, method signatures, and field types before activating.

1. Enable this module for **Settings** in Vector and reload the Settings app.
2. To enable notification reuse during navigation bar switching, also enable **System UI** and reload System UI once.
3. To enable Edge panel theme transition optimization, also enable **One UI Home** and reload Home.

When migrating from One UI Home Tweaks, update One UI Home Tweaks to 0.21.279 or later (0.21.288 or later if you previously used Edge panel optimization). Per-app audio playback states are stored by Android.

## Build

Point `GALAXY_SETTINGS_SIGNING_PROPERTIES` to a signing properties file outside the repository (or ignored by Git) and run `./gradlew :app:assembleRelease :app:testDebugUnitTest :app:lintRelease`.
