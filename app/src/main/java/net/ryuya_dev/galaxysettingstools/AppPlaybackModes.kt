package net.ryuya_dev.galaxysettingstools

import android.app.AppOpsManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.widget.CompoundButton
import android.widget.Toast
import dev.ryuya.xposedkit.snapshotKeys
import dev.ryuya.xposedkit.snapshotPairs
import dev.ryuya.xposedkit.snapshotValues
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * アプリごとの音声再生スイッチの状態キャッシュ・一括プリロード・一括有効化を管理する。
 *
 * キャッシュを無制限マップで保持しつつ一括プリロードし、バインド時の描画では
 * `jumpDrawablesToCurrentState()` でリサイクル由来の OFF→ON チラつきを完全に防止する。
 */
internal class AppPlaybackModes(private val ops: AppPlaybackOps) {
    private data class Row(val info: ApplicationInfo, val label: CharSequence, val strings: Context) {
        val key = AppPlaybackPolicy.Key(info.packageName, info.uid)
    }

    private val main = Handler(Looper.getMainLooper())
    private val worker = ThreadPoolExecutor(
        1, 1, 1L, TimeUnit.SECONDS, LinkedBlockingQueue(),
    ) { task ->
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            task.run()
        }, "AppPlaybackModes")
    }.apply { allowCoreThreadTimeOut(true) }
    private val rows = WeakHashMap<CompoundButton, Row>()
    private val modes = ConcurrentHashMap<AppPlaybackPolicy.Key, Int>()
    private val writing = mutableSetOf<AppPlaybackPolicy.Key>()
    private var bulkWriting = false
    private var preloadedOverrides = false
    private var rendering = false
    private var closed = false
    private var refreshEpoch = 0

    /** キャッシュや書き込み状態の変化時にヘッダー表示などを再同期するコールバック。 */
    var onStateChanged: (() -> Unit)? = null

    init {
        preloadOverridesOnly()
    }

    /** 画面表示直前に `getPackagesForOps` だけを先読みし、初回描画のキャッシュヒット率を高める。 */
    private fun preloadOverridesOnly() {
        if (closed) return
        val epoch = refreshEpoch
        worker.execute {
            val overrides = ops.readAllOverrides() ?: return@execute
            main.post {
                if (closed || epoch != refreshEpoch) return@post
                overrides.forEach { (key, mode) ->
                    if (key !in writing) modes[key] = mode
                }
                preloadedOverrides = true
                rows.snapshotPairs().forEach { (button, row) -> render(button, row, animate = false) }
                onStateChanged?.invoke()
            }
        }
    }

    /** 一覧全体の `PLAY_AUDIO` 状態を一括プリロードする。 */
    fun preload(infos: List<ApplicationInfo>) {
        if (closed || infos.isEmpty()) return
        val snapshot = infos.distinctBy { AppPlaybackPolicy.Key(it.packageName, it.uid) }
        val epoch = refreshEpoch
        worker.execute {
            val overrides = ops.readAllOverrides()
            val loaded = if (overrides != null) {
                val keys = snapshot.map { AppPlaybackPolicy.Key(it.packageName, it.uid) }
                AppPlaybackPolicy.mergePreload(keys, overrides)
            } else {
                snapshot.associate { info ->
                    AppPlaybackPolicy.Key(info.packageName, info.uid) to
                        runCatching { ops.read(info) }.getOrDefault(AppPlaybackPolicy.MODE_UNAVAILABLE)
                }
            }
            main.post {
                if (closed || epoch != refreshEpoch) return@post
                loaded.forEach { (key, mode) ->
                    if (key !in writing) modes[key] = mode
                }
                if (overrides != null) preloadedOverrides = true
                rows.snapshotPairs().forEach { (button, row) -> render(button, row, animate = false) }
                onStateChanged?.invoke()
            }
        }
    }

    fun bind(button: CompoundButton, info: ApplicationInfo, label: CharSequence, strings: Context) {
        val previous = rows[button]
        if (previous == null) {
            button.setOnCheckedChangeListener { view, checked ->
                if (!rendering) rows[view]?.let { change(view, it, checked) }
            }
        }
        val row = previous?.takeIf { it.info === info && it.label == label } ?: Row(info, label, strings)
        rows[button] = row
        // キャッシュ未ヒット時のみ、既定値（一括取得済みなら ALLOWED、未取得なら軽量同期 read）で
        // 即座に確定値を解決し、「仮に OFF を描画してから後から ON へ書き換わる」現象を防ぐ。
        if (modes[row.key] == null && row.key !in writing) {
            val resolved = if (preloadedOverrides) {
                AppPlaybackPolicy.MODE_ALLOWED
            } else {
                runCatching { ops.read(info) }.getOrDefault(AppPlaybackPolicy.MODE_UNAVAILABLE)
            }
            modes[row.key] = resolved
        }
        render(button, row, animate = false)
    }

    /** 画面復帰時などに外部変更を取り込む。既存の表示を一旦 OFF に落とさず差分のみ反映する。 */
    fun refresh(infos: List<ApplicationInfo> = emptyList()) {
        if (closed) return
        refreshEpoch++
        val epoch = refreshEpoch
        val attachedRows = rows.snapshotValues().distinctBy(Row::key)
        val targets = buildList {
            addAll(infos)
            attachedRows.forEach { add(it.info) }
        }.distinctBy { AppPlaybackPolicy.Key(it.packageName, it.uid) }

        worker.execute {
            val overrides = ops.readAllOverrides()
            val refreshed = if (overrides != null) {
                val keys = targets.map { AppPlaybackPolicy.Key(it.packageName, it.uid) }
                AppPlaybackPolicy.mergePreload(keys, overrides)
            } else {
                targets.associate { info ->
                    AppPlaybackPolicy.Key(info.packageName, info.uid) to
                        runCatching { ops.read(info) }.getOrDefault(AppPlaybackPolicy.MODE_UNAVAILABLE)
                }
            }
            main.post {
                if (closed || epoch != refreshEpoch) return@post
                if (overrides != null) {
                    preloadedOverrides = true
                    modes.keys.removeAll { it !in writing && it !in refreshed }
                }
                refreshed.forEach { (key, mode) ->
                    if (key !in writing) modes[key] = mode
                }
                rows.snapshotPairs().forEach { (button, row) -> render(button, row, animate = false) }
                onStateChanged?.invoke()
            }
        }
    }

    fun countMuted(infos: List<ApplicationInfo>): Int {
        if (infos.isEmpty()) return 0
        val keys = infos.map { AppPlaybackPolicy.Key(it.packageName, it.uid) }
        return AppPlaybackPolicy.countMuted(keys, modes)
    }

    fun isBulkWriting(): Boolean = bulkWriting

    /** 指定一覧のうち許可されていない全アプリを一括で `MODE_ALLOWED` に設定する。 */
    fun enableAll(
        infos: List<ApplicationInfo>,
        onComplete: (AppPlaybackPolicy.BulkEnableResult) -> Unit,
    ) {
        if (closed || bulkWriting) return
        val targets = infos.distinctBy { AppPlaybackPolicy.Key(it.packageName, it.uid) }
        bulkWriting = true
        rows.snapshotPairs().forEach { (button, row) -> render(button, row, animate = false) }
        onStateChanged?.invoke()

        val epoch = refreshEpoch
        worker.execute {
            var enabledCount = 0
            var failedCount = 0
            var alreadyAllowedCount = 0
            val updated = LinkedHashMap<AppPlaybackPolicy.Key, Int>(targets.size)

            for (info in targets) {
                val key = AppPlaybackPolicy.Key(info.packageName, info.uid)
                val current = modes[key] ?: runCatching { ops.read(info) }.getOrDefault(AppPlaybackPolicy.MODE_UNAVAILABLE)
                if (AppPlaybackPolicy.isAllowed(current)) {
                    updated[key] = AppPlaybackPolicy.MODE_ALLOWED
                    alreadyAllowedCount++
                    continue
                }
                val actual = runCatching { ops.set(info, AppOpsManager.MODE_ALLOWED) }
                    .getOrElse {
                        HookEntry.log("APP_PLAYBACK_BULK_WRITE ${info.packageName} ${it.cause?.javaClass?.simpleName ?: it.javaClass.simpleName}")
                        runCatching { ops.read(info) }.getOrDefault(AppPlaybackPolicy.MODE_UNAVAILABLE)
                    }
                updated[key] = actual
                if (AppPlaybackPolicy.isAllowed(actual)) enabledCount++ else failedCount++
            }

            main.post {
                if (closed) return@post
                bulkWriting = false
                if (epoch == refreshEpoch) {
                    updated.forEach { (key, mode) -> if (key !in writing) modes[key] = mode }
                }
                rows.snapshotPairs().forEach { (button, row) -> render(button, row, animate = true) }
                onStateChanged?.invoke()
                onComplete(AppPlaybackPolicy.BulkEnableResult(enabledCount, failedCount, alreadyAllowedCount))
            }
        }
    }

    private fun render(button: CompoundButton, row: Row, animate: Boolean) {
        val mode = modes[row.key]
        if (button.contentDescription != row.label) button.contentDescription = row.label
        val description = row.strings.getText(when (mode) {
            AppOpsManager.MODE_ALLOWED -> R.string.app_playback_allow
            AppOpsManager.MODE_IGNORED, AppOpsManager.MODE_ERRORED -> R.string.app_playback_mute
            AppOpsManager.MODE_DEFAULT -> R.string.app_playback_default
            AppOpsManager.MODE_FOREGROUND -> R.string.app_playback_foreground
            AppPlaybackPolicy.MODE_UNAVAILABLE -> R.string.app_playback_failed
            null -> R.string.app_playback_loading
            else -> R.string.app_playback_unknown
        })
        if (button.stateDescription != description) button.stateDescription = description
        val checked = AppPlaybackPolicy.isAllowed(mode)
        if (button.isChecked != checked) {
            rendering = true
            try {
                button.isChecked = checked
                if (!animate) button.jumpDrawablesToCurrentState()
            } finally {
                rendering = false
            }
        } else if (!animate) {
            // リサイクル直前のアニメーション途中状態を確実に現在値へスナップする。
            button.jumpDrawablesToCurrentState()
        }
        button.isEnabled = !bulkWriting && mode != null && mode != AppPlaybackPolicy.MODE_UNAVAILABLE && row.key !in writing
    }

    private fun change(button: CompoundButton, row: Row, checked: Boolean) {
        if (closed || bulkWriting || rows[button] !== row || !writing.add(row.key)) return
        rows.snapshotPairs().forEach { (view, item) -> if (item.key == row.key) render(view, item, animate = true) }
        val requested = if (checked) AppOpsManager.MODE_ALLOWED else AppOpsManager.MODE_IGNORED
        worker.execute {
            val actual = runCatching { ops.set(row.info, requested) }
                .getOrElse {
                    HookEntry.log("APP_PLAYBACK_WRITE ${it.cause?.javaClass?.simpleName ?: it.javaClass.simpleName}")
                    runCatching { ops.read(row.info) }.getOrDefault(AppPlaybackPolicy.MODE_UNAVAILABLE)
                }
            main.post {
                if (closed) return@post
                writing.remove(row.key)
                modes[row.key] = actual
                rows.snapshotPairs().forEach { (view, item) -> if (item.key == row.key) render(view, item, animate = true) }
                onStateChanged?.invoke()
                if (actual != requested && button.isAttachedToWindow) {
                    Toast.makeText(button.context, row.strings.getText(R.string.app_playback_failed), Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    fun readyForHotReload(): Boolean = writing.isEmpty() && !bulkWriting

    fun close() {
        closed = true
        onStateChanged = null
        rows.snapshotKeys().forEach { it.setOnCheckedChangeListener(null) }
        rows.clear()
        modes.clear()
        main.removeCallbacksAndMessages(null)
        worker.shutdownNow()
    }
}
