package net.ryuya_dev.galaxysettingstools

import android.app.Application
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Looper
import net.ryuya_dev.galaxysettingstools.compat.DexFeatureCache
import java.util.WeakHashMap

internal object NavigationOverlayNotifications {
    fun install(app: Application, loader: ClassLoader): Boolean = runCatching {
        val controller = loader.loadClass("com.android.systemui.statusbar.phone.ConfigurationControllerImpl")
        val notifications = loader.loadClass(
            "com.android.systemui.statusbar.notification.collection.coordinator.ViewConfigCoordinator"
        )
        val context = controller.getDeclaredField("context").apply { isAccessible = true }
        val lastConfig = controller.getDeclaredField("lastConfig").apply { isAccessible = true }
        val configurationChanged = controller.getDeclaredMethod("onConfigurationChanged", Configuration::class.java)
        val notificationThemeChanged = notifications.getDeclaredMethod("onThemeChanged")
        check(Context::class.java.isAssignableFrom(context.type) && lastConfig.type == Configuration::class.java)
        check(configurationChanged.returnType == Void.TYPE && notificationThemeChanged.returnType == Void.TYPE)
        val assets = NavigationOverlayAssets(loader)
        val initialPaths = assets.paths(app)
        val previousPaths = WeakHashMap<Any, List<String>>()
        var fragments: NavigationFragmentReload? = null
        var nightNavigation: NightModeNavigationRefresh? = null
        var nightMode: NightModeTransitionHooks? = null
        var shade: NightModeShadeRendering? = null
        DexFeatureCache.withLazyBridge(app.applicationInfo.sourceDir) {
            fragments = NavigationFragmentReload.install(app, loader)
            nightNavigation = NightModeNavigationRefresh.install(loader)
            nightMode = NightModeTransitionHooks.install(app, loader) { nightNavigation?.fadeStarted(it) }
            shade = NightModeShadeRendering.install(app, loader)
        }
        val nightNotifications = NightModeNotificationHooks.install(loader)
        val nightVolume = NightModeVolumePanelHooks.install(app, loader)
        val quickPanel = NightModeQuickPanelHooks.install(loader)
        val windows = NightModeBarRelayout.install(loader)
        val main = Looper.getMainLooper()
        var navigationOnly = false

        ModernHook.aroundMethod(configurationChanged) { chain ->
            val owner = chain.thisObject
            val next = chain.args[0] as? Configuration
            if (owner == null || next == null || Looper.myLooper() !== main) return@aroundMethod chain.proceed()
            var nightUiMode = 0
            val previousNavigationConfig = runCatching {
                val last = lastConfig.get(owner) as Configuration
                val change = last.diff(next)
                nightUiMode = if (change == ActivityInfo.CONFIG_UI_MODE &&
                    (last.uiMode xor next.uiMode) == Configuration.UI_MODE_NIGHT_MASK
                ) next.uiMode else 0
                nightMode?.configurationChanged(change, nightUiMode)
                nightNotifications?.configurationChanged(change, nightUiMode)
                nightVolume?.configurationChanged(change, nightUiMode)
                quickPanel?.configurationChanged(change, nightUiMode)
                shade?.configurationChanged(change, nightUiMode)
                windows?.configurationChanged(change, nightUiMode)
                if (nightUiMode != 0) return@runCatching null

                val old = previousPaths[owner] ?: initialPaths
                val current = assets.paths(context.get(owner) as Context)
                previousPaths[owner] = current
                val overlaysOnly = NavigationOverlayAssets.changedOnlyNavigation(old, current)
                if (NavigationOverlayAssets.isNavigationThemeOnly(change) && overlaysOnly) {
                    last
                } else {
                    if (old != current && change and NavigationOverlayAssets.CONFIG_ASSETS_PATHS != 0) {
                        HookEntry.log("NAVIGATION_THEME_STOCK change=0x" +
                            change.toUInt().toString(16) + " navigationAssetsOnly=" + overlaysOnly)
                    }
                    null
                }
            }.getOrNull()
            fragments?.configurationChanged(previousNavigationConfig, next)
            val outer = navigationOnly
            navigationOnly = previousNavigationConfig != null
            val previousNight = nightNavigation?.setConfigurationMode(nightUiMode)
            try {
                chain.proceed()
            } finally {
                if (previousNight != null) nightNavigation?.setConfigurationMode(previousNight)
                navigationOnly = outer
            }
        }
        ModernHook.aroundMethod(notificationThemeChanged) { chain ->
            if (!navigationOnly || Looper.myLooper() !== main) return@aroundMethod chain.proceed()
            // Only suppress the synthetic theme callback. Window bounds, insets and
            // navigation geometry are still delivered through the stock listeners.
            HookEntry.log("NAVIGATION_ONLY_NOTIFICATION_REINFLATE_SKIPPED")
            null
        }
        ModernHook.deoptimize(configurationChanged)
    }.onFailure { HookEntry.log("NAVIGATION_ONLY_NOTIFICATION_REINFLATE_UNAVAILABLE ${it.javaClass.simpleName}: ${it.message}") }.isSuccess
}
