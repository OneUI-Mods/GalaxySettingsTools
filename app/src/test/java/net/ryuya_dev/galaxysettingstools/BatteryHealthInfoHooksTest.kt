package net.ryuya_dev.galaxysettingstools

import java.io.File
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BatteryHealthInfoHooksTest {
    private val battery = "/sys/class/power_supply/battery"
    private val sample = mapOf(
        "/efs/FactoryApp/asoc" to "99\n",
        "$battery/fg_fullcapnom" to "5195\n",
        "$battery/fg_capacity" to " 0x1360  0x0\t0x12ab 0x1000 0x144B 0x0\n",
        "$battery/batt_capacity_max" to "978",
        "$battery/cisd_data_json" to """"CYCLE":"272","CAP_MAX":"5185","CAP_MIN":"4760"""",
        "$battery/cisd_data_d_json" to """"CAP_MAX_D":"5050","CAP_MIN_D":"4800"""",
    )
    private val japanese by lazy { batteryStrings("values-ja") }

    private fun snapshot(nodes: Map<String, String>) = readBatterySnapshot(nodes::get)

    private fun BatterySnapshot.summaries() = formatSummaries(Locale.JAPAN, japanese::getValue)

    /** 実際の翻訳を使い、端末や Android のコンテキストなしで表示を検証する。 */
    private fun batteryStrings(directory: String): Map<Int, String> {
        val file = File("src/main/res/$directory/strings.xml")
        val strings = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
            .getElementsByTagName("string")
        return buildMap {
            for (i in 0 until strings.length) {
                val item = strings.item(i)
                val name = item.attributes.getNamedItem("name").nodeValue
                if (!name.startsWith("battery_")) continue
                val id = R.string::class.java.getField(name).getInt(null)
                assertNull("$directory/$name", put(id, item.textContent))
            }
        }
    }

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
            when (path) {
                "/efs/FactoryApp/asoc" -> "93"
                "$battery/fg_fullcapnom" -> "4100"
                else -> null
            }
        }
        assertEquals(BatterySnapshot(93, 93, 4100), snapshot)
        assertEquals(1, paths.count { it == "/efs/FactoryApp/asoc" })
        assertEquals(paths.size, paths.distinct().size)
        assertTrue(paths.none { it.endsWith("fg_asoc") })
        val fallback = readBatterySnapshot { if (it.endsWith("fg_asoc")) "120" else "-1" }
        assertEquals(BatterySnapshot(null, 100, null), fallback)
        assertNull(fallback.summaries().asoc)
    }

    @Test
    fun s26UltraShowsMeasuredRatioAndInternalFactorSeparately() {
        val data = snapshot(sample)
        assertEquals(
            BatterySnapshot(
                asoc = 99,
                health = 99,
                nominalFullCapacityMah = 5195,
                reportedFullCapacityMah = 4960,
                initialPeakCapacityMah = 5185,
                capacityMaxPermille = 978,
                dailyMinCapacityMah = 4800,
                dailyMaxCapacityMah = 5050,
            ),
            data,
        )
        assertEquals(
            BatterySummaries(
                asoc = "99%",
                realHealth = "95.7%（4,960 / 5,185 mAh・内部係数 97.8%）",
                actualFullCapacity = "4,960 mAh（本日 4,800〜5,050 mAh）",
                fullCapacity = "5,195 mAh",
            ),
            data.summaries(),
        )
    }

    @Test
    fun localizesPercentPlacementAndSeparatorsAndKeepsOneDecimal() {
        val turkish = batteryStrings("values-tr")
        val data = snapshot(sample + ("$battery/batt_capacity_max" to "1000"))
        val summaries = data.formatSummaries(Locale.forLanguageTag("tr-TR"), turkish::getValue)
        assertEquals("%99", summaries.asoc)
        assertEquals("%95,7 (4.960 / 5.185 mAh, dahili katsayı %100,0)", summaries.realHealth)
        assertEquals("4.960 mAh (bugün 4.800–5.050 mAh)", summaries.actualFullCapacity)
        assertEquals("5.195 mAh", summaries.fullCapacity)
    }

    @Test
    fun rejectsOtherLayoutsAndMalformedHexWithoutLosingIndependentReadings() {
        for (raw in listOf(
            "0x1360 0x0 0x0 0x0 0x1000 0x0",
            "0x1360 0x0 0x0 0x0 0x2896 0x0",
            "0x1360 0x0 0x0 0x0 0x0a25 0x0",
            "0x1360 0x0 0x0 0x0 0x144b",
            "0x1360 0x0 0x0 0x0 0x144b 0xZZ",
            "0x1360 0x0 0x0 0x0 144b 0x0",
            "0xFFFFFFFF 0x0 0x0 0x0 0x144b 0x0",
            "0x01f3 0x0 0x0 0x0 0x144b 0x0",
            "0x4e21 0x0 0x0 0x0 0x144b 0x0",
        )) {
            val data = snapshot(sample + ("$battery/fg_capacity" to raw))
            assertNull(raw, data.reportedFullCapacityMah)
            val summaries = data.summaries()
            assertNull(summaries.actualFullCapacity)
            assertEquals("97.8%（内部係数）", summaries.realHealth)
            assertEquals("5,195 mAh", summaries.fullCapacity)
        }
    }

    @Test
    fun requiresValidIndependentNominalAndChecksBothToleranceBoundaries() {
        for (value in listOf("", "499", "20001", "invalid")) {
            val data = snapshot(sample + ("$battery/fg_fullcapnom" to value))
            assertNull(data.nominalFullCapacityMah)
            assertNull(data.reportedFullCapacityMah)
        }
        assertNull(snapshot(sample - "$battery/fg_fullcapnom").reportedFullCapacityMah)
        fun reported(nominal: Int, embedded: Int): Int? = snapshot(
            mapOf(
                "$battery/fg_fullcapnom" to nominal.toString(),
                "$battery/fg_capacity" to "0x1360 0x0 0x0 0x0 0x${embedded.toString(16)} 0x0 0x1",
            ),
        ).reportedFullCapacityMah
        for ((nominal, tolerance) in listOf(5195 to 259, 1000 to 100)) {
            assertEquals(4960, reported(nominal, nominal - tolerance))
            assertEquals(4960, reported(nominal, nominal + tolerance))
            assertNull(reported(nominal, nominal - tolerance - 1))
            assertNull(reported(nominal, nominal + tolerance + 1))
        }
        assertNull(reported(500, 499))
        assertNull(reported(20000, 20001))
    }

    @Test
    fun missingNodesSelectOnlyAvailableSummaries() {
        val ratioOnly = snapshot(sample - "$battery/batt_capacity_max" - "$battery/cisd_data_d_json").summaries()
        assertEquals("95.7%（4,960 / 5,185 mAh）", ratioOnly.realHealth)
        assertEquals("4,960 mAh", ratioOnly.actualFullCapacity)
        for (node in listOf("fg_capacity", "fg_fullcapnom", "cisd_data_json")) {
            val summaries = snapshot(sample - "$battery/$node").summaries()
            assertEquals("97.8%（内部係数）", summaries.realHealth)
            if (node != "cisd_data_json") assertNull(summaries.actualFullCapacity)
        }
        val noHealth = snapshot(sample - "$battery/batt_capacity_max" - "$battery/cisd_data_json").summaries()
        assertNull(noHealth.realHealth)
        assertEquals("4,960 mAh（本日 4,800〜5,050 mAh）", noHealth.actualFullCapacity)
        assertEquals(BatterySummaries(null, null, null, null), snapshot(emptyMap()).summaries())
    }

    @Test
    fun dailyReadingsRequireAnOrderedPairAndCollapseEqualValues() {
        fun daily(raw: String) = snapshot(sample + ("$battery/cisd_data_d_json" to raw))
        val equal = daily(""""CAP_MIN_D":"5050", "CAP_MAX_D" : "5050"""")
        assertEquals("4,960 mAh（本日 5,050 mAh）", equal.summaries().actualFullCapacity)
        for (raw in listOf(
            """"CAP_MIN_D":"5051","CAP_MAX_D":"5050"""",
            """"CAP_MIN_D":"499","CAP_MAX_D":"5050"""",
            """"CAP_MIN_D":"4800","CAP_MAX_D":"20001"""",
            """"CAP_MIN_D":"4800"""",
            """"CAP_MAX_D":"5050"""",
        )) {
            val data = daily(raw)
            assertNull(data.dailyMinCapacityMah)
            assertNull(data.dailyMaxCapacityMah)
            assertEquals("4,960 mAh", data.summaries().actualFullCapacity)
        }
    }

    @Test
    fun rejectsInvalidPeakAndFactorAndPreservesRegulatoryLimits() {
        for (raw in listOf(
            """"CAP_MAX_D":"5185"""", """"CAP_MAX":5185""", """"CAP_MAX":"499"""",
            """"CAP_MAX":"20001"""", """"CAP_MAX":"999999999999"""", """"CAP_MAX":"5185mAh"""",
        )) {
            assertNull(snapshot(sample + ("$battery/cisd_data_json" to raw)).initialPeakCapacityMah)
        }
        for ((value, expected) in listOf(499 to null, 500 to 500, 1100 to 1100, 1101 to null)) {
            val data = snapshot(mapOf("$battery/batt_capacity_max" to value.toString()))
            assertEquals(expected, data.capacityMaxPermille)
        }
        for ((value, expected) in listOf(0 to null, 1 to 1, 100 to 100, 150 to 100, 151 to null)) {
            val data = snapshot(mapOf("/efs/FactoryApp/asoc" to "101", "$battery/fg_asoc" to value.toString()))
            assertNull(data.asoc)
            assertEquals(expected, data.health)
        }
    }

    @Test
    fun translationsIncludeEveryBatteryLabelAndEachArgumentExactlyOnce() {
        val argumentCounts = mapOf(
            R.string.battery_health_info_summary to 0,
            R.string.battery_asoc_title to 0,
            R.string.battery_real_health_title to 0,
            R.string.battery_actual_full_capacity_title to 0,
            R.string.battery_full_capacity_title to 0,
            R.string.battery_capacity_mah to 1,
            R.string.battery_real_health_ratio to 3,
            R.string.battery_real_health_with_factor to 4,
            R.string.battery_real_health_factor to 1,
            R.string.battery_capacity_today to 2,
            R.string.battery_capacity_today_range to 3,
        )
        for (suffix in listOf("", "-ja", "-ko", "-zh-rCN", "-zh-rTW", "-ru", "-pt-rBR", "-in", "-tr", "-es")) {
            val strings = batteryStrings("values$suffix")
            for ((id, count) in argumentCounts) {
                val text = strings.getValue(id)
                assertTrue(text.isNotBlank())
                assertEquals(text, count, text.count { it == '%' })
                for (index in 1..count) assertTrue(text, "%$index\$s" in text)
            }
        }
    }
}
