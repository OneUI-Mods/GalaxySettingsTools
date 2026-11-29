package dev.ryuya.galaxysettingstools

import android.app.Application
import android.os.Handler
import android.os.Looper
import android.os.Trace
import android.widget.CompoundButton
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

internal class StockNavigationModeHooks {
    private val expedited = Collections.newSetFromMap(WeakHashMap<Runnable, Boolean>())
    private val outstanding = AtomicInteger()
    private val worker = ThreadPoolExecutor(0, 1, 2, TimeUnit.SECONDS, LinkedBlockingQueue()) {
        Thread(it, "SettingsNavigationMode")
    }

    fun install(app: Application, loader: ClassLoader) = runCatching {
        val selector = loader.loadClass(
            "com.samsung.android.settings.navigationbar.NavigationBarGesturePreference"
        )
        val listener = loader.loadClass(selector.name + "\$2")
        val preference = listener.getDeclaredField("this\$0").apply { isAccessible = true }
        val button = selector.getDeclaredField("mNavBarRadioBtn").apply { isAccessible = true }
        val interactor = selector.getDeclaredField("mNavBarOverlayInteractor").apply { isAccessible = true }
        val handlerField = interactor.type.getDeclaredField("mHandler").apply { isAccessible = true }
        val runnableField = interactor.type.getDeclaredField("mRunnable").apply { isAccessible = true }
        val run = runnableField.type.getDeclaredMethod("run")
        val onChecked = listener.getDeclaredMethod(
            "onCheckedChanged", CompoundButton::class.java, Boolean::class.javaPrimitiveType
        )
        val setGesture = selector.getDeclaredMethod("setGestureMode")
        val relaunch = NavigationSettingsRelaunch.install(app, loader)
        val main = Looper.getMainLooper()

        fun expedite(owner: Any) {
            val overlay = interactor.get(owner) ?: return
            val handler = handlerField.get(overlay) as? Handler ?: return
            if (handler.looper != Looper.myLooper() || handler.looper != main) return
            val pending = runnableField.get(overlay) as? Runnable ?: return
            relaunch?.capture()
            expedited.add(pending)
            // Keep the stock Runnable identity so subsequent taps can cancel pending callbacks.
            handler.removeCallbacks(pending)
            handler.postDelayed(pending, MODE_CHANGE_DELAY_MS)
        }

        ModernHook.aroundMethod(run) { chain ->
            if (Looper.myLooper() !== main) return@aroundMethod chain.proceed()
            val pending = chain.thisObject as? Runnable ?: return@aroundMethod chain.proceed()
            // Serialize any other stock request that arrives during a selected mode change.
            if (!expedited.remove(pending) && outstanding.get() == 0) return@aroundMethod chain.proceed()
            if (enqueue(pending)) null else chain.proceed()
        }
        ModernHook.aroundMethod(onChecked) { chain ->
            val owner = preference.get(chain.thisObject)
            val switchToButtons = owner != null && chain.args[1] == true && chain.args[0] === button.get(owner)
            val result = chain.proceed()
            if (switchToButtons) expedite(checkNotNull(owner))
            result
        }
        ModernHook.aroundMethod(setGesture) { chain ->
            val result = chain.proceed()
            chain.thisObject?.let(::expedite)
            result
        }
        ModernHook.deoptimize(onChecked)
        ModernHook.deoptimize(setGesture)
    }.onFailure { HookEntry.log("NAVIGATION_MODE_HOOK ${it.javaClass.simpleName}: ${it.message}") }

    fun readyForHotReload(): Boolean = outstanding.get() == 0

    fun close() {
        expedited.clear()
        worker.shutdown()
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
        const val MODE_CHANGE_DELAY_MS = 16L
    }
}
