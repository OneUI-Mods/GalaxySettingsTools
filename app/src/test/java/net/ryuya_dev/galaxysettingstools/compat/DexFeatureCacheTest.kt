package net.ryuya_dev.galaxysettingstools.compat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean

/** DexFeatureCache および SettingsDexResolvers のキー拡充・上限管理・例外時クローズ・未一致フォールバック防止を検証するテスト。 */
class DexFeatureCacheTest {
    @Test
    fun buildKeySeparatesSchemaFingerprintSdkHostAndSplits() {
        val base = DexFeatureCache.buildKey(
            feature = "sound_playback_settings",
            schemaVersion = DexFeatureCache.SCHEMA_VERSION,
            moduleVersion = 81,
            sdkInt = 37,
            fingerprint = "fp-a",
            hostVersionCode = 1700L,
            hostLastUpdateTime = 1000L,
            apkSpecs = listOf("/system/SecSettings.apk:200:100", "/system/split_a.apk:50:100"),
        )
        val diffFeature = DexFeatureCache.buildKey(
            "sound_playback_list", DexFeatureCache.SCHEMA_VERSION, 81, 37, "fp-a", 1700L, 1000L,
            listOf("/system/SecSettings.apk:200:100", "/system/split_a.apk:50:100"),
        )
        val diffSchema = DexFeatureCache.buildKey(
            "sound_playback_settings", DexFeatureCache.SCHEMA_VERSION + 1, 81, 37, "fp-a", 1700L, 1000L,
            listOf("/system/SecSettings.apk:200:100", "/system/split_a.apk:50:100"),
        )
        val diffFingerprint = DexFeatureCache.buildKey(
            "sound_playback_settings", DexFeatureCache.SCHEMA_VERSION, 81, 37, "fp-b", 1700L, 1000L,
            listOf("/system/SecSettings.apk:200:100", "/system/split_a.apk:50:100"),
        )
        val diffSdk = DexFeatureCache.buildKey(
            "sound_playback_settings", DexFeatureCache.SCHEMA_VERSION, 81, 36, "fp-a", 1700L, 1000L,
            listOf("/system/SecSettings.apk:200:100", "/system/split_a.apk:50:100"),
        )
        val diffHostVersion = DexFeatureCache.buildKey(
            "sound_playback_settings", DexFeatureCache.SCHEMA_VERSION, 81, 37, "fp-a", 1701L, 1000L,
            listOf("/system/SecSettings.apk:200:100", "/system/split_a.apk:50:100"),
        )
        val diffLastUpdate = DexFeatureCache.buildKey(
            "sound_playback_settings", DexFeatureCache.SCHEMA_VERSION, 81, 37, "fp-a", 1700L, 2000L,
            listOf("/system/SecSettings.apk:200:100", "/system/split_a.apk:50:100"),
        )
        val diffSplit = DexFeatureCache.buildKey(
            "sound_playback_settings", DexFeatureCache.SCHEMA_VERSION, 81, 37, "fp-a", 1700L, 1000L,
            listOf("/system/SecSettings.apk:200:100", "/system/split_b.apk:50:100"),
        )
        val reorderedSplits = DexFeatureCache.buildKey(
            "sound_playback_settings", DexFeatureCache.SCHEMA_VERSION, 81, 37, "fp-a", 1700L, 1000L,
            listOf("/system/split_a.apk:50:100", "/system/SecSettings.apk:200:100"),
        )

        assertEquals(base, reorderedSplits)
        for (other in listOf(diffFeature, diffSchema, diffFingerprint, diffSdk, diffHostVersion, diffLastUpdate, diffSplit)) {
            assertNotEquals(base, other)
        }
    }

    @Test
    fun encodeAndDecodeRoundTripPreservesBindingsAndTimestamp() {
        val bindings = linkedMapOf(
            "sound" to "com.samsung.android.settings.asbase.audio.SoundSettings",
            "dashboard" to "com.android.settings.dashboard.DashboardFragment",
        )
        val raw = DexFeatureCache.encode("ready", bindings, updatedAt = 123456789L)
        val entry = DexFeatureCache.decodeEntry(raw)
        assertNotNull(entry)
        assertEquals("ready", entry!!.state)
        assertEquals(123456789L, entry.updatedAt)
        assertEquals(bindings, entry.bindings)

        // 旧形式（タイムスタンプなし）の後方互換デコードも維持される。
        val legacy = DexFeatureCache.decodeRaw("ready\nsound=A")
        assertEquals("ready", legacy?.first)
        assertEquals(mapOf("sound" to "A"), legacy?.second)
    }

    @Test
    fun decodeRejectsUnknownState() {
        assertNull(DexFeatureCache.decodeRaw("corrupted\na=b"))
        assertNull(DexFeatureCache.decodeRaw(""))
    }

    @Test
    fun selectEvictionKeysEvictsOldestEntriesWithoutClearingAll() {
        val existing = linkedMapOf<String, Long>()
        // 既存 64 件（f0 が最古、f63 が最新）＋ 同一機能の旧世代
        for (i in 0 until 64) {
            existing["feat_$i|old"] = 1000L + i
        }
        existing["target_feat|v1"] = 500L

        val evicted = DexFeatureCache.selectEvictionKeys(
            existingTimestamps = existing,
            incomingKey = "target_feat|v2",
            maxEntries = 64,
        )

        // 同一機能の旧世代 + 上限超過分 1 件（最古の feat_0）のみ削除され、残りの 63 件は保持される。
        assertEquals(setOf("target_feat|v1", "feat_0|old"), evicted.toSet())
        assertFalse(evicted.contains("feat_63|old"))
    }

    @Test
    fun openAndConfigureBridgeClosesBridgeWhenConfigureThrows() {
        val closed = AtomicBoolean(false)
        var caught = false
        try {
            DexFeatureCache.openAndConfigureBridge(
                create = { "bridge-instance" },
                configure = { throw IllegalStateException("setThreadNum failed") },
                close = { closed.set(true) },
            )
        } catch (_: IllegalStateException) {
            caught = true
        }
        assertTrue(caught)
        assertTrue(closed.get())
    }

    @Test
    fun settingsResolversNeverFillMissingEntriesWithDefaultFallbacks() {
        // SoundPlaybackSettings: dashboard / activity 欠損時は null
        assertNull(
            SettingsDexResolvers.buildSoundPlaybackSettingsBindings(
                mapOf("sound" to "A", "dashboard" to "B"),
            ),
        )
        assertNotNull(
            SettingsDexResolvers.buildSoundPlaybackSettingsBindings(
                mapOf("sound" to "A", "dashboard" to "B", "activity" to "C"),
            ),
        )

        // BatteryHealthInfo: healthController や fragment 欠損時は null
        assertNull(
            SettingsDexResolvers.buildBatteryHealthInfoBindings(
                mapOf("utils" to "U", "availableMethod" to "m", "healthValuesMethod" to "v"),
            ),
        )
        assertNotNull(
            SettingsDexResolvers.buildBatteryHealthInfoBindings(
                mapOf(
                    "utils" to "U",
                    "availableMethod" to "m",
                    "healthController" to "H",
                    "healthValuesMethod" to "v",
                    "fragment" to "F",
                ),
            ),
        )

        // RunningServices: baseActivity や disableAppBarMethod 欠損時は null
        assertNull(
            SettingsDexResolvers.buildRunningServicesBindings(
                mapOf("runningServices" to "R", "processesView" to "P", "refreshUiMethod" to "refreshUi"),
            ),
        )
        assertNotNull(
            SettingsDexResolvers.buildRunningServicesBindings(
                mapOf(
                    "runningServices" to "R",
                    "processesView" to "P",
                    "refreshUiMethod" to "refreshUi",
                    "baseActivity" to "B",
                    "disableAppBarMethod" to "disableExtendedAppBar",
                ),
            ),
        )
    }

    @Test
    fun skipsIndividualLookupOnlyForConfirmedBatchMisses() {
        val requested = listOf("sound|1", "battery|1", "apps|1")
        val loaded = mapOf(
            "sound|1" to DexFeatureCache.CachedEntry("ready", mapOf("a" to "b")),
            "battery|1" to DexFeatureCache.CachedEntry("missing", emptyMap()),
        )
        assertEquals(setOf("apps|1"), DexFeatureCache.batchMisses(requested, loaded))
        assertEquals(requested.toSet(), DexFeatureCache.batchMisses(requested, emptyMap()))
        assertTrue(DexFeatureCache.batchMisses(requested, null).isEmpty())
    }
}
