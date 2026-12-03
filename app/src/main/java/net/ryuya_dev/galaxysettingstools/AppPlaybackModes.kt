package net.ryuya_dev.galaxysettingstools

import android.app.AppOpsManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.LruCache
import android.view.View
import android.widget.CompoundButton
import android.widget.Toast
import java.util.WeakHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Load visible audio switches off the UI thread. The native adapter owns all other app data. */
internal class AppPlaybackModes(private val ops: AppPlaybackOps) {
    private data class Key(val packageName: String, val uid: Int)
    private data class Row(val info: ApplicationInfo, val label: CharSequence, val strings: Context) {
        val key = Key(info.packageName, info.uid)
    }

    private val main = Handler(Looper.getMainLooper())
    private val worker = ThreadPoolExecutor(
        1, 1, 1L, TimeUnit.SECONDS, LinkedBlockingQueue(),
    ) { task -> Thread({
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
        task.run()
    }, "AppPlaybackModes") }.apply { allowCoreThreadTimeOut(true) }
    private val rows = WeakHashMap<CompoundButton, Row>()
    private val modes = LruCache<Key, Int>(256)
    private val writing = mutableSetOf<Key>()
    private var readPending = false
    private var readAgain = false
    private var rendering = false
    private var closed = false
    private var refreshEpoch = 0

    private val attachment = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) {
            rows[view]?.let(::scheduleIfMissing)
        }
        override fun onViewDetachedFromWindow(view: View) = Unit
    }

    fun bind(button: CompoundButton, info: ApplicationInfo, label: CharSequence, strings: Context) {
        val previous = rows[button]
        if (previous == null) {
            button.addOnAttachStateChangeListener(attachment)
            button.setOnCheckedChangeListener { view, checked ->
                if (!rendering) rows[view]?.let { change(view, it, checked) }
            }
        }
        val row = previous?.takeIf { it.info === info && it.label == label } ?: Row(info, label, strings)
        rows[button] = row
        render(button, row)
        if (button.isAttachedToWindow) scheduleIfMissing(row)
    }

    private fun scheduleIfMissing(row: Row) {
        if (row.key !in writing && modes.get(row.key) == null) scheduleRead()
    }

    private fun scheduleRead() {
        if (closed) return
        if (readPending) {
            readAgain = true
            return
        }
        readPending = true
        main.post {
            readAgain = false
            val batch = rows.entries.asSequence().filter { (button, row) ->
                button.isAttachedToWindow && row.key !in writing && modes.get(row.key) == null
            }.map { it.value }.distinctBy(Row::key).toList()
            if (batch.isEmpty()) {
                readPending = false
                return@post
            }
            val epoch = refreshEpoch
            worker.execute {
                val loaded = batch.associate { it.key to runCatching { ops.read(it.info) }.getOrDefault(UNAVAILABLE) }
                main.post {
                    if (closed) return@post
                    readPending = false
                    if (epoch == refreshEpoch) {
                        loaded.forEach { (key, mode) -> if (key !in writing) modes.put(key, mode) }
                        rows.forEach { (button, row) -> if (row.key in loaded) render(button, row) }
                    }
                    if (readAgain || epoch != refreshEpoch) scheduleRead()
                }
            }
        }
    }

    fun refresh() {
        refreshEpoch++
        modes.evictAll()
        rows.forEach(::render)
        scheduleRead()
    }

    private fun render(button: CompoundButton, row: Row) {
        val mode = modes.get(row.key)
        if (button.contentDescription != row.label) button.contentDescription = row.label
        val description = row.strings.getText(when (mode) {
            AppOpsManager.MODE_ALLOWED -> R.string.app_playback_allow
            AppOpsManager.MODE_IGNORED, AppOpsManager.MODE_ERRORED -> R.string.app_playback_mute
            AppOpsManager.MODE_DEFAULT -> R.string.app_playback_default
            AppOpsManager.MODE_FOREGROUND -> R.string.app_playback_foreground
            UNAVAILABLE -> R.string.app_playback_failed
            null -> R.string.app_playback_loading
            else -> R.string.app_playback_unknown
        })
        if (button.stateDescription != description) button.stateDescription = description
        val checked = mode == AppOpsManager.MODE_ALLOWED
        if (button.isChecked != checked) {
            rendering = true
            try { button.isChecked = checked } finally { rendering = false }
        }
        button.isEnabled = mode != null && mode != UNAVAILABLE && row.key !in writing
    }

    private fun change(button: CompoundButton, row: Row, checked: Boolean) {
        if (closed || rows[button] !== row || !writing.add(row.key)) return
        rows.forEach { (view, item) -> if (item.key == row.key) render(view, item) }
        val requested = if (checked) AppOpsManager.MODE_ALLOWED else AppOpsManager.MODE_IGNORED
        worker.execute {
            val actual = runCatching { ops.set(row.info, requested) }
                .getOrElse {
                    HookEntry.log("APP_PLAYBACK_WRITE ${it.cause?.javaClass?.simpleName ?: it.javaClass.simpleName}")
                    runCatching { ops.read(row.info) }.getOrDefault(UNAVAILABLE)
                }
            main.post {
                if (closed) return@post
                writing.remove(row.key)
                modes.put(row.key, actual)
                rows.forEach { (view, item) -> if (item.key == row.key) render(view, item) }
                if (actual != requested && button.isAttachedToWindow) {
                    Toast.makeText(button.context, row.strings.getText(R.string.app_playback_failed), Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    fun readyForHotReload(): Boolean = writing.isEmpty()

    fun close() {
        closed = true
        rows.keys.forEach {
            it.removeOnAttachStateChangeListener(attachment)
            it.setOnCheckedChangeListener(null)
        }
        rows.clear()
        modes.evictAll()
        main.removeCallbacksAndMessages(null)
        worker.shutdownNow()
    }

    private companion object {
        const val UNAVAILABLE = -1
    }
}
