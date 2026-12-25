package net.ryuya_dev.galaxysettingstools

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
import java.util.concurrent.ExecutorService
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReferenceArray

/** 現在のフィルターに該当するアプリだけを測定し、設定アプリ標準の受信処理へ結果を渡す。 */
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
    @Volatile private var closed = false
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

        /** 遅延通知の失敗時は後続の通知を止め、復旧処理の例外もホストへ伝播させない。 */
        fun deliver(onFailure: (Throwable) -> Unit, callback: () -> Unit) {
            if (cancelled.get()) return
            try {
                callback()
            } catch (error: Throwable) {
                if (cancelled.compareAndSet(false, true)) runCatching { onFailure(error) }
            }
        }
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
    fun launch(
        adapter: Any,
        candidates: List<Candidate>,
        onPartial: (Job) -> Unit,
        onComplete: (Job) -> Unit,
        onFailure: (Throwable) -> Unit,
    ): Job {
        val job = Job()
        if (closed || workers.isShutdown) {
            job.cancelled.set(true)
            return job
        }
        val inventory = requireNotNull(stateField.get(adapter))
        val apps = requireNotNull(entries.get(inventory)) as SparseArray<*>
        val manager = stats.get(inventory) as StorageStatsManager
        val receiver = observer.get(handler.get(inventory))
        val expected = minOf(CONCURRENCY, candidates.size)
        val left = AtomicInteger(expected)
        val next = AtomicInteger()
        val started = SystemClock.elapsedRealtime()
        val results = AtomicReferenceArray<StorageStats>(candidates.size)
        val published = BooleanArray(candidates.size)
        fun publishResolved(): Int = synchronized(apps) {
            var count = 0
            for ((index, item) in candidates.withIndex()) {
                if (closed || job.cancelled.get()) break
                if (published[index]) continue
                val result = results.get(index) ?: continue
                val saved = runCatching {
                    val user = userId.invoke(UserHandle.getUserHandleForUid(item.info.uid)) as Int
                    val active = (apps.get(user) as? Map<*, *>)?.get(item.info.packageName)
                    if (active !== item.entry || info.get(active) !== item.info) return@runCatching false
                    val native = packageStats.newInstance(item.info.packageName, user) as PackageStats
                    native.codeSize = result.appBytes
                    native.dataSize = result.dataBytes
                    native.cacheSize = result.cacheBytes
                    completed.invoke(receiver, native, true)
                    true
                }.getOrDefault(false)
                if (saved) {
                    published[index] = true
                    count++
                }
            }
            count
        }

        fun publishPartialIfPending() {
            if (!closed && !job.cancelled.get() && left.get() > 0 && !workers.isShutdown) {
                executeSafely(workers, { closed }) {
                    if (left.get() > 0 && publishResolved() > 0 && !closed && !job.cancelled.get()) {
                        main.post {
                            if (!closed && left.get() > 0) job.deliver(onFailure) { onPartial(job) }
                        }
                    }
                }
            }
        }

        repeat(expected) {
            val submitted = executeSafely(workers, { closed }) {
                try {
                    while (!closed && !job.cancelled.get()) {
                        val index = next.getAndIncrement()
                        if (index >= candidates.size) break
                        val app = candidates[index].info
                        val volume = app.storageUuid ?: continue
                        results.set(index, runCatching {
                            manager.queryStatsForPackage(volume, app.packageName, UserHandle.getUserHandleForUid(app.uid))
                        }.getOrNull())
                    }
                } finally {
                    val remaining = left.decrementAndGet()
                    if (!closed && !job.cancelled.get()) {
                        if (remaining == 0) {
                            publishResolved()
                            if (!closed && !job.cancelled.get()) {
                                val saved = synchronized(apps) { published.count { it } }
                                HookEntry.log("STOCK_APPS_SIZE selected=${candidates.size} saved=$saved elapsed=${SystemClock.elapsedRealtime() - started}ms")
                                main.post { if (!closed) job.deliver(onFailure) { onComplete(job) } }
                            }
                        } else if (!closed && !workers.isShutdown) {
                            // 最後の測定が終わるのを少し待ち、未完了なら測定済みの項目だけを反映する。
                            main.postDelayed({
                                if (!closed) job.deliver(onFailure) { publishPartialIfPending() }
                            }, PARTIAL_RESULT_DELAY_MS)
                        }
                    }
                }
            }
            if (!submitted) {
                job.cancelled.set(true)
                left.decrementAndGet()
            }
        }
        return job
    }

    fun close() {
        closed = true
        main.removeCallbacksAndMessages(null)
        workers.shutdownNow()
        main.removeCallbacksAndMessages(null)
    }

    private fun Class<*>.field(name: String): Field = getDeclaredField(name).apply { isAccessible = true }

    internal companion object {
        // 対象の Galaxy では並列数を増やしても最も遅い StorageStats の取得時間は短縮されない。
        private const val CONCURRENCY = 2
        private const val PARTIAL_RESULT_DELAY_MS = 350L

        /** 停止状態の確認後にシャットダウンと競合しても、投入できなかったことを呼び出し元に返す。 */
        internal fun executeSafely(executor: ExecutorService, isClosed: () -> Boolean, task: () -> Unit): Boolean {
            if (isClosed() || executor.isShutdown) return false
            return try {
                executor.execute(task)
                true
            } catch (_: RejectedExecutionException) {
                false
            }
        }
    }
}
