package net.ryuya_dev.galaxysettingstools

import android.content.res.Configuration
import android.os.Handler
import android.os.Looper
import android.os.Trace
import android.view.Display
import android.view.View

internal class NightModeNavigationRefresh private constructor() {
    private class Work(val bar: Any, val frame: View, val rotation: Int, val uiMode: Int)

    private class IconWork(val uiMode: Int, val refresh: () -> Unit)

    private val main = Looper.getMainLooper()
    private val handler = Handler(main)
    private var nightMode = 0
    @Volatile private var pending: Work? = null
    private lateinit var replay: Runnable
    @Volatile private var pendingIcons: IconWork? = null
    private val replayIcons = object : Runnable {
        override fun run() {
            val work = pendingIcons ?: return
            pendingIcons = null
            handler.removeCallbacks(this)
            Trace.beginSection("SettingsTools#refreshNavigationIcons")
            try {
                work.refresh()
            } catch (error: ReflectiveOperationException) {
                HookEntry.log("NIGHT_MODE_NAVIGATION_ICON_REFRESH_FAILED " + error.javaClass.simpleName)
            } finally {
                Trace.endSection()
            }
        }
    }

    fun setConfigurationMode(uiMode: Int): Int {
        val previous = nightMode
        nightMode = uiMode
        return previous
    }

    fun fadeStarted(night: Int) {
        val work = pending?.takeIf { (it.uiMode and Configuration.UI_MODE_NIGHT_MASK) == night }
        val icons = pendingIcons?.takeIf { (it.uiMode and Configuration.UI_MODE_NIGHT_MASK) == night }
        if (work == null && icons == null) return
        handler.post {
            if (work != null && pending === work) replay.run()
            if (icons != null && pendingIcons === icons) replayIcons.run()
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
            val refresh = Runnable {
                replay.run()
                replayIcons.run()
            }
            if (Looper.myLooper() === main) refresh.run() else handler.post(refresh)
        }
        ModernHook.deoptimize(configurationChanged)
        runCatching { hookIcons(loader) }.onFailure {
            HookEntry.log("NIGHT_MODE_NAVIGATION_ICON_REFRESH_UNAVAILABLE " + it.javaClass.simpleName)
        }
    }

    private fun hookIcons(loader: ClassLoader) {
        val navigation = "com.android.systemui.navigationbar"
        val viewType = loader.loadClass("$navigation.views.NavigationBarView")
        val samsungView = loader.loadClass("$navigation.views.SamsungNavigationBarView")
        val frameType = loader.loadClass("$navigation.views.NavigationBarFrame")
        val store = loader.loadClass("$navigation.store.NavBarStoreImpl")
        val kit = loader.loadClass("$navigation.bandaid.Band\$Kit")
        val action = loader.loadClass("$navigation.store.NavBarStoreAction")
        val updateIcons = loader.loadClass(action.name + "\$UpdateNavBarIconAndHints")
        val configChanged = loader.loadClass("$navigation.store.EventTypeFactory\$EventType\$OnConfigChanged")
        val config = configChanged.getDeclaredField("newConfig").apply { isAccessible = true }
        val event = kit.getDeclaredField("event").apply { isAccessible = true }
        val displayId = kit.getDeclaredField("displayId").apply { isAccessible = true }
        val apply = store.getDeclaredMethod("apply", kit, action)
        val module = store.getDeclaredMethod("getModule", Class::class.java, Int::class.javaPrimitiveType)
        val mode = viewType.getDeclaredField("mNavBarMode").apply { isAccessible = true }
        val flags = viewType.getDeclaredField("mNavbarFlags").apply { isAccessible = true }
        val buttons = listOf("getBackButton", "getHomeButton", "getRecentsButton", "getAccessibilityButton")
            .map { viewType.getMethod(it) }
        val buttonView = buttons.first().returnType.getDeclaredField("mCurrentView").apply { isAccessible = true }
        val taskbar = loader.loadClass("$navigation.TaskbarDelegate")

        fun viewFor(owner: Any): View? = module.invoke(owner, viewType, Display.DEFAULT_DISPLAY) as? View

        ModernHook.aroundMethod(apply) { chain ->
            val owner = chain.thisObject
            val update = chain.args[1]
            if (owner == null || Looper.myLooper() !== main || !updateIcons.isInstance(update)) {
                return@aroundMethod chain.proceed()
            }
            val args = chain.args[0]
            if (displayId.getInt(args) != Display.DEFAULT_DISPLAY) return@aroundMethod chain.proceed()
            val change = event.get(args)
            val targetMode = nightMode
            val view = if (targetMode != 0 && configChanged.isInstance(change) &&
                (config.get(change) as Configuration).uiMode == targetMode
            ) viewFor(owner) else null
            val root = view?.rootView
            if (view == null || !samsungView.isInstance(view) || !frameType.isInstance(root) ||
                !view.isAttachedToWindow || !view.isLaidOut || view.display?.displayId != Display.DEFAULT_DISPLAY ||
                view.resources.configuration.uiMode != targetMode || mode.getInt(view) != GESTURAL ||
                (flags.getInt(view) and IME_BUTTON_FLAGS) != 0 ||
                module.invoke(owner, taskbar, Display.DEFAULT_DISPLAY) != null ||
                buttons.any { (buttonView.get(it.invoke(view)) as? View)?.isShown == true }
            ) {
                pendingIcons = null
                handler.removeCallbacks(replayIcons)
                return@aroundMethod chain.proceed()
            }
            // The immediately following stock actions still update the current bar tint and background.
            // Rebuild button drawables after the display has submitted its first themed frame.
            val work = IconWork(targetMode) {
                if (view.isAttachedToWindow && view.rootView === root && viewFor(owner) === view &&
                    view.resources.configuration.uiMode == targetMode
                ) {
                    apply.invoke(owner, args, update)
                }
            }
            handler.removeCallbacks(replayIcons)
            pendingIcons = work
            if (!handler.postDelayed(replayIcons, MAX_DELAY_MS)) {
                pendingIcons = null
                return@aroundMethod chain.proceed()
            }
            HookEntry.log("NIGHT_MODE_NAVIGATION_ICONS_DEFERRED")
            owner
        }
    }

    companion object {
        private const val GESTURAL = 2
        private const val IME_BUTTON_FLAGS = 1 or 4
        private const val MAX_DELAY_MS = 460L

        fun install(loader: ClassLoader): NightModeNavigationRefresh? = runCatching {
            NightModeNavigationRefresh().apply { hook(loader) }
        }.onFailure {
            HookEntry.log("NIGHT_MODE_NAVIGATION_REFRESH_UNAVAILABLE " + it.javaClass.simpleName)
        }.getOrNull()
    }
}
