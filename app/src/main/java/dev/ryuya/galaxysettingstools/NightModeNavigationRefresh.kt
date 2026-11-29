package dev.ryuya.galaxysettingstools

import android.content.res.Configuration
import android.os.Handler
import android.os.Looper
import android.os.Trace
import android.view.Display
import android.view.View

internal class NightModeNavigationRefresh private constructor() {
    private class Work(val bar: Any, val frame: View, val rotation: Int, val uiMode: Int)

    private val main = Looper.getMainLooper()
    private val handler = Handler(main)
    private var nightMode = 0
    @Volatile private var pending: Work? = null
    private lateinit var replay: Runnable

    fun setConfigurationMode(uiMode: Int): Int {
        val previous = nightMode
        nightMode = uiMode
        return previous
    }

    fun fadeStarted(night: Int) {
        val work = pending ?: return
        if ((work.uiMode and Configuration.UI_MODE_NIGHT_MASK) == night) {
            handler.post {
                if (pending === work) replay.run()
            }
        }
    }

    private fun hook(loader: ClassLoader) {
        val bar = loader.loadClass("com.android.systemui.navigationbar.views.NavigationBar")
        val configurationChanged = bar.getDeclaredMethod("onConfigurationChanged", Configuration::class.java)
        val reposition = bar.getDeclaredMethod("repositionNavigationBar", Int::class.javaPrimitiveType)
        val frame = bar.getDeclaredField("mFrame").apply { isAccessible = true }
        val mode = bar.getDeclaredField("mNavBarMode").apply { isAccessible = true }
        val ownerRotation = bar.getDeclaredField("mCurrentRotation").apply { isAccessible = true }
        var configuring: Any? = null

        fun validFrame(owner: Any, view: View, rotation: Int): Boolean {
            val display = view.display ?: return false
            return view.isAttachedToWindow && view.isLaidOut && display.displayId == Display.DEFAULT_DISPLAY &&
                rotation == display.rotation && mode.getInt(owner) == GESTURAL &&
                ownerRotation.getInt(owner) == rotation
        }

        replay = object : Runnable {
            override fun run() {
                val work = pending ?: return
                pending = null
                handler.removeCallbacks(this)
                if (!validFrame(work.bar, work.frame, work.rotation) ||
                    work.frame.resources.configuration.uiMode != work.uiMode
                ) return

                Trace.beginSection("SettingsTools#refreshNavigationPlacement")
                try {
                    reposition.invoke(work.bar, work.rotation)
                } catch (error: ReflectiveOperationException) {
                    HookEntry.log("NIGHT_MODE_NAVIGATION_REFRESH_FAILED " + error.javaClass.simpleName)
                } finally {
                    Trace.endSection()
                }
            }
        }

        ModernHook.aroundMethod(configurationChanged) { chain ->
            if (Looper.myLooper() !== main) return@aroundMethod chain.proceed()
            val owner = chain.thisObject ?: return@aroundMethod chain.proceed()
            val config = chain.args[0] as Configuration
            val outer = configuring
            configuring = owner.takeIf {
                nightMode != 0 && config.uiMode == nightMode
            }
            try {
                chain.proceed()
            } finally {
                configuring = outer
            }
        }
        ModernHook.aroundMethod(reposition) { chain ->
            if (Looper.myLooper() !== main) return@aroundMethod chain.proceed()
            val owner = chain.thisObject ?: return@aroundMethod chain.proceed()
            val rotation = chain.args[0] as Int
            val view = frame.get(owner) as? View ?: return@aroundMethod chain.proceed()
            if (configuring !== owner || !validFrame(owner, view, rotation) ||
                view.resources.configuration.uiMode != nightMode
            ) {
                if (pending?.bar === owner) {
                    pending = null
                    handler.removeCallbacks(replay)
                }
                return@aroundMethod chain.proceed()
            }

            // The attached gesture bar keeps its geometry and input surface. The stock color
            // callbacks run now, and the expensive placement refresh follows the first draw.
            handler.removeCallbacks(replay)
            pending = Work(owner, view, rotation, nightMode)
            if (!handler.postDelayed(replay, MAX_DELAY_MS)) {
                pending = null
                return@aroundMethod chain.proceed()
            }
            HookEntry.log("NIGHT_MODE_NAVIGATION_PLACEMENT_DEFERRED")
            null
        }
        ModernHook.onGenerationRetired {
            if (Looper.myLooper() === main) replay.run() else handler.post(replay)
        }
        ModernHook.deoptimize(configurationChanged)
    }

    companion object {
        private const val GESTURAL = 2
        private const val MAX_DELAY_MS = 460L

        fun install(loader: ClassLoader): NightModeNavigationRefresh? = runCatching {
            NightModeNavigationRefresh().apply { hook(loader) }
        }.onFailure {
            HookEntry.log("NIGHT_MODE_NAVIGATION_REFRESH_UNAVAILABLE " + it.javaClass.simpleName)
        }.getOrNull()
    }
}
