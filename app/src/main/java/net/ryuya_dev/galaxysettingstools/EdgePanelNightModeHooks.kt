package net.ryuya_dev.galaxysettingstools

import android.app.Application
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Build
import android.os.Looper
import android.view.Display
import java.util.WeakHashMap

internal object EdgePanelNightModeHooks {
    fun install(app: Application, loader: ClassLoader): Boolean {
        val sdk = Build.VERSION.SDK_INT
        if (!HookEntry.supportsPlatform(sdk)) return false
        try {
            val access = EdgePanelConfigurationContract.resolve(loader)
            val initialConfiguration = Configuration(app.resources.configuration)
            val configurations = WeakHashMap<Any, Configuration>()
            val main = Looper.getMainLooper()

            ModernHook.aroundMethod(access.classifier) { chain ->
                if (Looper.myLooper() !== main) return@aroundMethod chain.proceed()
                val owner = chain.args[0] ?: return@aroundMethod chain.proceed()
                val current = chain.args[1] as Configuration
                val previous = configurations.put(owner, Configuration(current)) ?: initialConfiguration
                if (previous.diff(current) != ActivityInfo.CONFIG_UI_MODE ||
                    (previous.uiMode xor current.uiMode) != Configuration.UI_MODE_NIGHT_MASK ||
                    access.lastNight.getBoolean(owner) != previous.isNightModeActive
                ) return@aroundMethod chain.proceed()
                val edgeContext = access.context.invoke(owner) as Context
                if (edgeContext.display?.displayId != Display.DEFAULT_DISPLAY) return@aroundMethod chain.proceed()

                // Only the geometry classifier sees the previous night bit. The consumer and
                // the independent visibility repository both receive the real configuration.
                val geometry = Configuration(current).apply { uiMode = previous.uiMode }
                val classified = chain.proceed(arrayOf(owner, geometry))
                access.lastNight.setBoolean(owner, current.isNightModeActive)
                if (!access.event.declaringClass.isInstance(classified)) return@aroundMethod classified
                edgeContext.getSharedPreferences("appsedge_pref", Context.MODE_PRIVATE)
                    .edit().putBoolean("reload_icon_cache", true).apply()

                val remake = access.isRemake.getBoolean(classified)
                access.event.newInstance(
                    current, access.isSkip.getBoolean(classified), access.isInit.getBoolean(classified), remake,
                    access.isOrientationChanged.getBoolean(classified), access.isNightChanged.getBoolean(classified),
                ).also {
                    if (!remake) HookEntry.log("EDGE_PANEL_THEME_KEPT_HANDLE_LAYOUT")
                }
            }
            ModernHook.deoptimize(access.configurationChanged)
            HookEntry.log("EDGE_PANEL_THEME_REFRESH_READY")
            return true
        } catch (error: Exception) {
            HookEntry.log("EDGE_PANEL_THEME_REFRESH_UNAVAILABLE " + error.javaClass.simpleName)
            return false
        }
    }
}
