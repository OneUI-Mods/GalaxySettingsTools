package net.ryuya_dev.galaxysettingstools

import dev.ryuya.xposedkit.snapshotPairs
import java.io.File
import java.util.WeakHashMap
import java.util.concurrent.Executor
import kotlin.math.roundToInt

/**
 * 開発者向けオプション「実行中のサービス」画面のメモリ内訳を、
 * /proc/meminfo の実測値（MemTotal / MemAvailable）と画面に表示中のプロセス合計 PSS から
 * 整合性のある形（システム/使用中 + アプリ/キャッシュ + 空き = 合計、負値なし）で算出する計算器。
 */
internal object RunningServicesMemoryCalculator {
    private const val PROC_MEMINFO = "/proc/meminfo"

    internal data class ProcMemInfo(
        val memTotalBytes: Long,
        val memAvailableBytes: Long,
        val memFreeBytes: Long,
        val buffersBytes: Long,
        val cachedBytes: Long,
        val shmemBytes: Long,
    ) {
        /** カーネルの MemAvailable を優先し、未取得時のみ安全なフォールバック値を返す。 */
        fun effectiveAvailableBytes(): Long {
            if (memTotalBytes <= 0L) return 0L
            val candidate = if (memAvailableBytes >= 0L) {
                memAvailableBytes
            } else {
                (memFreeBytes + buffersBytes + cachedBytes - shmemBytes).coerceAtLeast(0L)
            }
            return candidate.coerceIn(0L, memTotalBytes)
        }
    }

    internal data class MemoryBreakdown(
        val totalBytes: Long,
        /** 実行中モード時は「システム」、キャッシュモード時は「使用中」。 */
        val highBytes: Long,
        /** 実行中モード時は「アプリ」、キャッシュモード時は「キャッシュ」。 */
        val medBytes: Long,
        /** 両モード共通の「空き」（MemAvailable 基準）。 */
        val lowBytes: Long,
        val primaryPercent: Int,
        val secondaryPercent: Int,
    )

    /** /proc/meminfo を読み取りバイト単位へ変換する。 */
    fun readProcMemInfo(path: String = PROC_MEMINFO): ProcMemInfo? = runCatching {
        val file = File(path)
        if (!file.isFile || !file.canRead()) return@runCatching null
        parseProcMemInfo(file.readText())
    }.getOrNull()

    /** メイン側の更新要求をまとめ、短時間の再描画では直前の測定値を再利用する。 */
    internal class Snapshots<T : Any>(
        private val worker: Executor,
        private val post: (() -> Unit) -> Unit,
        private val clock: () -> Long,
        private val read: () -> ProcMemInfo? = { readProcMemInfo() },
    ) {
        private var current: ProcMemInfo? = null
        private var sampledAt = 0L
        private var reading = false
        private var generation = 0L
        private val waiting = WeakHashMap<T, (T, ProcMemInfo) -> Unit>()

        fun request(target: T, render: (T, ProcMemInfo) -> Unit) {
            val latest = current
            if (latest != null && clock() - sampledAt in 0L until 1_000L) {
                render(target, latest)
                return
            }
            waiting[target] = render
            if (reading) return
            reading = true
            val request = generation
            worker.execute {
                val snapshot = read()
                post {
                    if (generation != request) return@post
                    reading = false
                    current = snapshot
                    sampledAt = clock()
                    val pending = waiting.snapshotPairs()
                    waiting.clear()
                    if (snapshot != null) pending.forEach { (view, update) -> update(view, snapshot) }
                }
            }
        }

        fun clear() {
            generation++
            current = null
            reading = false
            waiting.clear()
        }
    }

    /** /proc/meminfo のテキストを解析する。 */
    internal fun parseProcMemInfo(text: String): ProcMemInfo? {
        var totalKb = -1L
        var availableKb = -1L
        var freeKb = 0L
        var buffersKb = 0L
        var cachedKb = 0L
        var shmemKb = 0L

        for (rawLine in text.lineSequence()) {
            val colon = rawLine.indexOf(':')
            if (colon <= 0) continue
            val key = rawLine.substring(0, colon)
            val valueKb = extractFirstLong(rawLine, colon + 1) ?: continue
            when (key) {
                "MemTotal" -> totalKb = valueKb
                "MemAvailable" -> availableKb = valueKb
                "MemFree" -> freeKb = valueKb
                "Buffers" -> buffersKb = valueKb
                "Cached" -> cachedKb = valueKb
                "Shmem" -> shmemKb = valueKb
            }
        }
        if (totalKb <= 0L) return null
        return ProcMemInfo(
            memTotalBytes = totalKb * 1024L,
            memAvailableBytes = if (availableKb >= 0L) availableKb * 1024L else -1L,
            memFreeBytes = freeKb.coerceAtLeast(0L) * 1024L,
            buffersBytes = buffersKb.coerceAtLeast(0L) * 1024L,
            cachedBytes = cachedKb.coerceAtLeast(0L) * 1024L,
            shmemBytes = shmemKb.coerceAtLeast(0L) * 1024L,
        )
    }

    /**
     * 画面上の 3 項目（high / med / low）とプログレスバー比率を算出する。
     * AOSP 標準の「MemFree + Cached + 背景プロセス PSS」の二重計上を廃止し、
     * lowBytes = MemAvailable、medBytes = 表示中一覧の実合計 PSS、highBytes = 残余使用分とすることで
     * 常に high + med + low == total かつ全項目 >= 0 を保証する。
     */
    internal fun compute(
        memInfo: ProcMemInfo,
        displayedListBytes: Long,
        fallbackCategoryBytes: Long,
    ): MemoryBreakdown {
        val total = memInfo.memTotalBytes.coerceAtLeast(1L)
        val free = memInfo.effectiveAvailableBytes()
        val usedTotal = (total - free).coerceAtLeast(0L)
        val rawCategory = if (displayedListBytes > 0L) displayedListBytes else fallbackCategoryBytes
        val med = rawCategory.coerceIn(0L, usedTotal)
        val high = (usedTotal - med).coerceAtLeast(0L)

        val primaryPct = ((high * 100.0) / total).roundToInt().coerceIn(0, 100)
        val secondaryPct = (((high + med) * 100.0) / total).roundToInt().coerceIn(primaryPct, 100)

        return MemoryBreakdown(
            totalBytes = total,
            highBytes = high,
            medBytes = med,
            lowBytes = free,
            primaryPercent = primaryPct,
            secondaryPercent = secondaryPct,
        )
    }

    private fun extractFirstLong(line: String, startIndex: Int): Long? {
        var i = startIndex
        val len = line.length
        while (i < len && !line[i].isDigit()) i++
        if (i >= len) return null
        var value = 0L
        while (i < len && line[i].isDigit()) {
            value = value * 10L + (line[i] - '0')
            i++
        }
        return value
    }
}
