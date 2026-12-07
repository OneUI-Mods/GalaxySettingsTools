package net.ryuya_dev.galaxysettingstools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** アプリごとの音声再生モード統合および一括有効化判定の単体テスト。 */
class AppPlaybackPolicyTest {
    @Test
    fun mergePreloadDefaultsMissingAppsToAllowedWhileKeepingOverrides() {
        val a = AppPlaybackPolicy.Key("com.example.a", 10001)
        val b = AppPlaybackPolicy.Key("com.example.b", 10002)
        val c = AppPlaybackPolicy.Key("com.example.c", 10003)

        val merged = AppPlaybackPolicy.mergePreload(
            entries = listOf(a, b),
            overrides = mapOf(b to 1, c to 2),
        )

        assertEquals(AppPlaybackPolicy.MODE_ALLOWED, merged[a])
        assertEquals(1, merged[b])
        assertEquals(2, merged[c])
        assertTrue(AppPlaybackPolicy.isAllowed(merged[a]))
        assertFalse(AppPlaybackPolicy.isAllowed(merged[b]))
    }

    @Test
    fun countMutedDeduplicatesEntriesAndIgnoresAllowedOrUnavailable() {
        val a = AppPlaybackPolicy.Key("com.example.a", 10001)
        val b = AppPlaybackPolicy.Key("com.example.b", 10002)
        val c = AppPlaybackPolicy.Key("com.example.c", 10003)
        val d = AppPlaybackPolicy.Key("com.example.d", 10004)

        val modes = mapOf(
            a to AppPlaybackPolicy.MODE_ALLOWED,
            b to 1, // MODE_IGNORED
            c to 2, // MODE_ERRORED
            d to AppPlaybackPolicy.MODE_UNAVAILABLE,
        )

        assertEquals(2, AppPlaybackPolicy.countMuted(listOf(a, b, b, c, d), modes))
        assertFalse(AppPlaybackPolicy.needsEnable(AppPlaybackPolicy.MODE_ALLOWED))
        assertFalse(AppPlaybackPolicy.needsEnable(AppPlaybackPolicy.MODE_UNAVAILABLE))
        assertFalse(AppPlaybackPolicy.needsEnable(null))
        assertTrue(AppPlaybackPolicy.needsEnable(1))
    }
}
