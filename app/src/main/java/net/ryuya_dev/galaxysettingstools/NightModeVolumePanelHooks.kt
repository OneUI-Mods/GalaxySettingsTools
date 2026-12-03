package net.ryuya_dev.galaxysettingstools

import android.app.Application
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.Trace
import java.lang.ref.WeakReference

internal class NightModeVolumePanelHooks private constructor() {
    private var nightUiMode = 0
    private var expiresAt = 0L

    fun configurationChanged(changes: Int, nightUiMode: Int) {
        if (changes == 0) return
        this.nightUiMode = nightUiMode
        expiresAt = SystemClock.uptimeMillis() + 650L
    }

    private fun hook(app: Application, loader: ClassLoader) {
        val dialog = loader.loadClass("com.android.systemui.volume.SamsungVolumeDialogImpl")
        val callbacks = dialog.getDeclaredField("callbacks").apply { isAccessible = true }
        val callback = callbacks.type
        val owner = callback.getDeclaredField("this\$0").apply { isAccessible = true }
        val panel = dialog.getDeclaredField("volumePanel").apply { isAccessible = true }
        val configurationChanged = callback.getDeclaredMethod("onConfigurationChanged").apply { isAccessible = true }
        val destroy = dialog.getDeclaredMethod("destroy")
        val state = panel.type.getDeclaredMethod("getVolumePanelCurrentState")
        val isVisible = listOf(
            "isShowing", "isShowingSubDisplayVolumePanel", "isAnimating",
            "isShowingVolumeLimiterDialog", "isShowingVolumeSafetyWarningDialog",
            "isShowingVolumeCsd100WarningDialog",
        ).map { state.returnType.getDeclaredMethod(it) }
        val action = loader.loadClass("com.samsung.systemui.splugins.volume.VolumePanelAction")
        val actionType = action.getDeclaredMethod("getActionType")
        val dispatch = panel.type.getDeclaredMethod("dispatch", action, Boolean::class.javaPrimitiveType)
        val main = Looper.getMainLooper()
        val handler = Handler(main)

        var pending: WeakReference<Any>? = null
        var pendingMode = 0
        var replaying = false

        val replay = object : Runnable {
            override fun run() {
                handler.removeCallbacks(this)
                val target = pending?.get()
                pending = null
                pendingMode = 0
                if (target == null) return

                replaying = true
                Trace.beginSection("SettingsTools#refreshHiddenVolumePanel")
                try {
                    runCatching { configurationChanged.invoke(target) }.onFailure {
                        HookEntry.log("NIGHT_MODE_VOLUME_REFRESH_FAILED " + it.javaClass.simpleName)
                    }
                } finally {
                    Trace.endSection()
                    replaying = false
                }
            }
        }

        ModernHook.aroundMethod(configurationChanged) { chain ->
            if (Looper.myLooper() !== main || replaying) return@aroundMethod chain.proceed()
            val target = chain.thisObject ?: return@aroundMethod chain.proceed()
            val pendingTarget = pending?.get()
            val matchesTheme = nightUiMode != 0 && SystemClock.uptimeMillis() <= expiresAt &&
                app.resources.configuration.uiMode == nightUiMode
            if (matchesTheme) {
                val current = state.invoke(panel.get(owner.get(target)))
                if (current != null && isVisible.none { it.invoke(current) == true }) {
                    if (pendingTarget === target && pendingMode == nightUiMode) {
                        HookEntry.log("NIGHT_MODE_HIDDEN_VOLUME_COALESCED")
                        return@aroundMethod null
                    }
                    if (pendingTarget != null && pendingTarget !== target) replay.run()
                    handler.removeCallbacks(replay)
                    pending = WeakReference(target)
                    pendingMode = nightUiMode
                    if (handler.postDelayed(replay, NightModeTransitionHooks.HIDDEN_REFRESH_TIMEOUT_MS)) {
                        HookEntry.log("NIGHT_MODE_HIDDEN_VOLUME_DEFERRED")
                        return@aroundMethod null
                    }
                }
            }

            if (pendingTarget === target || pending?.get() === target) {
                handler.removeCallbacks(replay)
                pending = null
                pendingMode = 0
            }
            chain.proceed()
        }

        ModernHook.aroundMethod(dispatch) { chain ->
            if (Looper.myLooper() === main) {
                val target = pending?.get()
                if (target != null && panel.get(owner.get(target)) === chain.thisObject) {
                    val type = actionType.invoke(chain.args[0]) as? Enum<*>
                    if (type != null && (type.name == "ACTION_PANEL_SHOW" || type.name.startsWith("ACTION_SHOW_"))) {
                        replay.run()
                    }
                }
            }
            chain.proceed()
        }

        ModernHook.aroundMethod(destroy) { chain ->
            if (Looper.myLooper() === main && pending?.get() === callbacks.get(chain.thisObject)) {
                handler.removeCallbacks(replay)
                pending = null
                pendingMode = 0
            }
            chain.proceed()
        }

        ModernHook.onGenerationRetired {
            if (Looper.myLooper() === main) replay.run() else handler.post(replay)
        }
    }

    companion object {

        fun install(app: Application, loader: ClassLoader): NightModeVolumePanelHooks? = runCatching {
            NightModeVolumePanelHooks().apply { hook(app, loader) }
        }.onFailure {
            HookEntry.log("NIGHT_MODE_VOLUME_HOOK " + it.javaClass.simpleName + ": " + it.message)
        }.getOrNull()
    }
}
