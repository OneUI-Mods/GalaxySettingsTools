package dev.ryuya.galaxysettingstools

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
            update.callback.invoke(owner, update.configuration)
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
            if (nightUiMode == 0 || configuration.uiMode != nightUiMode ||
                SystemClock.uptimeMillis() > expiresAt || view == null ||
                !view.isAttachedToWindow || view.isShown || listening.getBoolean(owner) || expanded.getBoolean(owner)
            ) return@aroundMethod chain.proceed()

            val observer = view.viewTreeObserver
            if (!observer.isAlive) return@aroundMethod chain.proceed()
            val listener = ViewTreeObserver.OnPreDrawListener {
                if (view.isShown) refresh(owner, "visible")
                true
            }
            pending[owner] = Deferred(callback, Configuration(configuration), observer, listener)
            observer.addOnPreDrawListener(listener)
            if (pending.size == 1 && !handler.postDelayed(timeout, REFRESH_DELAY_MS)) {
                discard(owner)
                return@aroundMethod chain.proceed()
            }
            HookEntry.log("NIGHT_MODE_QUICK_PANEL_DEFERRED " + owner.javaClass.simpleName)
            null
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

        ModernHook.onGenerationRetired {
            if (Looper.myLooper() === main) refreshAll() else handler.post(timeout)
        }
    }

    companion object {
        private const val REFRESH_DELAY_MS = 180L

        fun install(loader: ClassLoader): NightModeQuickPanelHooks? = runCatching {
            NightModeQuickPanelHooks().apply { hook(loader) }
        }.onFailure {
            HookEntry.log("NIGHT_MODE_QUICK_PANEL_HOOK " + it.javaClass.simpleName + ": " + it.message)
        }.getOrNull()
    }
}
