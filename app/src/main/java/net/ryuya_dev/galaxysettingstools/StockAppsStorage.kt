package net.ryuya_dev.galaxysettingstools

import android.app.Activity
import android.content.pm.ApplicationInfo
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.view.ViewGroup
import dev.ryuya.xposedkit.snapshotKeys
import dev.ryuya.xposedkit.snapshotPairs
import java.lang.ref.WeakReference
import java.lang.reflect.Field
import java.util.WeakHashMap

/** 標準の一覧動作を保ち、ストレージ使用量の取得と並べ替え中の表示を必要なときだけ行う。 */
internal class StockAppsStorage(
    loader: ClassLoader,
    private val screen: Class<*>,
    private val adapter: Class<*>,
) {
    private class Update {
        var loading = false
        var delay: Runnable? = null
        var job: StockSizeScan.Job? = null
        var partialStatus: View? = null
        val attempted = HashSet<ApplicationInfo>()
    }

    private val requests = AppListStorageRequests(loader, adapter)
    private var scan = runCatching { StockSizeScan(loader, adapter) }
        .onFailure { HookEntry.log("STOCK_APPS_SIZE native fallback: ${it.javaClass.simpleName}") }.getOrNull()
    private val listType = screen.field("mListType")
    private val applications = screen.field("mApplications")
    private val owner = adapter.field("mManageApplications")
    private val activity = adapter.field("mContext")
    private val lastSort = adapter.field("mLastSortMode")
    private val resumed = adapter.field("mResumed")
    private val entriesLoaded = adapter.field("mHasReceivedLoadEntries")
    private val loading = adapter.field("mLoadingViewController")
    private val content = loading.type.field("mContentView")
    private val display = loading.type.getDeclaredMethod(
        "handleLoadingContainer", Boolean::class.javaPrimitiveType, Boolean::class.javaPrimitiveType, Boolean::class.javaPrimitiveType,
    ).apply { isAccessible = true }
    private val showEmpty = loading.type.getDeclaredMethod("showEmpty").apply { isAccessible = true }
    private val itemCount = adapter.getDeclaredMethod("getItemCount").apply { isAccessible = true }
    private val rebuild = adapter.getDeclaredMethod("rebuild").apply { isAccessible = true }
    private val updateLoading = adapter.getDeclaredMethod("updateLoading").apply { isAccessible = true }
    private val callbacks = requests.sessionType.field("mCallbacks")
    private val originalRequests = WeakHashMap<Any, Boolean>()
    private val updates = mutableMapOf<Any, Update>()
    private val main = Handler(Looper.getMainLooper())

    fun install() {
        val create = screen.getDeclaredMethod(
            "onCreateView", LayoutInflater::class.java, ViewGroup::class.java, Bundle::class.java,
        )
        val resume = adapter.getDeclaredMethod("resume", Int::class.javaPrimitiveType)
        val pause = requests.sessionType.getDeclaredMethod("onPause")
        val rebuilt = adapter.getDeclaredMethod("onRebuildComplete", ArrayList::class.java)
        ModernHook.aroundMethod(create) { chain ->
            val result = chain.proceed()
            val host = chain.thisObject
            if (host != null && listType.getInt(host) == 0) {
                applications.get(host)?.takeIf(::isStockApps)?.let { updateStorage(it, false, startScan = false) }
            }
            result
        }
        ModernHook.aroundMethod(resume) { chain ->
            val target = chain.thisObject
            if (target != null && isStockApps(target)) {
                updateStorage(target, scan == null && chain.args[0] == SORT_SIZE, startScan = resumed.getBoolean(target))
            }
            chain.proceed()
        }
        ModernHook.aroundMethod(pause) { chain ->
            if (Looper.myLooper() === Looper.getMainLooper()) {
                val target = chain.thisObject?.let(callbacks::get)
                if (target != null && isStockApps(target)) {
                    finish(target, restore = true)
                    updateStorage(target, false, startScan = false)
                }
            }
            chain.proceed()
        }
        ModernHook.aroundMethod(rebuilt) { chain ->
            val target = chain.thisObject ?: return@aroundMethod chain.proceed()
            if (!isStockApps(target)) return@aroundMethod chain.proceed()
            val sizeScan = scan
            if (sizeScan != null && lastSort.getInt(target) == SORT_SIZE && resumed.getBoolean(target)) {
                val update = updates[target]
                if (update?.partialStatus != null && update.job != null) {
                    val result = chain.proceed()
                    update.loading = false
                    return@aroundMethod result
                }
                val entries = chain.args[0] as? List<*>
                if (entries != null) {
                    val waiting = runCatching { waitForSizes(sizeScan, target, entries) }.getOrElse {
                        fallback(target, it)
                        false
                    }
                    if (waiting) return@aroundMethod null
                }
            }
            finish(target, restore = false)
            chain.proceed()
        }
        ModernHook.aroundMethod(updateLoading) { chain ->
            if (updates[chain.thisObject]?.loading == true) null else chain.proceed()
        }
        listOf(create, resume, pause, rebuilt, updateLoading).forEach(ModernHook::deoptimize)
    }

    fun onUserSelection(target: Any) {
        if (scan == null || !isStockApps(target) || !resumed.getBoolean(target)) return
        val loading = finish(target, restore = false)
        begin(target, loading)
    }

    fun beforeRebuild(target: Any) {
        if (!isStockApps(target)) return
        val requested = scan == null && resumed.getBoolean(target) && lastSort.getInt(target) == SORT_SIZE
        updateStorage(target, requested, startScan = requested)
    }

    private fun waitForSizes(scan: StockSizeScan, target: Any, entries: List<*>): Boolean {
        val active = updates[target]
        if (active?.job != null) return true
        val candidates = scan.missing(target, entries, active?.attempted.orEmpty())
        if (candidates.isEmpty()) return false
        val update = active ?: begin(target, false)
        candidates.forEach { update.attempted.add(it.info) }
        update.job = scan.launch(
            target, candidates,
            onPartial = { job ->
                if (updates[target] === update && update.job === job && update.partialStatus == null) {
                    update.partialStatus = addPartialStatus(target)
                    if (update.partialStatus != null) {
                        update.delay?.let(main::removeCallbacks)
                        rebuild.invoke(target)
                        HookEntry.log("STOCK_APPS_SIZE partial rows requested")
                    }
                }
            },
            onComplete = { job ->
                if (updates[target] === update && update.job === job) {
                    update.job = null
                    rebuild.invoke(target)
                }
            },
            onFailure = { if (updates[target] === update) fallback(target, it) },
        )
        if (update.job?.cancelled?.get() == true) {
            fallback(target, IllegalStateException("容量集計の開始失敗"))
            return false
        }
        return true
    }

    /** 一覧ごとに後始末を分離し、復元中の失敗で他の一覧の集計が止まらないようにする。 */
    private fun fallback(target: Any, error: Throwable) {
        val previous = scan
        scan = null
        runCatching { previous?.close() }
        for (item in updates.snapshotKeys().toMutableSet().apply { add(target) }) {
            runCatching { finish(item, restore = true) }
            runCatching {
                if (resumed.getBoolean(item) && lastSort.getInt(item) == SORT_SIZE) {
                    updateStorage(item, true, startScan = true)
                }
            }
        }
        HookEntry.log("STOCK_APPS_SIZE native fallback: ${error.javaClass.simpleName}")
    }

    private fun addPartialStatus(target: Any): View? {
        val list = content.get(loading.get(target)) as? View ?: return null
        val frame = list.parent as? ViewGroup ?: return null
        val wrapper = frame.parent as? LinearLayout ?: return null
        val context = list.context
        val text = runCatching {
            context.createPackageContext(BuildConfig.APPLICATION_ID, 0).getText(R.string.stock_size_partial)
        }.getOrNull() ?: return null
        val density = context.resources.displayMetrics.density
        val status = TextView(context).apply {
            this.text = text
            gravity = Gravity.CENTER
            setTextAppearance(android.R.style.TextAppearance_Material_Body2)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            val horizontal = (20 * density).toInt()
            val vertical = (10 * density).toInt()
            setPadding(horizontal, vertical, horizontal, vertical)
        }
        wrapper.addView(status, wrapper.indexOfChild(frame), LinearLayout.LayoutParams(-1, -2))
        return status
    }

    private fun begin(target: Any, alreadyLoading: Boolean): Update = Update().also { update ->
        updates[target] = update
        update.loading = alreadyLoading
        if (!alreadyLoading) {
            val visible = Runnable {
                if (updates[target] !== update) return@Runnable
                runCatching {
                    if (!resumed.getBoolean(target)) return@runCatching
                    loading.get(target)?.let { controller ->
                        update.loading = true
                        display.invoke(controller, false, false, false)
                        HookEntry.log("STOCK_APPS_SORT loading")
                    }
                }.onFailure { fallback(target, it) }
            }
            update.delay = visible
            main.postDelayed(visible, LOADING_DELAY_MS)
        }
    }

    private fun finish(target: Any, restore: Boolean): Boolean {
        val update = updates.remove(target) ?: return false
        update.delay?.let(main::removeCallbacks)
        update.job?.cancelled?.set(true)
        runCatching { update.partialStatus?.let { status -> (status.parent as? ViewGroup)?.removeView(status) } }
        if (restore && update.loading) {
            runCatching {
                val controller = requireNotNull(loading.get(target))
                if (itemCount.invoke(target) as Int > 0) display.invoke(controller, true, false, false)
                else showEmpty.invoke(controller)
            }.onFailure { runCatching { updateLoading.invoke(target) } }
        }
        return update.loading
    }

    private fun updateStorage(target: Any, requested: Boolean, startScan: Boolean) {
        if (requested && originalRequests[target] == false) return
        val old = requests.setRequested(target, requested) ?: return
        originalRequests.putIfAbsent(target, old)
        if (old == requested) return
        if (requested && startScan && entriesLoaded.getBoolean(target)) requests.requestScan(target)
    }

    private fun isStockApps(value: Any): Boolean {
        if (!adapter.isInstance(value)) return false
        val fragment = owner.get(value) ?: return false
        if (listType.getInt(fragment) != 0) return false
        val host = activity.get(value) as? Activity ?: return false
        return !NativeAppPlaybackList.isAudioIntent(host.intent)
    }

    fun readyForHotReload(): Boolean = updates.isEmpty()

    fun liveState(): List<Any> = originalRequests.snapshotKeys().map { arrayOf(STATE_KEY, WeakReference(it)) }

    fun reattach(previous: Array<*>) {
        for (entry in previous) {
            if (entry !is Array<*> || entry.firstOrNull() != STATE_KEY) continue
            val target = (entry.getOrNull(1) as? WeakReference<*>)?.get() ?: continue
            beforeRebuild(target)
        }
    }

    fun close() {
        updates.snapshotKeys().forEach { finish(it, restore = true) }
        scan?.close()
        originalRequests.snapshotPairs().forEach { (target, requested) -> requests.setRequested(target, requested) }
        originalRequests.clear()
    }

    private fun Class<*>.field(name: String): Field = getDeclaredField(name).apply { isAccessible = true }

    private companion object {
        const val SORT_SIZE = 1
        const val LOADING_DELAY_MS = 160L
        const val STATE_KEY = "stockAppsStorage"
    }
}
