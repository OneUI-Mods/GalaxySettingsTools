package dev.ryuya.galaxysettingstools

import android.content.res.Configuration
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.Trace
import android.view.View
import android.view.ViewTreeObserver

internal class NightModeNotificationHooks private constructor() {
    private val main = Looper.getMainLooper()
    private val handler = Handler(main)
    private val rows = LinkedHashSet<View>()
    private var nextNightMode = Configuration.UI_MODE_NIGHT_UNDEFINED
    private var expiresAt = 0L

    fun configurationChanged(changes: Int, nightUiMode: Int) {
        if (changes == 0) return
        nextNightMode = nightUiMode and Configuration.UI_MODE_NIGHT_MASK
        expiresAt = SystemClock.uptimeMillis() + 500L
    }

    private fun hook(loader: ClassLoader) {
        val coordinator = loader.loadClass(
            "com.android.systemui.statusbar.notification.collection.coordinator.ViewConfigCoordinator"
        )
        val rowClass = loader.loadClass("com.android.systemui.statusbar.notification.row.ExpandableNotificationRow")
        val stackClass = loader.loadClass(
            "com.android.systemui.statusbar.notification.stack.NotificationStackScrollLayout"
        )
        val updateNotifications = coordinator.getDeclaredMethod("updateNotificationsOnUiModeChanged")
        val updateRow = rowClass.getDeclaredMethod("onUiModeChanged").apply { isAccessible = true }
        val isHeadsUp = rowClass.getDeclaredMethod("isHeadsUpState")
        val removed = rowClass.getDeclaredField("mRemoved").apply { isAccessible = true }
        val expanded = stackClass.getDeclaredField("mIsExpanded").apply { isAccessible = true }
        val opening = stackClass.getDeclaredField("mWillExpand").apply { isAccessible = true }
        val pinned = stackClass.getDeclaredField("mInHeadsUpPinnedMode").apply { isAccessible = true }
        val state = stackClass.getDeclaredField("mStatusBarState").apply { isAccessible = true }
        val shadeExpanded = stackClass.getDeclaredMethod("setIsExpanded", Boolean::class.javaPrimitiveType)

        var capturing = false
        var stack: View? = null
        var observer: ViewTreeObserver? = null
        var preDraw: ViewTreeObserver.OnPreDrawListener? = null

        fun collapsed(view: View): Boolean = view.isAttachedToWindow &&
            !expanded.getBoolean(view) && !opening.getBoolean(view) && !pinned.getBoolean(view) &&
            state.getInt(view) == STATUS_BAR_SHADE

        fun findCollapsedStack(row: View): View? {
            var view: View? = row
            while (view != null) {
                if (rowClass.isInstance(view) && isHeadsUp.invoke(view) == true) return null
                if (stackClass.isInstance(view)) return view.takeIf(::collapsed)
                view = view.parent as? View
            }
            return null
        }

        val replay = object : Runnable {
            override fun run() {
                handler.removeCallbacks(this)
                observer?.takeIf { it.isAlive }?.let { current ->
                    preDraw?.let(current::removeOnPreDrawListener)
                }
                observer = null
                preDraw = null
                stack = null
                if (rows.isEmpty()) return

                val outer = capturing
                capturing = false
                Trace.beginSection("SettingsTools#updateHiddenNotifications")
                try {
                    while (rows.isNotEmpty()) {
                        val row = rows.first()
                        rows.remove(row)
                        if (!removed.getBoolean(row)) {
                            runCatching { updateRow.invoke(row) }.onFailure {
                                HookEntry.log("NIGHT_MODE_NOTIFICATION_REFRESH_FAILED " + it.javaClass.simpleName)
                            }
                        }
                    }
                } finally {
                    Trace.endSection()
                    capturing = outer
                }
            }
        }

        fun schedule(view: View) {
            if (stack != null) return
            val tree = view.viewTreeObserver
            val listener = ViewTreeObserver.OnPreDrawListener {
                if (!collapsed(view) || rows.any { findCollapsedStack(it) !== view }) replay.run()
                true
            }
            stack = view
            observer = tree
            preDraw = listener
            tree.addOnPreDrawListener(listener)
            handler.postDelayed(replay, REFRESH_DELAY_MS)
        }

        ModernHook.aroundMethod(updateNotifications) { chain ->
            if (Looper.myLooper() !== main || nextNightMode == Configuration.UI_MODE_NIGHT_UNDEFINED ||
                SystemClock.uptimeMillis() > expiresAt
            ) return@aroundMethod chain.proceed()

            val outer = capturing
            val previousSize = rows.size
            capturing = true
            nextNightMode = Configuration.UI_MODE_NIGHT_UNDEFINED
            try {
                chain.proceed()
            } finally {
                capturing = outer
                val added = rows.size - previousSize
                if (added > 0) HookEntry.log("NIGHT_MODE_HIDDEN_NOTIFICATIONS_DEFERRED count=$added")
            }
        }

        ModernHook.aroundMethod(updateRow) { chain ->
            if (Looper.myLooper() !== main) return@aroundMethod chain.proceed()
            val row = chain.thisObject as? View ?: return@aroundMethod chain.proceed()
            if (capturing && !removed.getBoolean(row)) {
                val target = findCollapsedStack(row)
                if (target != null && (stack == null || stack === target)) {
                    schedule(target)
                    rows.add(row)
                    return@aroundMethod null
                }
            }
            rows.remove(row)
            chain.proceed()
        }

        ModernHook.aroundMethod(shadeExpanded) { chain ->
            if (Looper.myLooper() === main && chain.args[0] == true && stack === chain.thisObject) replay.run()
            chain.proceed()
        }

        ModernHook.onGenerationRetired {
            if (Looper.myLooper() === main) replay.run() else handler.post(replay)
        }
        ModernHook.deoptimize(updateNotifications)
    }

    companion object {
        private const val STATUS_BAR_SHADE = 0
        private const val REFRESH_DELAY_MS = 200L

        fun install(loader: ClassLoader): NightModeNotificationHooks? = runCatching {
            NightModeNotificationHooks().apply { hook(loader) }
        }.onFailure {
            HookEntry.log("NIGHT_MODE_NOTIFICATION_HOOK " + it.javaClass.simpleName + ": " + it.message)
        }.getOrNull()
    }
}
