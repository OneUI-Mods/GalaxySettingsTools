package net.ryuya_dev.galaxysettingstools

import android.app.Application
import android.content.ContentResolver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.Trace
import android.widget.CompoundButton
import net.ryuya_dev.galaxysettingstools.compat.SettingsDexResolvers
import java.lang.reflect.Method
import java.util.WeakHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

internal class StockNavigationModeHooks {
    private val expedited = WeakHashMap<Runnable, Boolean>()
    private val walletWarming = AtomicBoolean()
    private val outstanding = AtomicInteger()
    private val worker = ThreadPoolExecutor(0, 1, 2, TimeUnit.SECONDS, LinkedBlockingQueue()) {
        Thread(it, "SettingsNavigationMode")
    }

    fun install(app: Application, loader: ClassLoader, nightMode: StockNightModeHooks) = runCatching {
        val dex = SettingsDexResolvers.resolveStockNavigationMode(app)
        val listenerName = SettingsFeatureContracts.navigation(loader, dex?.listenerClass)
        val selector = loader.loadClass(
            "com.samsung.android.settings.navigationbar.NavigationBarGesturePreference"
        )
        val listener = loader.loadClass(listenerName)
        val preference = listener.getDeclaredField("this\$0").apply { isAccessible = true }
        val button = selector.getDeclaredField("mNavBarRadioBtn").apply { isAccessible = true }
        val interactor = selector.getDeclaredField("mNavBarOverlayInteractor").apply { isAccessible = true }
        val handlerField = interactor.type.getDeclaredField("mHandler").apply { isAccessible = true }
        val runnableField = interactor.type.getDeclaredField("mRunnable").apply { isAccessible = true }
        val run = runnableField.type.getDeclaredMethod("run")
        check(handlerField.type == Handler::class.java && run.returnType == Void.TYPE)
        val onChecked = listener.getDeclaredMethod(
            "onCheckedChanged", CompoundButton::class.java, Boolean::class.javaPrimitiveType
        )
        val setGesture = selector.getDeclaredMethod("setGestureMode")
        val relaunch = NavigationSettingsRelaunch.install(app, loader, nightMode)
        NavigationPreviewResources.install(loader, selector)
        val listStretch = NavigationListStretch.install(loader)
        val main = Looper.getMainLooper()
        val mainHandler = Handler(main)
        val walletWorker = runCatching {
            val supportsLinks = loader.loadClass("com.samsung.android.settings.Rune")
                .getMethod("supportRelativeLink").invoke(null) == true
            if (supportsLinks) {
                loader.loadClass("com.android.settingslib.utils.ThreadUtils")
                    .getMethod("postOnBackgroundThread", Runnable::class.java)
            } else null
        }.getOrNull()

        fun expedite(owner: Any, toGestures: Boolean) {
            val overlay = interactor.get(owner) ?: return
            val handler = handlerField.get(overlay) as? Handler ?: return
            if (handler.looper != Looper.myLooper() || handler.looper != main) return
            val pending = runnableField.get(overlay) as? Runnable ?: return
            relaunch?.capture()
            listStretch?.switching(owner)
            expedited[pending] = toGestures
            // Keep the stock Runnable identity so subsequent taps can cancel pending callbacks.
            handler.removeCallbacks(pending)
            handler.post(pending)
        }

        ModernHook.aroundMethod(run) { chain ->
            if (Looper.myLooper() !== main) return@aroundMethod chain.proceed()
            val pending = chain.thisObject as? Runnable ?: return@aroundMethod chain.proceed()
            // Serialize any other stock request that arrives during a selected mode change.
            val toGestures = expedited.remove(pending)
            if (toGestures == null && outstanding.get() == 0) return@aroundMethod chain.proceed()
            if (toGestures == true && walletWorker != null) {
                warmWalletProvider(app.contentResolver, mainHandler, walletWorker)
            }
            if (enqueue(pending)) null else chain.proceed()
        }
        ModernHook.aroundMethod(onChecked) { chain ->
            val owner = preference.get(chain.thisObject)
            val switchToButtons = owner != null && chain.args[1] == true && chain.args[0] === button.get(owner)
            val result = chain.proceed()
            if (switchToButtons) expedite(checkNotNull(owner), toGestures = false)
            result
        }
        ModernHook.aroundMethod(setGesture) { chain ->
            val result = chain.proceed()
            chain.thisObject?.let { expedite(it, toGestures = true) }
            result
        }
        ModernHook.deoptimize(onChecked)
        ModernHook.deoptimize(setGesture)
    }.onFailure { HookEntry.log("NAVIGATION_MODE_HOOK ${it.javaClass.simpleName}: ${it.message}") }

    fun readyForHotReload(): Boolean = outstanding.get() == 0 && !walletWarming.get()

    fun close() {
        expedited.clear()
        worker.shutdown()
    }

    private fun warmWalletProvider(resolver: ContentResolver, handler: Handler, background: Method) {
        if (!walletWarming.compareAndSet(false, true)) return
        val expiresAt = SystemClock.uptimeMillis() + WALLET_WARMUP_WINDOW_MS
        val scheduled = runCatching {
            background.invoke(null, Runnable {
                val client = try {
                    Trace.beginSection("SettingsTools#warmWalletProvider")
                    if (SystemClock.uptimeMillis() < expiresAt) {
                        resolver.acquireUnstableContentProviderClient(WALLET_LINK_URI)
                    } else null
                } catch (_: RuntimeException) {
                    null
                } finally {
                    Trace.endSection()
                }
                if (client == null) {
                    walletWarming.set(false)
                    return@Runnable
                }
                val release = Runnable {
                    try {
                        client.close()
                    } finally {
                        walletWarming.set(false)
                    }
                }
                // Hold the provider briefly so the stock link refresh can reuse it and read fresh data.
                if (!handler.postAtTime({
                        if (runCatching { background.invoke(null, release) }.isFailure) release.run()
                    }, expiresAt)
                ) release.run()
            })
        }
        if (scheduled.isFailure) walletWarming.set(false)
    }

    private fun enqueue(request: Runnable): Boolean {
        outstanding.incrementAndGet()
        try {
            worker.execute {
                Trace.beginSection("SettingsTools#applyNavigationMode")
                try {
                    request.run()
                } catch (failure: RuntimeException) {
                    HookEntry.log("NAVIGATION_MODE_APPLY_FAILED ${failure.javaClass.simpleName}: ${failure.message}")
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

    private companion object {
        const val WALLET_WARMUP_WINDOW_MS = 500L
        val WALLET_LINK_URI: Uri = Uri.parse("content://com.samsung.android.spay.common.share/global")
    }
}
