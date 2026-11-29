package dev.ryuya.galaxysettingstools

import android.annotation.SuppressLint
import android.app.Application
import android.content.Context
import android.content.res.AssetManager
import android.content.res.Configuration
import android.os.Looper
import java.util.WeakHashMap

internal object NavigationOverlayNotifications {
    // Use the same asset names as Samsung's controller inside the scoped SystemUI process.
    @SuppressLint("BlockedPrivateApi")
    fun install(app: Application, loader: ClassLoader): Boolean = runCatching {
        val controller = loader.loadClass("com.android.systemui.statusbar.phone.ConfigurationControllerImpl")
        val notifications = loader.loadClass(
            "com.android.systemui.statusbar.notification.collection.coordinator.ViewConfigCoordinator"
        )
        val context = controller.getDeclaredField("context").apply { isAccessible = true }
        val lastConfig = controller.getDeclaredField("lastConfig").apply { isAccessible = true }
        val configurationChanged = controller.getDeclaredMethod("onConfigurationChanged", Configuration::class.java)
        val notificationThemeChanged = notifications.getDeclaredMethod("onThemeChanged")
        val apkAssets = AssetManager::class.java.getDeclaredMethod("getApkAssets")
        val assetName = loader.loadClass("android.content.res.ApkAssets").getDeclaredMethod("getDebugName")
        fun assetPaths(context: Context): List<String> {
            val assets = apkAssets.invoke(context.resources.assets) as Array<*>
            return assets.map { assetName.invoke(it) as String }
        }

        val initialPaths = assetPaths(app)
        val previousPaths = WeakHashMap<Any, List<String>>()
        val main = Looper.getMainLooper()
        var navigationOnly = false

        ModernHook.aroundMethod(configurationChanged) { chain ->
            val owner = chain.thisObject
            val next = chain.args[0] as? Configuration
            if (owner == null || next == null || Looper.myLooper() !== main) return@aroundMethod chain.proceed()
            val skipReinflate = runCatching {
                val old = previousPaths[owner] ?: initialPaths
                val current = assetPaths(context.get(owner) as Context)
                previousPaths[owner] = current
                val last = lastConfig.get(owner) as Configuration
                last.diff(next) == ASSETS_PATHS_CHANGED && onlyNavigationOverlayChanged(old, current)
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

    private fun onlyNavigationOverlayChanged(before: List<String>, after: List<String>): Boolean {
        val old = before.singleOrNull(NAVIGATION_OVERLAYS::contains) ?: return false
        val new = after.singleOrNull(NAVIGATION_OVERLAYS::contains) ?: return false
        return old != new && before.filterNot(NAVIGATION_OVERLAYS::contains) == after.filterNot(NAVIGATION_OVERLAYS::contains)
    }

    private const val ASSETS_PATHS_CHANGED = Int.MIN_VALUE
    private val NAVIGATION_OVERLAYS = setOf(
        "NavigationBarMode3Button",
        "NavigationBarModeGestural",
        "NavigationBarModeGesturalNoHint",
        "NavigationBarModeSamsungGestural",
        "NavigationBarModeSamsungGesturalNoHint",
    ).mapTo(hashSetOf()) { "/product/overlay/$it/${it}Overlay.apk" }
}
