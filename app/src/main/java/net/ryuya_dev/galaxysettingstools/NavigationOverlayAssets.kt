package net.ryuya_dev.galaxysettingstools

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.AssetManager

/** Check the actual overlay APKs in the host's resources on the supported Samsung build. */
@SuppressLint("BlockedPrivateApi")
internal class NavigationOverlayAssets(loader: ClassLoader) {
    private val apkAssets = AssetManager::class.java.getDeclaredMethod("getApkAssets")
    private val assetName = loader.loadClass("android.content.res.ApkAssets").getDeclaredMethod("getDebugName")

    fun paths(context: Context): List<String> {
        val assets = apkAssets.invoke(context.resources.assets) as Array<*>
        return assets.map { assetName.invoke(it) as String }
    }

    fun sourceForCookie(assets: AssetManager, cookie: Int): String? {
        val source = (apkAssets.invoke(assets) as Array<*>).getOrNull(cookie - 1) ?: return null
        return assetName.invoke(source) as? String
    }

    companion object {
        const val CONFIG_ASSETS_PATHS = Int.MIN_VALUE
        const val CONFIG_WINDOW_CONFIGURATION = 0x20000000

        fun isNavigationThemeOnly(change: Int): Boolean =
            (change and CONFIG_WINDOW_CONFIGURATION.inv()) == CONFIG_ASSETS_PATHS

        fun changedOnlyNavigation(before: List<String>, after: List<String>): Boolean {
            val old = before.singleOrNull(NAVIGATION_OVERLAYS::contains) ?: return false
            val new = after.singleOrNull(NAVIGATION_OVERLAYS::contains) ?: return false
            return old != new && before.filterNot(NAVIGATION_OVERLAYS::contains) ==
                after.filterNot(NAVIGATION_OVERLAYS::contains)
        }

        private val NAVIGATION_OVERLAYS = setOf(
            "NavigationBarMode3Button",
            "NavigationBarModeGestural",
            "NavigationBarModeGesturalNoHint",
            "NavigationBarModeSamsungGestural",
            "NavigationBarModeSamsungGesturalNoHint",
        ).mapTo(hashSetOf()) { "/product/overlay/$it/${it}Overlay.apk" }
    }
}
