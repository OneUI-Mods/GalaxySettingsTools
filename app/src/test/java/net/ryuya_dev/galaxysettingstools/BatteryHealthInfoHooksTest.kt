package net.ryuya_dev.galaxysettingstools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BatteryHealthInfoHooksTest {
    @Test
    fun repeatedRefreshKeepsFirstOrderAndOriginalGroupFlag() {
        for (initial in listOf(true, false)) {
            val original = BatteryOrder(initial)
            val first = Any()
            val second = Any()
            val orders = mutableMapOf(first to Int.MAX_VALUE, second to -10)
            repeat(2) {
                original.remember(first) { orders.getValue(first) }
                orders[first] = 10
                original.remember(second) { orders.getValue(second) }
                orders[second] = 20
            }
            var ordering = !initial
            original.restore({ pref, order -> orders[pref] = order }, { ordering = it })
            assertEquals(initial, ordering)
            assertEquals(mapOf(first to Int.MAX_VALUE, second to -10), orders)
        }
    }

    @Test
    fun singleReadFeedsBothPercentagesAndSkipsUnneededFallback() {
        val paths = mutableListOf<String>()
        val snapshot = readBatterySnapshot { path ->
            paths += path
            if (path.endsWith("fullcapnom")) 4100 else 93
        }
        assertEquals(BatterySnapshot(93, 93, 4100), snapshot)
        assertEquals(2, paths.size)
        assertTrue(paths.none { it.endsWith("fg_asoc") })
        val fallback = readBatterySnapshot { if (it.endsWith("fg_asoc")) 120 else -1 }
        assertEquals(BatterySnapshot(null, 100, null), fallback)
    }
}
