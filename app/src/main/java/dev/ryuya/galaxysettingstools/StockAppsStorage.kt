package dev.ryuya.galaxysettingstools

import android.app.Activity
import android.os.Bundle
import android.os.Looper
import android.view.LayoutInflater
import android.view.ViewGroup
import java.lang.ref.WeakReference
import java.lang.reflect.Field
import java.util.WeakHashMap

/** Keep the stock sort and storage implementation, and start the scan only when size order needs it. */
internal class StockAppsStorage(
    loader: ClassLoader,
    private val screen: Class<*>,
    private val adapter: Class<*>,
) {
    private val requests = AppListStorageRequests(loader, adapter)
    private val listType = screen.field("mListType")
    private val applications = screen.field("mApplications")
    private val owner = adapter.field("mManageApplications")
    private val activity = adapter.field("mContext")
    private val lastSort = adapter.field("mLastSortMode")
    private val resumed = adapter.field("mResumed")
    private val entriesLoaded = adapter.field("mHasReceivedLoadEntries")
    private val callbacks = requests.sessionType.field("mCallbacks")
    private val originalRequests = WeakHashMap<Any, Boolean>()

    fun install() {
        val create = screen.getDeclaredMethod(
            "onCreateView", LayoutInflater::class.java, ViewGroup::class.java, Bundle::class.java,
        )
        val resume = adapter.getDeclaredMethod("resume", Int::class.javaPrimitiveType)
        val pause = requests.sessionType.getDeclaredMethod("onPause")
        ModernHook.aroundMethod(create) { chain ->
            val result = chain.proceed()
            val host = chain.thisObject
            if (host != null && listType.getInt(host) == 0) {
                applications.get(host)?.takeIf(::isStockApps)?.let { update(it, false, startScan = false) }
            }
            result
        }
        ModernHook.aroundMethod(resume) { chain ->
            val target = chain.thisObject
            if (target != null && isStockApps(target)) {
                update(target, chain.args[0] == SORT_SIZE, startScan = resumed.getBoolean(target))
            }
            chain.proceed()
        }
        ModernHook.aroundMethod(pause) { chain ->
            if (Looper.myLooper() === Looper.getMainLooper()) {
                val target = chain.thisObject?.let(callbacks::get)
                if (target != null && isStockApps(target)) update(target, false, startScan = false)
            }
            chain.proceed()
        }
        listOf(create, resume, pause).forEach(ModernHook::deoptimize)
    }

    fun beforeRebuild(target: Any) {
        if (!isStockApps(target)) return
        val requested = resumed.getBoolean(target) && lastSort.getInt(target) == SORT_SIZE
        update(target, requested, startScan = requested)
    }

    private fun update(target: Any, requested: Boolean, startScan: Boolean) {
        if (requested && originalRequests[target] == false) return
        val old = requests.setRequested(target, requested) ?: return
        originalRequests.putIfAbsent(target, old)
        if (old == requested) return
        if (requested && startScan && entriesLoaded.getBoolean(target)) {
            requests.requestScan(target)
            HookEntry.log("STOCK_APPS_STORAGE scan requested")
        } else if (!requested) {
            HookEntry.log("STOCK_APPS_STORAGE scan deferred")
        }
    }

    private fun isStockApps(value: Any): Boolean {
        if (!adapter.isInstance(value)) return false
        val fragment = owner.get(value) ?: return false
        if (listType.getInt(fragment) != 0) return false
        val host = activity.get(value) as? Activity ?: return false
        return !NativeAppPlaybackList.isAudioIntent(host.intent)
    }

    fun liveState(): List<Any> = originalRequests.keys.map { arrayOf(STATE_KEY, WeakReference(it)) }

    fun reattach(previous: Array<*>) {
        for (entry in previous) {
            if (entry !is Array<*> || entry.firstOrNull() != STATE_KEY) continue
            val target = (entry.getOrNull(1) as? WeakReference<*>)?.get() ?: continue
            beforeRebuild(target)
        }
    }

    fun close() {
        originalRequests.forEach { (target, requested) -> requests.setRequested(target, requested) }
        originalRequests.clear()
    }

    private fun Class<*>.field(name: String): Field = getDeclaredField(name).apply { isAccessible = true }

    private companion object {
        const val SORT_SIZE = 1
        const val STATE_KEY = "stockAppsStorage"
    }
}
