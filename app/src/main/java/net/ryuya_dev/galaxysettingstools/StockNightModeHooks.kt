package net.ryuya_dev.galaxysettingstools

import android.app.Application
import android.app.UiModeManager
import android.content.res.Configuration
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.Trace
import android.view.View
import net.ryuya_dev.galaxysettingstools.compat.SettingsDexResolvers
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
        val dex = SettingsDexResolvers.resolveStockNightMode(app)
        val managerFieldName = dex?.managerField ?: "val\$uiModeManager"
        val modeFieldName = dex?.modeField ?: "val\$value"
        val prefFieldName = dex?.clickedPrefField ?: "f\$0"
        val valueFieldName = dex?.clickedValueField ?: "f\$1"
        SettingsFeatureContracts.nightMode(
            loader = loader,
            resolvedCallbackClass = dex?.callbackClass,
            resolvedManagerField = managerFieldName,
            resolvedModeField = modeFieldName,
            resolvedClickClass = dex?.clickLambdaClass,
            resolvedPrefField = prefFieldName,
            resolvedValueField = valueFieldName,
        )
        val controller = loader.loadClass(
            "com.samsung.android.settings.display.controller.SecDarkModePreferenceController"
        )
        val callback = loader.loadClass(dex?.callbackClass ?: (controller.name + "\$1"))
        val run = callback.getDeclaredMethod("run")
        val managerField = callback.getDeclaredField(managerFieldName).apply { isAccessible = true }
        val modeField = callback.getDeclaredField(modeFieldName).apply { isAccessible = true }
        val setNightMode = UiModeManager::class.java.getDeclaredMethod("setNightMode", Int::class.javaPrimitiveType)
        check(setNightMode.returnType == Void.TYPE)
        val main = Looper.getMainLooper()
        var manualRequest: Request? = null
        val selected = controller.getDeclaredMethod("getSelectedValue")
        val scheduled = controller.getDeclaredMethod("isDarkModeScheduled").apply { isAccessible = true }
        val radio = loader.loadClass("com.samsung.android.settings.widget.SecHorizontalRadioPreference")
        val click = loader.loadClass(dex?.clickLambdaClass ?: (radio.name + "\$\$ExternalSyntheticLambda2"))
        val onClick = click.getDeclaredMethod("onClick", View::class.java)
        val clickedPreference = click.getDeclaredField(prefFieldName).apply { isAccessible = true }
        val clickedValue = click.getDeclaredField(valueFieldName).apply { isAccessible = true }
        val viewBinding = radio.getDeclaredField("mViewBoundListener").apply { isAccessible = true }
        val boundController = viewBinding.type.declaredFields
            .singleOrNull { controller.isAssignableFrom(it.type) }
            ?.apply { isAccessible = true }
            ?: viewBinding.type.getDeclaredField("f\$0").apply { isAccessible = true }
        val currentValue = radio.getDeclaredField("mCurrentValue").apply { isAccessible = true }
        val readValue = currentValue.type.getMethod("getValue")

        ModernHook.aroundMethod(onClick) { chain ->
            val source = chain.thisObject
            val view = chain.args[0] as? View
            if (source == null || view?.isEnabled != true || !view.isAttachedToWindow ||
                Looper.myLooper() !== main || !hasRecentSelection()
            ) return@aroundMethod chain.proceed()

            val preference = clickedPreference.get(source)
            val binding = viewBinding.get(preference) ?: return@aroundMethod chain.proceed()
            val owner = boundController.get(binding)
            if (!controller.isInstance(owner) || scheduled.invoke(owner) != false) {
                return@aroundMethod chain.proceed()
            }
            val value = clickedValue.get(source)
            val mode = when (value) {
                "0" -> UiModeManager.MODE_NIGHT_NO
                "1" -> UiModeManager.MODE_NIGHT_YES
                else -> return@aroundMethod chain.proceed()
            }

            if (mode == lastRequestedMode ||
                (readValue.invoke(currentValue.get(preference)) != value && selected.invoke(owner) != value)
            ) return@aroundMethod chain.proceed()

            // A genuine click can select the already displayed or committed value while a
            // different selection is crossing processes. Retain its intent through the stock UI.
            val beforeClick = generation.get()
            val result = chain.proceed()
            val manager = app.getSystemService(UiModeManager::class.java)
            if (generation.get() == beforeClick && manager != null && submit(app, Request(manager, mode))) {
                HookEntry.log("NIGHT_MODE_RAPID_SELECTION_RECOVERED")
            }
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
        ModernHook.deoptimize(onClick)
        ModernHook.deoptimize(run)
    }.onFailure {
        HookEntry.log("NIGHT_MODE_HOOK " + it.javaClass.simpleName + ": " + it.message)
    }

    fun readyForHotReload(): Boolean = outstanding.get() == 0

    fun close() {
        followupHandler.removeCallbacksAndMessages(null)
        worker.shutdown()
    }

    private fun hasRecentSelection() = lastRequestedAt != 0L &&
        SystemClock.uptimeMillis() - lastRequestedAt in 0L..1_200L

    private fun submit(app: Application, request: Request): Boolean {
        val desired = if (request.mode == UiModeManager.MODE_NIGHT_YES) {
            Configuration.UI_MODE_NIGHT_YES
        } else {
            Configuration.UI_MODE_NIGHT_NO
        }
        val current = app.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        if (request.mode == lastRequestedMode && hasRecentSelection() &&
            (outstanding.get() > 0 || current == desired)
        ) return true
        if (!enqueue(app, request, desired)) return false
        expectedWindowMode = if (current != desired) desired else Configuration.UI_MODE_NIGHT_UNDEFINED
        windowExpiresAt = SystemClock.uptimeMillis() + 1_000L
        return true
    }

    private fun enqueue(app: Application, request: Request, desired: Int): Boolean {
        val requestedAt = SystemClock.uptimeMillis()
        val consecutive = hasRecentSelection()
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
