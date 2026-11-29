package dev.ryuya.galaxysettingstools

import android.app.Application
import android.app.UiModeManager
import android.content.res.Configuration
import android.os.Looper
import android.os.SystemClock
import android.os.Trace
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

internal class StockNightModeHooks {
    private data class Request(val manager: UiModeManager, val mode: Int)

    private val outstanding = AtomicInteger()
    private val worker = ThreadPoolExecutor(0, 1, 2, TimeUnit.SECONDS, LinkedBlockingQueue()) {
        Thread(it, "SettingsNightMode")
    }

    private var expectedWindowMode = Configuration.UI_MODE_NIGHT_UNDEFINED
    private var windowExpiresAt = 0L

    fun consumeWindowPreservation(uiMode: Int): Boolean {
        if (expectedWindowMode == Configuration.UI_MODE_NIGHT_UNDEFINED ||
            SystemClock.uptimeMillis() > windowExpiresAt ||
            (uiMode and Configuration.UI_MODE_NIGHT_MASK) != expectedWindowMode
        ) return false

        expectedWindowMode = Configuration.UI_MODE_NIGHT_UNDEFINED
        return true
    }

    fun install(app: Application, loader: ClassLoader) = runCatching {
        val callback = loader.loadClass(
            "com.samsung.android.settings.display.controller.SecDarkModePreferenceController\$1"
        )
        val run = callback.getDeclaredMethod("run")
        val managerField = callback.getDeclaredField("val\$uiModeManager").apply { isAccessible = true }
        val modeField = callback.getDeclaredField("val\$value").apply { isAccessible = true }
        val setNightMode = UiModeManager::class.java.getDeclaredMethod("setNightMode", Int::class.javaPrimitiveType)
        val main = Looper.getMainLooper()
        var manualRequest: Request? = null

        ModernHook.aroundMethod(run) { chain ->
            if (Looper.myLooper() !== main) return@aroundMethod chain.proceed()
            val manager = managerField.get(chain.thisObject) as? UiModeManager
                ?: return@aroundMethod chain.proceed()
            val mode = modeField.getInt(chain.thisObject)
            if (mode != UiModeManager.MODE_NIGHT_NO && mode != UiModeManager.MODE_NIGHT_YES) {
                return@aroundMethod chain.proceed()
            }

            val outer = manualRequest
            manualRequest = Request(manager, mode)
            try {
                chain.proceed()
            } finally {
                manualRequest = outer
            }
        }
        ModernHook.aroundMethod(setNightMode) { chain ->
            if (Looper.myLooper() !== main) return@aroundMethod chain.proceed()
            val request = manualRequest ?: return@aroundMethod chain.proceed()
            if (chain.thisObject !== request.manager || chain.args[0] != request.mode) {
                return@aroundMethod chain.proceed()
            }

            // The stock callback chooses the manual or scheduled path and handles its own UI.
            manualRequest = null
            val desired = if (request.mode == UiModeManager.MODE_NIGHT_YES) {
                Configuration.UI_MODE_NIGHT_YES
            } else {
                Configuration.UI_MODE_NIGHT_NO
            }
            val current = app.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
            if (!enqueue(request)) return@aroundMethod chain.proceed()
            expectedWindowMode = if (current != desired) desired else Configuration.UI_MODE_NIGHT_UNDEFINED
            windowExpiresAt = SystemClock.uptimeMillis() + 1_000L
            null
        }
        ModernHook.deoptimize(run)
    }.onFailure {
        HookEntry.log("NIGHT_MODE_HOOK " + it.javaClass.simpleName + ": " + it.message)
    }

    fun readyForHotReload(): Boolean = outstanding.get() == 0

    fun close() = worker.shutdown()

    private fun enqueue(request: Request): Boolean {
        outstanding.incrementAndGet()
        try {
            worker.execute {
                Trace.beginSection("SettingsTools#applyNightMode")
                try {
                    request.manager.setNightMode(request.mode)
                } catch (failure: RuntimeException) {
                    HookEntry.log("NIGHT_MODE_APPLY_FAILED " + failure.javaClass.simpleName + ": " + failure.message)
                } finally {
                    Trace.endSection()
                    outstanding.decrementAndGet()
                }
            }
            return true
        } catch (_: RejectedExecutionException) {
            outstanding.decrementAndGet()
            return false
        }
    }
}
