package net.ryuya_dev.galaxysettingstools

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.Trace
import android.view.Display
import android.view.View
import android.view.ViewTreeObserver
import net.ryuya_dev.galaxysettingstools.compat.SystemUiDexResolvers
import java.lang.ref.WeakReference

internal class NightModeShadeRendering private constructor() {
    private data class Theme(val uiMode: Int, val deadline: Long)

    private class Pending(val view: View, val tree: ViewTreeObserver) {
        var colors: Any? = null
        var children: Any? = null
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

    private fun hook(app: Context, loader: ClassLoader) {
        val dex = SystemUiDexResolvers.resolveNightModeShade(app)
        val stack = loader.loadClass("com.android.systemui.statusbar.notification.stack.NotificationStackScrollLayout")
        val controller = loader.loadClass(stack.name + "Controller")
        val listener = loader.loadClass(dex?.listenerClass ?: (controller.name + "\$10"))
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
        val expandedHeight = stack.getDeclaredField("mExpandedHeight").apply { isAccessible = true }
        val visibleFlags = listOf(
            "mIsExpanded", "mWillExpand", "mIsExpansionChanging", "mInHeadsUpPinnedMode",
            "mHeadsUpAnimatingAway", "mPulsing",
        ).map { stack.getDeclaredField(it).apply { isAccessible = true } }
        var pending: Pending? = null
        var replaying = false
        var redrawOnce: WeakReference<View>? = null

        fun collapsed(view: View): Boolean = view.isAttachedToWindow &&
            view.display?.displayId == Display.DEFAULT_DISPLAY &&
            status.getInt(view) == STATUS_BAR_SHADE && expandedHeight.getFloat(view) == 0f && visibleFlags.none { it.getBoolean(view) }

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
                        work.children?.let { callback ->
                            if (collapsed(work.view)) {
                                redrawOnce = WeakReference(work.view)
                                requestChildren.invoke(work.view)
                            } else {
                                // When the shade is about to appear, compute positions before
                                // this traversal draws the now visible rows.
                                onChildrenPreDraw.invoke(callback)
                            }
                        }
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

        fun defer(view: View, delay: Long): Pending? {
            pending?.takeIf { it.view === view }?.let { return it }
            replay.run()
            val tree = view.viewTreeObserver
            if (!tree.isAlive || !handler.postDelayed(replay, delay)) {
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

            val work = defer(view, NightModeTransitionHooks.HIDDEN_REFRESH_TIMEOUT_MS)
                ?: return@aroundMethod chain.proceed()
            if (work.colors == null && work.children != null) {
                handler.removeCallbacks(replay)
                if (!handler.postDelayed(replay, NightModeTransitionHooks.HIDDEN_REFRESH_TIMEOUT_MS)) {
                    replay.run()
                    return@aroundMethod chain.proceed()
                }
            }
            work.colors = callback
            HookEntry.log("NIGHT_MODE_SHADE_COLORS_DEFERRED")
            null
        }
        ModernHook.aroundMethod(onChildrenPreDraw) { chain ->
            if (replaying || Looper.myLooper() !== main) return@aroundMethod chain.proceed()
            val callback = chain.thisObject ?: return@aroundMethod chain.proceed()
            val view = preDrawOwner.get(callback) as? View ?: return@aroundMethod chain.proceed()
            if (redrawOnce?.get() === view) {
                redrawOnce = null
                return@aroundMethod chain.proceed()
            }
            if (!childrenRequested.getBoolean(view) || !collapsed(view) || view.visibility == View.GONE) {
                return@aroundMethod chain.proceed()
            }
            val themeChange = active(view) != null
            val tree = view.viewTreeObserver
            if (!tree.isAlive) return@aroundMethod chain.proceed()
            val delay = if (themeChange) NightModeTransitionHooks.HIDDEN_REFRESH_TIMEOUT_MS else CLOSED_LAYOUT_DELAY_MS
            val work = defer(view, delay) ?: return@aroundMethod chain.proceed()

            // The collapsed stack has no rows on screen. Coalesce layout requests while
            // preserving the real ViewRoot draw and flushing the current rows when shown.
            tree.removeOnPreDrawListener(callback as ViewTreeObserver.OnPreDrawListener)
            childrenRequested.setBoolean(view, false)
            if (work.children == null) {
                Trace.beginSection("SettingsTools#coalesceHiddenShadeLayout")
                Trace.endSection()
            }
            work.children = callback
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
        private const val CLOSED_LAYOUT_DELAY_MS = 120L

        fun install(app: Context, loader: ClassLoader): NightModeShadeRendering? = runCatching {
            NightModeShadeRendering().apply { hook(app, loader) }
        }.onFailure {
            HookEntry.log("NIGHT_MODE_SHADE_RENDERING_UNAVAILABLE " + it.javaClass.simpleName + ": " + it.message)
        }.getOrNull()
    }
}
