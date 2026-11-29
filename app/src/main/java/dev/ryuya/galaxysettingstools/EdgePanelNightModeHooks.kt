package dev.ryuya.galaxysettingstools

import android.app.Application
import android.content.ComponentCallbacks
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Build
import android.os.Looper
import android.view.Display
import java.lang.reflect.Modifier
import java.util.WeakHashMap

internal object EdgePanelNightModeHooks {
    private const val LAUNCHER_VERSION = 1800705053L

    fun install(app: Application, loader: ClassLoader): Boolean {
        val sdk = Build.VERSION.SDK_INT
        if (sdk != 37 || Build.DISPLAY != HookEntry.SUPPORTED_BUILD) return false
        try {
            @Suppress("DEPRECATION")
            val version = app.packageManager.getPackageInfo(app.packageName, 0).longVersionCode
            if (version != LAUNCHER_VERSION) return false

            val service = loader.loadClass(
                "com.samsung.app.honeyspace.edge.edgepanel.app.CocktailBarService",
            )
            val observer = service.getDeclaredField("configurationObserver").apply { isAccessible = true }.type
            val classifier = observer.getDeclaredMethod("a", observer, Configuration::class.java)
            val context = observer.getDeclaredMethod("b")
            val configEvent = loader.loadClass("ln.a")
            val callback = loader.loadClass("fn.n")
            val configurationChanged = callback.getDeclaredMethod("onConfigurationChanged", Configuration::class.java)
            check(Modifier.isStatic(classifier.modifiers) && classifier.returnType.isAssignableFrom(configEvent))
            check(context.returnType == Context::class.java && ComponentCallbacks::class.java.isAssignableFrom(callback))
            val boolean = Boolean::class.javaPrimitiveType!!
            val event = configEvent.getDeclaredConstructor(Configuration::class.java, boolean, boolean, boolean, boolean, boolean)
            val isSkip = configEvent.getDeclaredField("b").apply { isAccessible = true }
            val isInit = configEvent.getDeclaredField("c").apply { isAccessible = true }
            val isRemake = configEvent.getDeclaredField("d").apply { isAccessible = true }
            val isOrientationChanged = configEvent.getDeclaredField("e").apply { isAccessible = true }
            val isNightChanged = configEvent.getDeclaredField("f").apply { isAccessible = true }
            val lastNight = observer.getDeclaredField("i").apply { isAccessible = true }
            check(listOf(isSkip, isInit, isRemake, isOrientationChanged, isNightChanged, lastNight).all {
                it.type == boolean
            })
            val initialConfiguration = Configuration(app.resources.configuration)
            val configurations = WeakHashMap<Any, Configuration>()
            val main = Looper.getMainLooper()

            ModernHook.aroundMethod(classifier) { chain ->
                if (Looper.myLooper() !== main) return@aroundMethod chain.proceed()
                val owner = chain.args[0] ?: return@aroundMethod chain.proceed()
                val current = chain.args[1] as Configuration
                val previous = configurations.put(owner, Configuration(current)) ?: initialConfiguration
                if (previous.diff(current) != ActivityInfo.CONFIG_UI_MODE ||
                    (previous.uiMode xor current.uiMode) != Configuration.UI_MODE_NIGHT_MASK ||
                    lastNight.getBoolean(owner) != previous.isNightModeActive
                ) return@aroundMethod chain.proceed()
                val edgeContext = context.invoke(owner) as Context
                if (edgeContext.display?.displayId != Display.DEFAULT_DISPLAY) return@aroundMethod chain.proceed()

                // Only the geometry classifier sees the previous night bit. The consumer and
                // the independent visibility repository both receive the real configuration.
                val geometry = Configuration(current).apply { uiMode = previous.uiMode }
                val classified = chain.proceed(arrayOf(owner, geometry))
                lastNight.setBoolean(owner, current.isNightModeActive)
                if (!configEvent.isInstance(classified)) return@aroundMethod classified
                edgeContext.getSharedPreferences("appsedge_pref", Context.MODE_PRIVATE)
                    .edit().putBoolean("reload_icon_cache", true).apply()

                val remake = isRemake.getBoolean(classified)
                event.newInstance(
                    current, isSkip.getBoolean(classified), isInit.getBoolean(classified), remake,
                    isOrientationChanged.getBoolean(classified), isNightChanged.getBoolean(classified),
                ).also {
                    if (!remake) HookEntry.log("EDGE_PANEL_THEME_KEPT_HANDLE_LAYOUT")
                }
            }
            ModernHook.deoptimize(configurationChanged)
            HookEntry.log("EDGE_PANEL_THEME_REFRESH_READY")
            return true
        } catch (error: Exception) {
            HookEntry.log("EDGE_PANEL_THEME_REFRESH_UNAVAILABLE " + error.javaClass.simpleName)
            return false
        }
    }
}
