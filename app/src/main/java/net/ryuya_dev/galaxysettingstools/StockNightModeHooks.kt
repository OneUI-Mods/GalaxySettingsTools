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
import net.ryuya_dev.galaxysettingstools.compat.SettingsDexResolvers.DARK_CONTROLLER_CLASS
import net.ryuya_dev.galaxysettingstools.compat.SettingsDexResolvers.HORIZONTAL_RADIO_CLASS
import java.lang.reflect.Field
import java.lang.reflect.Method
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
        val core = resolveCoreBindings(loader, SettingsDexResolvers.resolveStockNightModeCore(app))
        val main = Looper.getMainLooper()
        var manualRequest: Request? = null
        val runHook = ModernHook.Around { chain ->
            if (Looper.myLooper() !== main) return@Around chain.proceed()
            val manager = core.managerField.get(chain.thisObject) as? UiModeManager
                ?: return@Around chain.proceed()
            val mode = core.modeField.getInt(chain.thisObject)
            if (mode != UiModeManager.MODE_NIGHT_NO && mode != UiModeManager.MODE_NIGHT_YES) {
                return@Around chain.proceed()
            }

            val outer = manualRequest
            manualRequest = Request(manager, mode)
            try {
                chain.proceed()
            } finally {
                manualRequest = outer
            }
        }
        val setNightModeHook = ModernHook.Around { chain ->
            if (Looper.myLooper() !== main) return@Around chain.proceed()
            val request = manualRequest ?: return@Around chain.proceed()
            if (chain.thisObject !== request.manager || chain.args[0] != request.mode) {
                return@Around chain.proceed()
            }

            // 手動切り替えとスケジュールの判定や画面の更新は標準のコールバックに任せる。
            manualRequest = null
            if (submit(app, request)) null else chain.proceed()
        }

        installHooks(
            core = core,
            resolveRapidClick = {
                resolveRapidClickBindings(loader, SettingsDexResolvers.resolveStockNightModeRapidClick(app))
            },
            runHook = runHook,
            setNightModeHook = setNightModeHook,
            clickHook = { rapidClickHook(app, main, it) },
            aroundMethod = { method, hook -> ModernHook.aroundMethod(method, hook) },
            deoptimize = { ModernHook.deoptimize(it) },
            onRapidClickSkipped = {
                HookEntry.log("NIGHT_MODE_RAPID_CLICK_SKIPPED " + it.javaClass.simpleName + ": " + it.message)
            },
        )
    }.onFailure {
        HookEntry.log("NIGHT_MODE_HOOK " + it.javaClass.simpleName + ": " + it.message)
    }

    private fun rapidClickHook(app: Application, main: Looper, rapid: Companion.RapidClickBindings) =
        ModernHook.Around { chain ->
            val source = chain.thisObject
            val view = chain.args[0] as? View
            if (source == null || view?.isEnabled != true || !view.isAttachedToWindow ||
                Looper.myLooper() !== main || !hasRecentSelection()
            ) return@Around chain.proceed()

            val preference = rapid.clickedPreference.get(source)
            val binding = rapid.viewBinding.get(preference) ?: return@Around chain.proceed()
            val owner = rapid.boundController.get(binding)
            if (!rapid.controller.isInstance(owner) || rapid.scheduled.invoke(owner) != false) {
                return@Around chain.proceed()
            }
            val value = rapid.clickedValue.get(source)
            val mode = when (value) {
                "0" -> UiModeManager.MODE_NIGHT_NO
                "1" -> UiModeManager.MODE_NIGHT_YES
                else -> return@Around chain.proceed()
            }

            if (mode == lastRequestedMode ||
                (rapid.readValue.invoke(rapid.currentValue.get(preference)) != value &&
                    rapid.selected.invoke(owner) != value)
            ) return@Around chain.proceed()

            // 別の選択をプロセス間で反映中に、表示中または反映済みの値が再選択されることがある。
            // 標準のクリック処理が要求を送らなかった場合だけ、最後の選択を復元する。
            val beforeClick = generation.get()
            val result = chain.proceed()
            val manager = app.getSystemService(UiModeManager::class.java)
            if (generation.get() == beforeClick && manager != null && submit(app, Request(manager, mode))) {
                HookEntry.log("NIGHT_MODE_RAPID_SELECTION_RECOVERED")
            }
            result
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
                    // 連続操作のときだけ進行中のフェードを反転できる。初回は直接切り替える。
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

    companion object {
        internal data class CoreBindings(
            val run: Method,
            val managerField: Field,
            val modeField: Field,
            val setNightMode: Method,
        )

        internal data class RapidClickBindings(
            val onClick: Method,
            val clickedPreference: Field,
            val clickedValue: Field,
            val controller: Class<*>,
            val selected: Method,
            val scheduled: Method,
            val viewBinding: Field,
            val boundController: Field,
            val currentValue: Field,
            val readValue: Method,
        )

        internal fun resolveCoreBindings(
            loader: ClassLoader,
            dex: SettingsDexResolvers.StockNightModeCoreBindings? = null,
        ): CoreBindings {
            val callbackName = dex?.callbackClass ?: "$DARK_CONTROLLER_CLASS\$1"
            val managerFieldName = dex?.managerField ?: "val\$uiModeManager"
            val modeFieldName = dex?.modeField ?: "val\$value"
            SettingsFeatureContracts.nightModeCore(loader, callbackName, managerFieldName, modeFieldName)

            val callback = loader.loadClass(callbackName)
            val setNightMode = UiModeManager::class.java.getDeclaredMethod("setNightMode", Int::class.javaPrimitiveType)
            check(setNightMode.returnType == Void.TYPE)
            return CoreBindings(
                run = callback.getDeclaredMethod("run"),
                managerField = callback.getDeclaredField(managerFieldName).apply { isAccessible = true },
                modeField = callback.getDeclaredField(modeFieldName).apply { isAccessible = true },
                setNightMode = setNightMode,
            )
        }

        internal fun resolveRapidClickBindings(
            loader: ClassLoader,
            dex: SettingsDexResolvers.StockNightModeRapidClickBindings? = null,
        ): RapidClickBindings {
            val clickName = dex?.clickLambdaClass ?: "$HORIZONTAL_RADIO_CLASS\$\$ExternalSyntheticLambda2"
            val prefFieldName = dex?.clickedPrefField ?: "f\$0"
            val valueFieldName = dex?.clickedValueField ?: "f\$1"
            SettingsFeatureContracts.nightModeRapidClick(loader, clickName, prefFieldName, valueFieldName)

            val controller = loader.loadClass(DARK_CONTROLLER_CLASS)
            val radio = loader.loadClass(HORIZONTAL_RADIO_CLASS)
            val click = loader.loadClass(clickName)
            val viewBinding = radio.getDeclaredField("mViewBoundListener").apply { isAccessible = true }
            val boundController = viewBinding.type.declaredFields
                .singleOrNull { controller.isAssignableFrom(it.type) }
                ?: viewBinding.type.getDeclaredField("f\$0")
            val currentValue = radio.getDeclaredField("mCurrentValue").apply { isAccessible = true }
            return RapidClickBindings(
                onClick = click.getDeclaredMethod("onClick", View::class.java),
                clickedPreference = click.getDeclaredField(prefFieldName).apply { isAccessible = true },
                clickedValue = click.getDeclaredField(valueFieldName).apply { isAccessible = true },
                controller = controller,
                selected = controller.getDeclaredMethod("getSelectedValue"),
                scheduled = controller.getDeclaredMethod("isDarkModeScheduled").apply { isAccessible = true },
                viewBinding = viewBinding,
                boundController = boundController.apply { isAccessible = true },
                currentValue = currentValue,
                readValue = currentValue.type.getMethod("getValue"),
            )
        }

        /** 本体の登録を完了してから補助フックを試す。登録処理は JVM でも検証できるよう外部から渡す。 */
        internal fun <Hook> installHooks(
            core: CoreBindings,
            resolveRapidClick: () -> RapidClickBindings,
            runHook: Hook,
            setNightModeHook: Hook,
            clickHook: (RapidClickBindings) -> Hook,
            aroundMethod: (Method, Hook) -> Unit,
            deoptimize: (Method) -> Unit,
            onRapidClickSkipped: (Throwable) -> Unit,
        ) {
            aroundMethod(core.run, runHook)
            aroundMethod(core.setNightMode, setNightModeHook)
            deoptimize(core.run)

            // One UI 7・8 系には mViewBoundListener がないため、連打時の補助処理だけを省く。
            runCatching {
                val rapid = resolveRapidClick()
                aroundMethod(rapid.onClick, clickHook(rapid))
                deoptimize(rapid.onClick)
            }.onFailure(onRapidClickSkipped)
        }
    }
}
