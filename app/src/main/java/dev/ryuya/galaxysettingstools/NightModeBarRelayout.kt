package dev.ryuya.galaxysettingstools

import android.annotation.SuppressLint
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Looper
import android.view.Display
import android.view.View
import android.view.WindowManager

internal object NightModeBarRelayout {
    @SuppressLint("BlockedPrivateApi", "SoonBlockedPrivateApi")
    fun install(loader: ClassLoader) = runCatching {
        val root = loader.loadClass("android.view.ViewRootImpl")
        val update = root.getDeclaredMethod("updateConfiguration", Int::class.javaPrimitiveType)
        val rootView = root.getDeclaredField("mView").apply { isAccessible = true }
        val last = root.getDeclaredField("mLastConfigurationFromResources").apply { isAccessible = true }
        val attributes = root.getDeclaredField("mWindowAttributes").apply { isAccessible = true }
        val attributesChanged = root.getDeclaredField("mWindowAttributesChanged").apply { isAccessible = true }
        val forceRelayout = root.getDeclaredField("mForceNextWindowRelayout").apply { isAccessible = true }
        val updateSurface = root.getDeclaredField("mUpdateSurfaceNeeded").apply { isAccessible = true }
        val forceConfig = root.getDeclaredField("mForceNextConfigUpdate").apply { isAccessible = true }
        val main = Looper.getMainLooper()

        ModernHook.aroundMethod(update) { chain ->
            val owner = chain.thisObject
            if (owner == null || Looper.myLooper() !== main || chain.args[0] != -1 ||
                forceRelayout.getBoolean(owner) || attributesChanged.getBoolean(owner) ||
                updateSurface.getBoolean(owner) || forceConfig.getBoolean(owner)
            ) return@aroundMethod chain.proceed()

            val params = attributes.get(owner) as WindowManager.LayoutParams
            val title = params.title.toString()
            if (title != "StatusBar" && title != "NavigationBar0") return@aroundMethod chain.proceed()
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
                // An identical bar window does not need another forced relayout to change colors.
                forceRelayout.setBoolean(owner, false)
                HookEntry.log("NIGHT_MODE_BAR_RELAYOUT_SKIPPED " + title)
            }
            result
        }
    }.onFailure {
        HookEntry.log("NIGHT_MODE_BAR_RELAYOUT_UNAVAILABLE " + it.javaClass.simpleName + ": " + it.message)
    }
}
