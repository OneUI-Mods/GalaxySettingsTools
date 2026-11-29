package dev.ryuya.galaxysettingstools

import android.annotation.SuppressLint
import android.app.usage.StorageStats
import android.app.usage.StorageStatsManager
import android.content.pm.ApplicationInfo
import android.content.pm.PackageStats
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.os.UserHandle
import android.util.SparseArray
import java.lang.reflect.Field
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** Query only the current filter's native entries and publish through the stock result receiver. */
@Suppress("DEPRECATION")
internal class StockSizeScan(loader: ClassLoader, adapter: Class<*>) {
    private val stateField = adapter.field("mState")
    private val state = stateField.type
    private val entry = loader.loadClass(state.name + "\$AppEntry")
    private val info = entry.field("info")
    private val stale = entry.field("sizeStale")
    private val size = entry.field("size")
    private val entries = state.field("mEntriesMap")
    private val stats = state.field("mStats")
    private val handler = state.field("mBackgroundHandler")
    private val observer = handler.type.field("mStatsObserver")
    private val completed = observer.type.getDeclaredMethod(
        "onGetStatsCompleted", PackageStats::class.java, Boolean::class.javaPrimitiveType,
    ).apply { isAccessible = true }
    private val packageStats = PackageStats::class.java.getDeclaredConstructor(String::class.java, Int::class.javaPrimitiveType)
        .apply { isAccessible = true }
    private val userId = UserHandle::class.java.getMethod("getIdentifier")
    private val main = Handler(Looper.getMainLooper())
    private val workers = ThreadPoolExecutor(
        CONCURRENCY, CONCURRENCY, 1L, TimeUnit.SECONDS, LinkedBlockingQueue(),
    ) { action ->
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            action.run()
        }, "SettingsAppSizes")
    }.apply { allowCoreThreadTimeOut(true) }

    data class Candidate(val entry: Any, val info: ApplicationInfo)
    class Job {
        val cancelled = AtomicBoolean()
    }

    fun missing(adapter: Any, rows: List<*>, attempted: Set<ApplicationInfo>): List<Candidate> {
        val inventory = stateField.get(adapter) ?: return emptyList()
        val lock = entries.get(inventory) ?: return emptyList()
        return synchronized(lock) {
            rows.mapNotNull { row ->
                if (row == null || !entry.isInstance(row)) return@mapNotNull null
                val app = info.get(row) as? ApplicationInfo ?: return@mapNotNull null
                if (app.flags and ApplicationInfo.FLAG_INSTALLED == 0 || app in attempted ||
                    (size.getLong(row) != -1L && !stale.getBoolean(row))) return@mapNotNull null
                Candidate(row, app)
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun launch(adapter: Any, candidates: List<Candidate>, onComplete: (Job) -> Unit): Job {
        val inventory = requireNotNull(stateField.get(adapter))
        val apps = requireNotNull(entries.get(inventory)) as SparseArray<*>
        val manager = stats.get(inventory) as StorageStatsManager
        val receiver = observer.get(handler.get(inventory))
        val expected = minOf(CONCURRENCY, candidates.size)
        val left = AtomicInteger(expected)
        val next = AtomicInteger()
        val job = Job()
        val started = SystemClock.elapsedRealtime()
        val results = arrayOfNulls<StorageStats>(candidates.size)
        repeat(expected) {
            workers.execute {
                try {
                    while (!job.cancelled.get()) {
                        val index = next.getAndIncrement()
                        if (index >= candidates.size) break
                        val app = candidates[index].info
                        val volume = app.storageUuid ?: continue
                        results[index] = runCatching {
                            manager.queryStatsForPackage(volume, app.packageName, UserHandle.getUserHandleForUid(app.uid))
                        }.getOrNull()
                    }
                } finally {
                    if (left.decrementAndGet() == 0 && !job.cancelled.get()) {
                        var published = 0
                        synchronized(apps) {
                            for ((index, item) in candidates.withIndex()) {
                                if (job.cancelled.get()) break
                                val result = results[index] ?: continue
                                if (runCatching {
                                        val user = userId.invoke(UserHandle.getUserHandleForUid(item.info.uid)) as Int
                                        val active = (apps.get(user) as? Map<*, *>)?.get(item.info.packageName)
                                        if (active !== item.entry || info.get(active) !== item.info) false else {
                                            val native = packageStats.newInstance(item.info.packageName, user) as PackageStats
                                            native.codeSize = result.appBytes
                                            native.dataSize = result.dataBytes
                                            native.cacheSize = result.cacheBytes
                                            completed.invoke(receiver, native, true)
                                            true
                                        }
                                    }.getOrDefault(false)) published++
                            }
                        }
                        if (!job.cancelled.get()) {
                            HookEntry.log("STOCK_APPS_SIZE selected=${candidates.size} saved=$published elapsed=${SystemClock.elapsedRealtime() - started}ms")
                            main.post { if (!job.cancelled.get()) onComplete(job) }
                        }
                    }
                }
            }
        }
        return job
    }

    fun close() {
        main.removeCallbacksAndMessages(null)
        workers.shutdownNow()
    }

    private fun Class<*>.field(name: String): Field = getDeclaredField(name).apply { isAccessible = true }

    private companion object {
        // More concurrent reads did not shorten the longest StorageStats call on the supported Galaxy.
        const val CONCURRENCY = 2
    }
}
