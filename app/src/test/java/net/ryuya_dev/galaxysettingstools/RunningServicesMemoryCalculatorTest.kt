package net.ryuya_dev.galaxysettingstools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 実行中のサービス画面向けメモリ集計ロジックの整合性を検証する単体テスト。 */
class RunningServicesMemoryCalculatorTest {
    private val sampleMemInfo = """
        MemTotal:       15434748 kB
        MemFree:          910652 kB
        MemAvailable:    7316184 kB
        Buffers:            2896 kB
        Cached:          5964348 kB
        Shmem:            137472 kB
        Slab:             874364 kB
    """.trimIndent()

    @Test
    fun parsesProcMemInfoAndReconcilesToTotalExactly() {
        val parsed = RunningServicesMemoryCalculator.parseProcMemInfo(sampleMemInfo)
        assertNotNull(parsed)
        val total = 15434748L * 1024L
        val available = 7316184L * 1024L
        assertEquals(total, parsed!!.memTotalBytes)
        assertEquals(available, parsed.effectiveAvailableBytes())

        // 実行中のサービス表示モード（一覧合計 3.2 GiB）
        val servicesListBytes = 3_200_000_000L
        val services = RunningServicesMemoryCalculator.compute(
            memInfo = parsed,
            displayedListBytes = servicesListBytes,
            fallbackCategoryBytes = 5_000_000_000L,
        )
        assertEquals(total, services.highBytes + services.medBytes + services.lowBytes)
        assertEquals(servicesListBytes, services.medBytes)
        assertEquals(available, services.lowBytes)
        assertTrue(services.highBytes > 0L)
        assertTrue(services.primaryPercent in 1..99)
        assertTrue(services.secondaryPercent in services.primaryPercent..100)

        // キャッシュされたプロセス表示モード（空きメモリがモード切替でブレないことを確認）
        val cachedListBytes = 2_400_000_000L
        val cached = RunningServicesMemoryCalculator.compute(
            memInfo = parsed,
            displayedListBytes = cachedListBytes,
            fallbackCategoryBytes = 4_000_000_000L,
        )
        assertEquals(total, cached.highBytes + cached.medBytes + cached.lowBytes)
        assertEquals(cachedListBytes, cached.medBytes)
        assertEquals(services.lowBytes, cached.lowBytes)
        assertTrue(cached.highBytes > 0L)
    }

    @Test
    fun neverProducesNegativeSystemMemoryWhenListPssExceedsUsedTotal() {
        val parsed = RunningServicesMemoryCalculator.parseProcMemInfo(sampleMemInfo)!!
        val hugePss = parsed.memTotalBytes * 2
        val result = RunningServicesMemoryCalculator.compute(
            memInfo = parsed,
            displayedListBytes = hugePss,
            fallbackCategoryBytes = 0L,
        )
        assertEquals(0L, result.highBytes)
        assertEquals(parsed.memTotalBytes - parsed.memAvailableBytes, result.medBytes)
        assertEquals(parsed.memAvailableBytes, result.lowBytes)
        assertEquals(parsed.memTotalBytes, result.highBytes + result.medBytes + result.lowBytes)
    }

    @Test
    fun fallsBackWhenMemAvailableMissing() {
        val legacy = """
            MemTotal:       8000000 kB
            MemFree:        1000000 kB
            Buffers:         100000 kB
            Cached:         2000000 kB
            Shmem:           100000 kB
        """.trimIndent()
        val parsed = RunningServicesMemoryCalculator.parseProcMemInfo(legacy)!!
        assertEquals(3_000_000L * 1024L, parsed.effectiveAvailableBytes())
    }

    @Test
    fun coalescesReadsAndDiscardsResultsAfterDisable() {
        val work = ArrayList<Runnable>()
        val posts = ArrayList<() -> Unit>()
        var time = 0L
        var reads = 0
        val snapshots = RunningServicesMemoryCalculator.Snapshots<Any>(
            work::add, { posts.add(it) }, { time },
        ) {
            reads++
            RunningServicesMemoryCalculator.parseProcMemInfo(sampleMemInfo)
        }
        val target = Any()
        var updates = 0
        fun request() = snapshots.request(target) { _, _ -> updates++ }
        request()
        request()
        assertEquals(0, reads)
        work.single().run()
        assertEquals(0, updates)
        posts.single().invoke()
        request()
        assertEquals(2, updates)
        assertEquals(1, reads)
        time = 2_000L
        request()
        work.last().run()
        snapshots.clear()
        posts[1].invoke()
        assertEquals(2, reads)
        assertEquals(2, updates)
    }
}
