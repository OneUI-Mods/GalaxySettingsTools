package net.ryuya_dev.galaxysettingstools

import android.content.res.Configuration
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.Trace
import android.view.View
import android.view.ViewTreeObserver
import java.lang.reflect.Method

internal class NightModeQuickPanelHooks private constructor() {
    private data class Deferred(
        val callback: Method,
        val receiver: Any,
        val configuration: Configuration,
        val observer: ViewTreeObserver,
        val preDraw: ViewTreeObserver.OnPreDrawListener,
    )

    private val main = Looper.getMainLooper()
    private val handler = Handler(main)
    private var nightUiMode = 0
    private var expiresAt = 0L
    private val pending = LinkedHashMap<Any, Deferred>()
    private var replaying = false
    private val timeout = Runnable { refreshAll() }

    fun configurationChanged(changes: Int, nightUiMode: Int) {
        if (changes == 0) return
        this.nightUiMode = nightUiMode
        expiresAt = SystemClock.uptimeMillis() + 500L
    }

    private fun discard(owner: Any): Deferred? {
        val update = pending.remove(owner) ?: return null
        if (update.observer.isAlive) update.observer.removeOnPreDrawListener(update.preDraw)
        if (pending.isEmpty()) handler.removeCallbacks(timeout)
        return update
    }

    private fun refresh(owner: Any, reason: String) {
        val update = discard(owner) ?: return
        val outer = replaying
        replaying = true
        Trace.beginSection("SettingsTools#refreshHiddenQuickPanel")
        try {
            update.callback.invoke(update.receiver, update.configuration)
            HookEntry.log("NIGHT_MODE_QUICK_PANEL_REFRESHED " + owner.javaClass.simpleName + " " + reason)
        } catch (failure: ReflectiveOperationException) {
            HookEntry.log("NIGHT_MODE_QUICK_PANEL_REFRESH_FAILED " + failure.javaClass.simpleName)
        } finally {
            Trace.endSection()
            replaying = outer
        }
    }

    private fun refreshAll() {
        for (owner in pending.keys.toList()) refresh(owner, "deferred")
    }

    private fun matchesNightChange(configuration: Configuration): Boolean =
        nightUiMode != 0 && configuration.uiMode == nightUiMode &&
            SystemClock.uptimeMillis() <= expiresAt

    private fun defer(
        owner: Any,
        receiver: Any,
        callback: Method,
        configuration: Configuration,
        view: View,
        visible: () -> Boolean,
    ): Boolean {
        val observer = view.viewTreeObserver
        if (!observer.isAlive) return false
        val listener = ViewTreeObserver.OnPreDrawListener {
            if (visible()) refresh(owner, "visible")
            true
        }
        pending[owner] = Deferred(callback, receiver, Configuration(configuration), observer, listener)
        observer.addOnPreDrawListener(listener)
        if (pending.size == 1 && !handler.postDelayed(timeout, NightModeTransitionHooks.HIDDEN_REFRESH_TIMEOUT_MS)) {
            discard(owner)
            return false
        }
        HookEntry.log("NIGHT_MODE_QUICK_PANEL_DEFERRED " + owner.javaClass.simpleName)
        return true
    }

    private fun hook(loader: ClassLoader) {
        val base = loader.loadClass("com.android.systemui.qs.SecQSPanelControllerBase")
        val callbacks = listOf("SecQSPanelController", "SecQuickQSPanelController").map { name ->
            loader.loadClass("com.android.systemui.qs.$name")
                .getDeclaredMethod("onConfigurationChanged", Configuration::class.java)
                .apply { isAccessible = true }
        }
        val getView = base.getDeclaredMethod("getView")
        val listening = base.getDeclaredField("mListening").apply { isAccessible = true }
        val expanded = base.getDeclaredField("mExpanded").apply { isAccessible = true }
        val viewDetached = base.getDeclaredMethod("onViewDetached")
        val exposure = listOf("setListening", "setExpanded").map {
            base.getDeclaredMethod(it, Boolean::class.javaPrimitiveType)
        }

        for (callback in callbacks) ModernHook.aroundMethod(callback) { chain ->
            if (Looper.myLooper() !== main || replaying) return@aroundMethod chain.proceed()
            val owner = chain.thisObject ?: return@aroundMethod chain.proceed()
            val configuration = chain.args[0] as Configuration
            val view = getView.invoke(owner) as? View
            discard(owner)
            if (!matchesNightChange(configuration) || view == null ||
                !view.isAttachedToWindow || view.isShown || listening.getBoolean(owner) || expanded.getBoolean(owner)
            ) return@aroundMethod chain.proceed()

            if (defer(owner, owner, callback, configuration, view, view::isShown)) null
            else chain.proceed()
        }

        for (method in exposure) ModernHook.aroundMethod(method) { chain ->
            if (Looper.myLooper() === main && chain.args[0] == true) {
                chain.thisObject?.let { refresh(it, "opening") }
            }
            chain.proceed()
        }
        ModernHook.aroundMethod(viewDetached) { chain ->
            if (Looper.myLooper() === main) chain.thisObject?.let { refresh(it, "detach") }
            chain.proceed()
        }

        runCatching { hookPanelLayout(loader) }.onFailure {
            HookEntry.log("NIGHT_MODE_PANEL_LAYOUT_UNAVAILABLE " + it.javaClass.simpleName)
        }

        ModernHook.onGenerationRetired {
            if (Looper.myLooper() === main) refreshAll() else handler.post(timeout)
        }
    }

    private fun hookPanelLayout(loader: ClassLoader) {
        val controller = loader.loadClass("com.android.systemui.shade.NotificationPanelViewController")
        val listener = loader.loadClass(controller.name + "\$ConfigurationListener")
        val parent = listener.getDeclaredField("this\$0").apply { isAccessible = true }
        val viewField = controller.getDeclaredField("mView").apply { isAccessible = true }
        val state = controller.getDeclaredField("mBarState").apply { isAccessible = true }
        val expanded = controller.getDeclaredMethod("isExpanded")
        val configure = listener.getDeclaredMethod("onConfigChanged", Configuration::class.java)
            .apply { isAccessible = true }
        val tracking = controller.getDeclaredMethod("onTrackingStarted")
        val height = controller.getDeclaredMethod("setExpandedHeightInternal", Float::class.javaPrimitiveType)

        fun visible(owner: Any): Boolean = state.getInt(owner) != BAR_STATE_SHADE || expanded.invoke(owner) != false

        ModernHook.aroundMethod(configure) { chain ->
            if (Looper.myLooper() !== main || replaying) return@aroundMethod chain.proceed()
            val receiver = chain.thisObject ?: return@aroundMethod chain.proceed()
            val owner = parent.get(receiver) ?: return@aroundMethod chain.proceed()
            val configuration = chain.args[0] as Configuration
            val view = viewField.get(owner) as? View
            discard(owner)
            if (!matchesNightChange(configuration) || view?.isAttachedToWindow != true || visible(owner)) {
                return@aroundMethod chain.proceed()
            }

            // This callback reloads dimensions for the closed shade and keyguard. Preserve
            // the stock update before expansion, including a heads-up notification or lockscreen.
            if (defer(owner, receiver, configure, configuration, view) { visible(owner) }) null
            else chain.proceed()
        }
        ModernHook.aroundMethod(tracking) { chain ->
            if (Looper.myLooper() === main) chain.thisObject?.let { refresh(it, "tracking") }
            chain.proceed()
        }
        ModernHook.aroundMethod(height) { chain ->
            if (Looper.myLooper() === main && (chain.args[0] as Float) > 0f) {
                chain.thisObject?.let { refresh(it, "opening") }
            }
            chain.proceed()
        }
    }

    companion object {
        private const val BAR_STATE_SHADE = 0

        fun install(loader: ClassLoader): NightModeQuickPanelHooks? = runCatching {
            NightModeQuickPanelHooks().apply { hook(loader) }
        }.onFailure {
            HookEntry.log("NIGHT_MODE_QUICK_PANEL_HOOK " + it.javaClass.simpleName + ": " + it.message)
        }.getOrNull()
    }
}
