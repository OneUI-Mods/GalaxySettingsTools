package dev.ryuya.galaxysettingstools

import android.os.Handler
import android.os.Looper
import android.widget.CompoundButton

internal object StockNavigationModeHooks {
    fun install(loader: ClassLoader) = runCatching {
        val selector = loader.loadClass(
            "com.samsung.android.settings.navigationbar.NavigationBarGesturePreference"
        )
        val listener = loader.loadClass(selector.name + "\$2")
        val preference = listener.getDeclaredField("this\$0").apply { isAccessible = true }
        val button = selector.getDeclaredField("mNavBarRadioBtn").apply { isAccessible = true }
        val interactor = selector.getDeclaredField("mNavBarOverlayInteractor").apply { isAccessible = true }
        val handlerField = interactor.type.getDeclaredField("mHandler").apply { isAccessible = true }
        val runnableField = interactor.type.getDeclaredField("mRunnable").apply { isAccessible = true }
        val onChecked = listener.getDeclaredMethod(
            "onCheckedChanged", CompoundButton::class.java, Boolean::class.javaPrimitiveType
        )
        val setGesture = selector.getDeclaredMethod("setGestureMode")

        fun expedite(owner: Any) {
            val overlay = interactor.get(owner) ?: return
            val handler = handlerField.get(overlay) as? Handler ?: return
            if (handler.looper != Looper.myLooper() || handler.looper != Looper.getMainLooper()) return
            val pending = runnableField.get(overlay) as? Runnable ?: return
            // Requeue the same stock callback so a subsequent tap can still cancel it.
            // A short delay lets the radio selection draw and coalesces work queued in the same frame.
            handler.removeCallbacks(pending)
            handler.postDelayed(pending, MODE_CHANGE_DELAY_MS)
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

    private const val MODE_CHANGE_DELAY_MS = 16L
}
