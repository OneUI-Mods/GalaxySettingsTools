package dev.ryuya.galaxysettingstools

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.Trace
import android.view.Display
import android.view.View
import android.view.ViewTreeObserver

internal class NightModeShadeRendering private constructor() {
    private data class Theme(val uiMode: Int, val deadline: Long)

    private class Pending(val view: View, val tree: ViewTreeObserver) {
        var colors: Any? = null
        var children = false
    }

    private val main = Looper.getMainLooper()
    private val handler = Handler(main)
    private var theme: Theme? = null

    fun configurationChanged(changes: Int, nightUiMode: Int) {
        if (changes == 0) return
        theme = if (nightUiMode == 0) null else {
            Theme(nightUiMode, SystemClock.uptimeMillis() + 450L)
        }
    }

    private fun hook(loader: ClassLoader) {
        val stack = loader.loadClass("com.android.systemui.statusbar.notification.stack.NotificationStackScrollLayout")
        val controller = loader.loadClass(stack.name + "Controller")
        val listener = loader.loadClass(controller.name + "\$10")
        val listenerOwner = listener.getDeclaredField("this\$0").apply { isAccessible = true }
        val viewField = controller.getDeclaredField("mView").apply { isAccessible = true }
        val onColors = listener.getDeclaredMethod("onUiModeChanged").apply { isAccessible = true }
        val onExpanded = stack.getDeclaredMethod("setIsExpanded", Boolean::class.javaPrimitiveType)
        val requestChildren = stack.getDeclaredMethod("requestChildrenUpdate")
        val childrenUpdater = stack.getDeclaredField("mChildrenUpdater").apply { isAccessible = true }
        val preDrawOwner = childrenUpdater.type.getDeclaredField("this\$0").apply { isAccessible = true }
        val onChildrenPreDraw = childrenUpdater.type.getDeclaredMethod("onPreDraw")
        val childrenRequested = stack.getDeclaredField("mChildrenUpdateRequested").apply { isAccessible = true }
        val status = stack.getDeclaredField("mStatusBarState").apply { isAccessible = true }
        val visibleFlags = listOf(
            "mIsExpanded", "mWillExpand", "mIsExpansionChanging", "mInHeadsUpPinnedMode",
            "mHeadsUpAnimatingAway", "mPulsing",
        ).map { stack.getDeclaredField(it).apply { isAccessible = true } }
        var pending: Pending? = null
        var replaying = false

        fun collapsed(view: View): Boolean = view.isAttachedToWindow &&
            view.display?.displayId == Display.DEFAULT_DISPLAY &&
            status.getInt(view) == STATUS_BAR_SHADE && visibleFlags.none { it.getBoolean(view) }

        fun active(view: View): Theme? = theme?.takeIf {
            SystemClock.uptimeMillis() <= it.deadline &&
                view.resources.configuration.uiMode == it.uiMode && collapsed(view)
        }

        lateinit var preDraw: ViewTreeObserver.OnPreDrawListener
        val replay = object : Runnable {
            override fun run() {
                val work = pending ?: return
                pending = null
                handler.removeCallbacks(this)
                if (work.tree.isAlive) work.tree.removeOnPreDrawListener(preDraw)
                if (!work.view.isAttachedToWindow) return

                Trace.beginSection("SettingsTools#refreshHiddenShade")
                replaying = true
                try {
                    try {
                        work.colors?.let { onColors.invoke(it) }
                    } finally {
                        if (work.children) requestChildren.invoke(work.view)
                    }
                } catch (error: ReflectiveOperationException) {
                    HookEntry.log("NIGHT_MODE_SHADE_REFRESH_FAILED " + error.javaClass.simpleName)
                } finally {
                    replaying = false
                    Trace.endSection()
                }
            }
        }
        preDraw = ViewTreeObserver.OnPreDrawListener {
            if (pending?.let { !collapsed(it.view) } == true) replay.run()
            true
        }

        fun defer(view: View): Pending? {
            pending?.takeIf { it.view === view }?.let { return it }
            replay.run()
            val tree = view.viewTreeObserver
            if (!tree.isAlive || !handler.postDelayed(replay, NightModeTransitionHooks.HIDDEN_REFRESH_TIMEOUT_MS)) {
                return null
            }
            return Pending(view, tree).also {
                pending = it
                tree.addOnPreDrawListener(preDraw)
            }
        }

        ModernHook.aroundMethod(onColors) { chain ->
            if (replaying || Looper.myLooper() !== main) return@aroundMethod chain.proceed()
            val callback = chain.thisObject ?: return@aroundMethod chain.proceed()
            val view = viewField.get(listenerOwner.get(callback)) as? View ?: return@aroundMethod chain.proceed()
            if (active(view) == null) {
                pending?.takeIf { it.view === view }?.let {
                    it.colors = null
                    replay.run()
                }
                return@aroundMethod chain.proceed()
            }

            val work = defer(view) ?: return@aroundMethod chain.proceed()
            work.colors = callback
            HookEntry.log("NIGHT_MODE_SHADE_COLORS_DEFERRED")
            null
        }
        ModernHook.aroundMethod(onChildrenPreDraw) { chain ->
            if (replaying || Looper.myLooper() !== main) return@aroundMethod chain.proceed()
            val work = pending ?: return@aroundMethod chain.proceed()
            val callback = chain.thisObject ?: return@aroundMethod chain.proceed()
            val view = work.view
            if (preDrawOwner.get(callback) !== view || !childrenRequested.getBoolean(view) ||
                active(view) == null
            ) return@aroundMethod chain.proceed()

            // ViewRoot still submits its real buffer. Replay the hidden stack's layout
            // through the stock request path before the shade becomes visible.
            val tree = view.viewTreeObserver
            if (!tree.isAlive) return@aroundMethod chain.proceed()
            tree.removeOnPreDrawListener(callback as ViewTreeObserver.OnPreDrawListener)
            childrenRequested.setBoolean(view, false)
            if (!work.children) HookEntry.log("NIGHT_MODE_SHADE_CHILD_LAYOUT_DEFERRED")
            work.children = true
            true
        }
        ModernHook.aroundMethod(onExpanded) { chain ->
            if (Looper.myLooper() === main && pending?.view === chain.thisObject && chain.args[0] == true) {
                replay.run()
            }
            chain.proceed()
        }
        ModernHook.onGenerationRetired {
            if (Looper.myLooper() === main) replay.run() else handler.post(replay)
        }
    }

    companion object {
        private const val STATUS_BAR_SHADE = 0

        fun install(loader: ClassLoader): NightModeShadeRendering? = runCatching {
            NightModeShadeRendering().apply { hook(loader) }
        }.onFailure {
            HookEntry.log("NIGHT_MODE_SHADE_RENDERING_UNAVAILABLE " + it.javaClass.simpleName + ": " + it.message)
        }.getOrNull()
    }
}
