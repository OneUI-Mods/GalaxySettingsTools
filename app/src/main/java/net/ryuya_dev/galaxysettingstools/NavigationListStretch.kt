package net.ryuya_dev.galaxysettingstools

import android.os.Handler
import android.os.Looper
import android.view.View
import java.lang.ref.WeakReference
import java.util.WeakHashMap

internal class NavigationListStretch private constructor() {
    private data class Suppression(val view: WeakReference<View>, val previousMode: Int)

    private val main = Looper.getMainLooper()
    private val handler = Handler(main)
    private val lists = WeakHashMap<Any, WeakReference<View>>()
    private var active: Suppression? = null
    private val restore = Runnable {
        val suppression = active ?: return@Runnable
        active = null
        val view = suppression.view.get() ?: return@Runnable
        if (view.overScrollMode == View.OVER_SCROLL_NEVER) {
            view.overScrollMode = suppression.previousMode
        }
    }

    fun switching(preference: Any) {
        val view = lists[preference]?.get() ?: return
        if (!view.isAttachedToWindow || view.canScrollVertically(-1) || view.canScrollVertically(1)) return
        if (active?.view?.get() !== view) {
            restore.run()
            if (view.overScrollMode == View.OVER_SCROLL_NEVER) return
            active = Suppression(WeakReference(view), view.overScrollMode)
            // A list with no scroll range can still stretch its full drawing surface on touch.
            view.overScrollMode = View.OVER_SCROLL_NEVER
            HookEntry.log("NAVIGATION_NONSCROLLABLE_STRETCH_PAUSED")
        }
        handler.removeCallbacks(restore)
        if (!handler.postDelayed(restore, 500L)) restore.run()
    }

    private fun hook(loader: ClassLoader) {
        val fragment = loader.loadClass("com.samsung.android.settings.navigationbar.NavigationBarSettings")
        val getList = fragment.getMethod("getListView")
        val gesture = fragment.getDeclaredField("mGesturePreference").apply { isAccessible = true }
        val onResume = fragment.getDeclaredMethod("onResume")

        ModernHook.aroundMethod(onResume) { chain ->
            val value = chain.proceed()
            if (Looper.myLooper() === main) {
                val owner = chain.thisObject
                val preference = gesture.get(owner)
                val view = getList.invoke(owner) as? View
                if (preference != null && view != null) lists[preference] = WeakReference(view)
            }
            value
        }
        ModernHook.onGenerationRetired {
            handler.removeCallbacks(restore)
            restore.run()
        }
    }

    companion object {
        fun install(loader: ClassLoader): NavigationListStretch? = runCatching {
            NavigationListStretch().apply { hook(loader) }
        }.onFailure {
            HookEntry.log("NAVIGATION_LIST_STRETCH_HOOK " + it.javaClass.simpleName + ": " + it.message)
        }.getOrNull()
    }
}
