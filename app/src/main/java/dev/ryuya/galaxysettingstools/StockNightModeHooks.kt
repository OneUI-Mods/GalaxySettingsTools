package dev.ryuya.galaxysettingstools

import android.app.Application
import android.app.UiModeManager
import android.content.res.Configuration
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.Trace
import android.view.MotionEvent
import android.view.View
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

internal class StockNightModeHooks {
    private data class Request(val manager: UiModeManager, val mode: Int)

    private val outstanding = AtomicInteger()
    private val generation = AtomicLong()
    private val followupHandler = Handler(Looper.getMainLooper())
    private var lastRequestedAt = 0L
    private var lastRequestedMode = 0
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
        val controller = loader.loadClass(
            "com.samsung.android.settings.display.controller.SecDarkModePreferenceController"
        )
        val callback = loader.loadClass(controller.name + "\$1")
        val run = callback.getDeclaredMethod("run")
        val managerField = callback.getDeclaredField("val\$uiModeManager").apply { isAccessible = true }
        val modeField = callback.getDeclaredField("val\$value").apply { isAccessible = true }
        val setNightMode = UiModeManager::class.java.getDeclaredMethod("setNightMode", Int::class.javaPrimitiveType)
        val main = Looper.getMainLooper()
        var manualRequest: Request? = null
        val select = controller.getDeclaredMethod("setSelectedValue", String::class.java)
        val selected = controller.getDeclaredMethod("getSelectedValue")
        val scheduled = controller.getDeclaredMethod("isDarkModeScheduled").apply { isAccessible = true }
        val radio = loader.loadClass("com.samsung.android.settings.widget.SecHorizontalRadioPreference")
        val touch = loader.loadClass(radio.name + "\$\$ExternalSyntheticLambda0")
        val onTouch = touch.getDeclaredMethod("onTouch", View::class.java, MotionEvent::class.java)
        val touchPreference = touch.getDeclaredField("f\$0").apply { isAccessible = true }
        val viewBinding = radio.getDeclaredField("mViewBoundListener").apply { isAccessible = true }
        val boundController = viewBinding.type.getDeclaredField("f\$0").apply { isAccessible = true }
        val currentValue = radio.getDeclaredField("mCurrentValue").apply { isAccessible = true }
        val readValue = currentValue.type.getMethod("getValue")
        val lightOption = app.resources.getIdentifier("item1", "id", app.packageName)
        val darkOption = app.resources.getIdentifier("item2", "id", app.packageName)

        ModernHook.aroundMethod(select) { chain ->
            val owner = chain.thisObject
            val value = chain.args[0]
            if (Looper.myLooper() !== main || owner == null || !hasPendingSelection() ||
                (value != "0" && value != "1") || scheduled.invoke(owner) != false ||
                selected.invoke(owner) != value
            ) return@aroundMethod chain.proceed()

            val mode = if (value == "1") UiModeManager.MODE_NIGHT_YES else UiModeManager.MODE_NIGHT_NO
            if (mode == lastRequestedMode) return@aroundMethod true
            val manager = app.getSystemService(UiModeManager::class.java)
            if (manager != null && submit(app, Request(manager, mode))) true else chain.proceed()
        }

        ModernHook.aroundMethod(onTouch) { chain ->
            val source = chain.thisObject
            val view = chain.args[0] as? View
            val event = chain.args[1] as? MotionEvent
            if (source == null || view == null || event?.actionMasked != MotionEvent.ACTION_UP ||
                Looper.myLooper() !== main || !hasPendingSelection()
            ) return@aroundMethod chain.proceed()

            val preference = touchPreference.get(source)
            val binding = viewBinding.get(preference) ?: return@aroundMethod chain.proceed()
            val owner = boundController.get(binding)
            if (!controller.isInstance(owner) || scheduled.invoke(owner) != false ||
                !view.isEnabled || !view.isAttachedToWindow
            ) return@aroundMethod chain.proceed()
            val value = when (view.id) {
                lightOption -> "0"
                darkOption -> "1"
                else -> return@aroundMethod chain.proceed()
            }
            val mode = if (value == "1") UiModeManager.MODE_NIGHT_YES else UiModeManager.MODE_NIGHT_NO
            if (mode == lastRequestedMode || (readValue.invoke(currentValue.get(preference)) != value &&
                    selected.invoke(owner) != value)
            ) {
                return@aroundMethod chain.proceed()
            }

            // The widget can suppress onPreferenceChange when a physical tap selects its
            // already displayed value while an opposite request is waiting on the fade.
            val beforeClick = generation.get()
            val result = chain.proceed()
            val manager = app.getSystemService(UiModeManager::class.java)
            if (generation.get() == beforeClick && manager != null) submit(app, Request(manager, mode))
            result
        }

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
            if (submit(app, request)) null else chain.proceed()
        }
        ModernHook.deoptimize(onTouch)
        ModernHook.deoptimize(select)
        ModernHook.deoptimize(run)
    }.onFailure {
        HookEntry.log("NIGHT_MODE_HOOK " + it.javaClass.simpleName + ": " + it.message)
    }

    fun readyForHotReload(): Boolean = outstanding.get() == 0

    fun close() {
        followupHandler.removeCallbacksAndMessages(null)
        worker.shutdown()
    }

    private fun hasPendingSelection() = outstanding.get() > 0 &&
        SystemClock.uptimeMillis() - lastRequestedAt in 0L..1_200L

    private fun submit(app: Application, request: Request): Boolean {
        val desired = if (request.mode == UiModeManager.MODE_NIGHT_YES) {
            Configuration.UI_MODE_NIGHT_YES
        } else {
            Configuration.UI_MODE_NIGHT_NO
        }
        val current = app.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        if (!enqueue(app, request, desired)) return false
        expectedWindowMode = if (current != desired) desired else Configuration.UI_MODE_NIGHT_UNDEFINED
        windowExpiresAt = SystemClock.uptimeMillis() + 1_000L
        return true
    }

    private fun enqueue(app: Application, request: Request, desired: Int): Boolean {
        val requestedAt = SystemClock.uptimeMillis()
        val consecutive = requestedAt - lastRequestedAt in 0L..1_200L
        val requestGeneration = generation.incrementAndGet()
        lastRequestedAt = requestedAt
        lastRequestedMode = request.mode
        outstanding.incrementAndGet()
        try {
            worker.execute {
                if (consecutive) {
                    // Only a follow-up can reverse an active fade. The first press goes straight to WM.
                    NightModeFadeCue.send(app, desired, requestedAt) { delay ->
                        val apply = Runnable {
                            try {
                                worker.execute {
                                    try {
                                        if (generation.get() == requestGeneration) applyMode(request)
                                    } finally {
                                        outstanding.decrementAndGet()
                                    }
                                }
                            } catch (_: RejectedExecutionException) {
                                outstanding.decrementAndGet()
                            }
                        }
                        if (delay == 0L || !followupHandler.postDelayed(apply, delay)) apply.run()
                    }
                } else {
                    try {
                        applyMode(request)
                    } finally {
                        outstanding.decrementAndGet()
                    }
                }
            }
            return true
        } catch (_: RejectedExecutionException) {
            outstanding.decrementAndGet()
            return false
        }
    }

    private fun applyMode(request: Request) {
        Trace.beginSection("SettingsTools#applyNightMode")
        try {
            request.manager.setNightMode(request.mode)
        } catch (failure: RuntimeException) {
            HookEntry.log("NIGHT_MODE_APPLY_FAILED " + failure.javaClass.simpleName + ": " + failure.message)
        } finally {
            Trace.endSection()
        }
    }
}
