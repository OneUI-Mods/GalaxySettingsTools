package net.ryuya_dev.galaxysettingstools

import android.annotation.SuppressLint
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Display
import android.view.View
import android.view.WindowManager

internal class NightModeBarRelayout private constructor() {
    private class Theme(val uiMode: Int, val expiresAt: Long)

    @Volatile private var theme: Theme? = null

    fun configurationChanged(changes: Int, uiMode: Int) {
        if (changes != 0) {
            theme = if (uiMode == 0) null else Theme(uiMode, SystemClock.uptimeMillis() + 350L)
        }
    }

    @SuppressLint("BlockedPrivateApi", "SoonBlockedPrivateApi")
    private fun hookViewRoot(loader: ClassLoader) {
        val root = loader.loadClass("android.view.ViewRootImpl")
        val update = root.getDeclaredMethod("updateConfiguration", Int::class.javaPrimitiveType)
        val rootView = root.getDeclaredField("mView").apply { isAccessible = true }
        val ownerHandler = root.getDeclaredField("mHandler").apply { isAccessible = true }
        val last = root.getDeclaredField("mLastConfigurationFromResources").apply { isAccessible = true }
        val attributes = root.getDeclaredField("mWindowAttributes").apply { isAccessible = true }
        val attributesChanged = root.getDeclaredField("mWindowAttributesChanged").apply { isAccessible = true }
        val forceRelayout = root.getDeclaredField("mForceNextWindowRelayout").apply { isAccessible = true }
        val updateSurface = root.getDeclaredField("mUpdateSurfaceNeeded").apply { isAccessible = true }
        val forceConfig = root.getDeclaredField("mForceNextConfigUpdate").apply { isAccessible = true }

        ModernHook.aroundMethod(update) { chain ->
            val owner = chain.thisObject
            if (owner == null || chain.args[0] != -1 ||
                forceRelayout.getBoolean(owner) || attributesChanged.getBoolean(owner) ||
                updateSurface.getBoolean(owner) || forceConfig.getBoolean(owner)
            ) return@aroundMethod chain.proceed()

            val params = attributes.get(owner) as WindowManager.LayoutParams
            val title = params.title.toString()
            if (title !in THEME_WINDOWS || Looper.myLooper() !== (ownerHandler.get(owner) as Handler).looper) {
                return@aroundMethod chain.proceed()
            }
            val view = rootView.get(owner) as? View ?: return@aroundMethod chain.proceed()
            if (!view.isAttachedToWindow || view.display?.displayId != Display.DEFAULT_DISPLAY) {
                return@aroundMethod chain.proceed()
            }
            val previous = last.get(owner) as Configuration
            val current = view.resources.configuration
            if (previous.diff(current) != ActivityInfo.CONFIG_UI_MODE ||
                (previous.uiMode xor current.uiMode) != Configuration.UI_MODE_NIGHT_MASK
            ) return@aroundMethod chain.proceed()

            val before = WindowManager.LayoutParams().apply { copyFrom(params) }
            val result = chain.proceed()
            if (forceRelayout.getBoolean(owner) && !attributesChanged.getBoolean(owner) &&
                !updateSurface.getBoolean(owner) && before.token === params.token &&
                before.packageName == params.packageName && before.copyFrom(params) == 0
            ) {
                // Keep the configuration dispatch, ViewRoot layout, insets and draw report.
                // An identical window does not need another forced relayout to change colors.
                forceRelayout.setBoolean(owner, false)
                HookEntry.log("NIGHT_MODE_BAR_RELAYOUT_SKIPPED " + title)
            }
            result
        }
    }

    private fun hookScreenDecorations(loader: ClassLoader) {
        val decorations = loader.loadClass("com.android.systemui.ScreenDecorations")
        val relayout = decorations.getDeclaredMethod("updateLayoutParams")
        val getParams = decorations.getDeclaredMethod("getWindowLayoutParams", Int::class.javaPrimitiveType)
        val overlays = decorations.getDeclaredField("mOverlays").apply { isAccessible = true }
        val hwc = decorations.getDeclaredField("mScreenDecorHwcWindow").apply { isAccessible = true }
        val root = overlays.type.componentType!!.getDeclaredField("rootView").apply { isAccessible = true }

        fun hasSameLayout(view: View, wanted: WindowManager.LayoutParams): Boolean {
            val applied = view.layoutParams as? WindowManager.LayoutParams ?: return false
            if (wanted.title.toString() !in DECORATION_WINDOWS || applied.title.toString() != wanted.title.toString() ||
                (wanted.token != null && wanted.token !== applied.token) ||
                (wanted.packageName != null && wanted.packageName != applied.packageName)
            ) return false

            return WindowManager.LayoutParams().apply { copyFrom(applied) }.copyFrom(wanted) == 0
        }

        ModernHook.aroundMethod(relayout) { chain ->
            val owner = chain.thisObject ?: return@aroundMethod chain.proceed()
            val change = theme ?: return@aroundMethod chain.proceed()
            if (SystemClock.uptimeMillis() > change.expiresAt || hwc.get(owner) != null) {
                return@aroundMethod chain.proceed()
            }
            val windows = overlays.get(owner) as? Array<*> ?: return@aroundMethod chain.proceed()
            var count = 0
            for ((index, window) in windows.withIndex()) {
                if (window == null) continue
                val view = root.get(window) as View
                if (!view.isAttachedToWindow || !view.isLaidOut || view.display?.displayId != Display.DEFAULT_DISPLAY ||
                    view.resources.configuration.uiMode != change.uiMode
                ) return@aroundMethod chain.proceed()
                val wanted = getParams.invoke(owner, index) as? WindowManager.LayoutParams
                    ?: return@aroundMethod chain.proceed()
                if (!hasSameLayout(view, wanted)) return@aroundMethod chain.proceed()
                count++
            }
            if (count == 0) return@aroundMethod chain.proceed()

            // The overlay keeps receiving its stock config and drawing callbacks. A second
            // updateViewLayout with the same parameters would schedule an extra traversal.
            HookEntry.log("NIGHT_MODE_DECORATION_LAYOUT_UNCHANGED count=" + count)
            null
        }
    }

    companion object {
        private val DECORATION_WINDOWS = setOf("ScreenDecorOverlay", "ScreenDecorOverlayBottom")
        private val THEME_WINDOWS = DECORATION_WINDOWS + setOf("StatusBar", "NavigationBar0")

        fun install(loader: ClassLoader): NightModeBarRelayout? = runCatching {
            NightModeBarRelayout().apply {
                hookViewRoot(loader)
                runCatching { hookScreenDecorations(loader) }.onFailure {
                    HookEntry.log("NIGHT_MODE_DECORATION_LAYOUT_UNAVAILABLE " + it.javaClass.simpleName)
                }
            }
        }.onFailure {
            HookEntry.log("NIGHT_MODE_BAR_RELAYOUT_UNAVAILABLE " + it.javaClass.simpleName + ": " + it.message)
        }.getOrNull()
    }
}
