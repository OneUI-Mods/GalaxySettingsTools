package dev.ryuya.galaxysettingstools

import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.LruCache
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Keep icon loads ahead of the viewport without queuing work for rows a fling has passed. */
internal class AppPlaybackIcons(
    private val packages: PackageManager,
    private val size: Int,
    private val show: (Key, Bitmap) -> Unit,
) {
    data class Key(val packageName: String, val uid: Int, val sourceDir: String?, val resource: Int)

    private val main = Handler(Looper.getMainLooper())
    private val workers = ThreadPoolExecutor(
        WORKERS, WORKERS, 1L, TimeUnit.SECONDS, ArrayBlockingQueue(WORKERS),
    ) { task ->
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            task.run()
        }, "AppPlaybackIcon")
    }.apply { allowCoreThreadTimeOut(true) }
    private val cache = object : LruCache<Key, Bitmap>(6 * 1024 * 1024) {
        override fun sizeOf(key: Key, value: Bitmap): Int = value.allocationByteCount
    }
    private val failed = LruCache<Key, Boolean>(64)
    private val running = mutableSetOf<Key>()
    private var targets = emptyList<ApplicationInfo>()
    private var closed = false

    fun key(info: ApplicationInfo) = Key(info.packageName, info.uid, info.sourceDir, info.icon)

    fun cached(key: Key): Bitmap? = cache.get(key)

    fun target(apps: List<ApplicationInfo>) {
        targets = apps
        schedule()
    }

    private fun schedule() {
        if (closed || running.size >= WORKERS) return
        for (app in targets) {
            val key = key(app)
            if (key in running || cache.get(key) != null || failed.get(key) != null) continue
            running.add(key)
            workers.execute {
                val icon = runCatching { rasterize(app) }.getOrNull()
                main.post {
                    if (closed) return@post
                    running.remove(key)
                    if (icon == null) failed.put(key, true) else {
                        cache.put(key, icon)
                        show(key, icon)
                    }
                    schedule()
                }
            }
            if (running.size >= WORKERS) return
        }
    }

    private fun rasterize(app: ApplicationInfo): Bitmap {
        val drawable = app.loadIcon(packages)
        return Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).apply {
            drawable.setBounds(0, 0, size, size)
            drawable.draw(Canvas(this))
        }
    }

    fun close() {
        closed = true
        targets = emptyList()
        workers.shutdownNow()
        main.removeCallbacksAndMessages(null)
        running.clear()
        cache.evictAll()
        failed.evictAll()
    }

    private companion object {
        const val WORKERS = 2
    }
}
