package net.ryuya_dev.galaxysettingstools

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Application
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Looper
import android.os.SystemClock
import android.os.Trace

/** Keep the current navigation settings screen for an isolated navigation asset change. */
internal class NavigationSettingsRelaunch private constructor(
    private val app: Application,
    private val overlays: NavigationOverlayAssets,
) {
    private var previousPaths: List<String>? = null
    private var capturedAt = 0L

    fun capture() {
        previousPaths = runCatching { overlays.paths(app) }.getOrNull()
        capturedAt = SystemClock.uptimeMillis()
    }

    private fun hasNavigationChange(): Boolean {
        val original = previousPaths ?: return false
        if (SystemClock.uptimeMillis() - capturedAt > MAX_SWITCH_AGE_MS) return false
        return NavigationOverlayAssets.changedOnlyNavigation(original, overlays.paths(app))
    }

    companion object {
        private const val NAVIGATION_SETTINGS = "com.samsung.android.settings.navigationbar.NavigationBarSettings"
        private const val NAVIGATION_ACTIVITY = "com.android.settings.Settings\$NavigationBarSettingsActivity"
        private const val INNER_NAVIGATION_ACTIVITY = "com.android.settings.Settings\$NavigationBarSettingsInnerActivity"
        private const val DISPLAY_ACTIVITY = "com.android.settings.Settings\$DisplaySettingsActivity"
        private const val SHOW_FRAGMENT = ":settings:show_fragment"
        private const val MAX_SWITCH_AGE_MS = 1_500L

        // Replace only the activity recreation. ActivityThread still processes pending resource
        // changes and sends the stock relaunch acknowledgement from ActivityRelaunchItem.postExecute.
        @SuppressLint("BlockedPrivateApi", "SoonBlockedPrivateApi")
        fun install(
            app: Application, loader: ClassLoader, nightMode: StockNightModeHooks,
        ): NavigationSettingsRelaunch? = runCatching {
            val state = NavigationSettingsRelaunch(app, NavigationOverlayAssets(loader))
            val thread = loader.loadClass("android.app.ActivityThread")
            val record = loader.loadClass("android.app.ActivityThread\$ActivityClientRecord")
            val actions = loader.loadClass("android.app.servertransaction.PendingTransactionActions")
            val windowInfo = loader.loadClass("android.window.ActivityWindowInfo")
            val bool = Boolean::class.javaPrimitiveType
            val int = Int::class.javaPrimitiveType
            val activity = record.getDeclaredField("activity").apply { isAccessible = true }
            val preserveWindow = record.getDeclaredField("mPreserveWindow").apply { isAccessible = true }
            val configFlags = Activity::class.java.getDeclaredField("mConfigChangeFlags").apply { isAccessible = true }
            val changing = Activity::class.java.getDeclaredField("mChangingConfigurations").apply { isAccessible = true }
            val relaunch = thread.getDeclaredMethod(
                "handleRelaunchActivityInner", record, List::class.java, List::class.java, actions,
                bool, Configuration::class.java, windowInfo, int, String::class.java,
            )
            val apply = thread.getDeclaredMethod(
                "handleActivityConfigurationChanged", record, Configuration::class.java, int, windowInfo, bool,
            ).apply { isAccessible = true }
            val main = Looper.getMainLooper()

            ModernHook.aroundMethod(relaunch) { chain ->
                if (Looper.myLooper() !== main) return@aroundMethod chain.proceed()
                val args = chain.args
                if (args[8] != "handleRelaunchActivity" || !(args[1] as? List<*>).isNullOrEmpty() ||
                    !(args[2] as? List<*>).isNullOrEmpty() || args[4] == true ||
                    args[5] !is Configuration || args[6] == null
                ) return@aroundMethod chain.proceed()
                val current = activity.get(args[0]) as? Activity ?: return@aroundMethod chain.proceed()
                if (current.isFinishing || current.isDestroyed || !current.hasWindowFocus() ||
                    current.display?.displayId != args[7]
                ) return@aroundMethod chain.proceed()

                val changes = configFlags.getInt(current)
                if (changes == ActivityInfo.CONFIG_UI_MODE && current.javaClass.name == DISPLAY_ACTIVITY &&
                    !preserveWindow.getBoolean(args[0]) &&
                    current.window.peekDecorView()?.isAttachedToWindow == true &&
                    nightMode.consumeWindowPreservation(app.resources.configuration.uiMode)
                ) {
                    // Keep the input channel and surface while Android rebuilds the themed content.
                    preserveWindow.setBoolean(args[0], true)
                    HookEntry.log("NIGHT_MODE_DISPLAY_WINDOW_PRESERVED")
                    return@aroundMethod chain.proceed()
                }

                val isNavigation = current.javaClass.name == NAVIGATION_ACTIVITY ||
                    current.javaClass.name == INNER_NAVIGATION_ACTIVITY ||
                    current.intent.getStringExtra(SHOW_FRAGMENT) == NAVIGATION_SETTINGS
                if (!isNavigation || changes != NavigationOverlayAssets.CONFIG_ASSETS_PATHS ||
                    !runCatching(state::hasNavigationChange).getOrDefault(false)
                ) return@aroundMethod chain.proceed()

                Trace.beginSection("SettingsTools#updateNavigationScreen")
                try {
                    apply.invoke(chain.thisObject, args[0], args[5], args[7], args[6], true)
                    configFlags.setInt(current, 0)
                    changing.setBoolean(current, false)
                    preserveWindow.setBoolean(args[0], false)
                    state.previousPaths = null
                    HookEntry.log("NAVIGATION_SCREEN_REUSED")
                    null
                } finally {
                    Trace.endSection()
                }
            }
            ModernHook.deoptimize(relaunch)
            state
        }.onFailure { HookEntry.log("NAVIGATION_SCREEN_HOOK ${it.javaClass.simpleName}: ${it.message}") }.getOrNull()
    }
}
