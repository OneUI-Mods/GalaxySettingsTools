package net.ryuya_dev.galaxysettingstools.compat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** DexFeatureCache のキー生成とシリアライズ往復を検証する単体テスト。 */
class DexFeatureCacheTest {
    @Test
    fun buildKeySeparatesFeaturesAndVersions() {
        val k1 = DexFeatureCache.buildKey("sound_playback_settings", "/system/priv-app/SecSettings/SecSettings.apk", 100L, 200L, 74)
        val k2 = DexFeatureCache.buildKey("sound_playback_list", "/system/priv-app/SecSettings/SecSettings.apk", 100L, 200L, 74)
        val k3 = DexFeatureCache.buildKey("sound_playback_settings", "/system/priv-app/SecSettings/SecSettings.apk", 100L, 200L, 75)
        assertEquals("sound_playback_settings|74|200|100|/system/priv-app/SecSettings/SecSettings.apk", k1)
        assert(k1 != k2)
        assert(k1 != k3)
    }

    @Test
    fun encodeAndDecodeRoundTripPreservesBindings() {
        val bindings = linkedMapOf(
            "sound" to "com.samsung.android.settings.asbase.audio.SoundSettings",
            "dashboard" to "com.android.settings.dashboard.DashboardFragment",
        )
        val raw = DexFeatureCache.encode("ready", bindings)
        val decoded = DexFeatureCache.decodeRaw(raw)
        assertEquals("ready", decoded?.first)
        assertEquals(bindings, decoded?.second)
    }

    @Test
    fun decodeRejectsUnknownState() {
        assertNull(DexFeatureCache.decodeRaw("corrupted\na=b"))
        assertNull(DexFeatureCache.decodeRaw(""))
    }
}
