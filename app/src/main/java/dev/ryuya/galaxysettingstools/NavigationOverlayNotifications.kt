package dev.ryuya.galaxysettingstools

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.os.Looper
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
        val assets = NavigationOverlayAssets(loader)
        val initialPaths = assets.paths(app)
        val previousPaths = WeakHashMap<Any, List<String>>()
        val main = Looper.getMainLooper()
        var navigationOnly = false

        ModernHook.aroundMethod(configurationChanged) { chain ->
            val owner = chain.thisObject
            val next = chain.args[0] as? Configuration
            if (owner == null || next == null || Looper.myLooper() !== main) return@aroundMethod chain.proceed()
            val skipReinflate = runCatching {
                val old = previousPaths[owner] ?: initialPaths
                val current = assets.paths(context.get(owner) as Context)
                previousPaths[owner] = current
                val last = lastConfig.get(owner) as Configuration
                last.diff(next) == NavigationOverlayAssets.CONFIG_ASSETS_PATHS &&
                    NavigationOverlayAssets.changedOnlyNavigation(old, current)
            }.getOrDefault(false)
            val outer = navigationOnly
            navigationOnly = skipReinflate
            try {
                chain.proceed()
            } finally {
                navigationOnly = outer
            }
        }
        ModernHook.aroundMethod(notificationThemeChanged) { chain ->
            if (!navigationOnly || Looper.myLooper() !== main) return@aroundMethod chain.proceed()
            // Navigation dimensions and insets still update through the other stock callbacks.
            HookEntry.log("NAVIGATION_ONLY_NOTIFICATION_REINFLATE_SKIPPED")
            null
        }
        ModernHook.deoptimize(configurationChanged)
    }.onFailure { HookEntry.log("NAVIGATION_ONLY_NOTIFICATION_REINFLATE_UNAVAILABLE ${it.javaClass.simpleName}: ${it.message}") }.isSuccess
}
