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
            b to 1, // ミュート中
            c to 2, // 拒否中
            d to AppPlaybackPolicy.MODE_UNAVAILABLE,
        )

        assertEquals(2, AppPlaybackPolicy.countMuted(listOf(a, b, b, c, d), modes))
        assertFalse(AppPlaybackPolicy.needsEnable(AppPlaybackPolicy.MODE_ALLOWED))
        assertFalse(AppPlaybackPolicy.needsEnable(AppPlaybackPolicy.MODE_UNAVAILABLE))
        assertFalse(AppPlaybackPolicy.needsEnable(null))
        assertTrue(AppPlaybackPolicy.needsEnable(1))
    }

    @Test
    fun confirmationFreezesOnlyKnownMutedProfiles() {
        val muted = AppPlaybackPolicy.Key("example", 123)
        val allowed = muted.copy(uid = 100123)
        val unknown = muted.copy(packageName = "unknown")
        val unavailable = muted.copy(packageName = "unavailable")
        val busy = muted.copy(packageName = "busy")
        val modes = mutableMapOf(muted to 1, allowed to 0, unavailable to -1, busy to 2)
        val confirmed = AppPlaybackPolicy.enableTargets(
            listOf(muted, muted, allowed, unknown, unavailable, busy), modes, mapOf(busy to 0),
        )
        modes[unknown] = 1
        modes[allowed] = 1
        modes[unavailable] = 1
        assertEquals(setOf(muted), confirmed)
        val writes = mutableListOf<AppPlaybackPolicy.Key>()
        val result = AppPlaybackPolicy.enableConfirmed(confirmed, hashMapOf(), modes::getValue) {
            writes += it
            AppPlaybackPolicy.MODE_ALLOWED
        }
        assertEquals(listOf(muted), writes)
        assertEquals(AppPlaybackPolicy.BulkEnableResult(1, 0, 0), result)
    }

    @Test
    fun confirmedAppsThatBecomeUnavailableOrAllowedAreNotWritten() {
        val first = AppPlaybackPolicy.Key("example", 123)
        val second = first.copy(uid = 100123)
        val latest = mapOf(first to 0, second to -1)
        val updated = mutableMapOf<AppPlaybackPolicy.Key, Int>()
        val result = AppPlaybackPolicy.enableConfirmed(setOf(first, second), updated, latest::getValue) {
            error("対象外のアプリへの書き込み")
        }
        assertEquals(latest, updated)
        assertEquals(AppPlaybackPolicy.BulkEnableResult(0, 1, 1), result)
    }

    @Test
    fun requestedModeWinsUntilWriteFinishes() {
        val key = AppPlaybackPolicy.Key("example", 123)
        for (requested in listOf(0, 1)) {
            val actual = 1 - requested
            val modes = mapOf(key to actual)
            assertEquals(requested, AppPlaybackPolicy.displayedMode(key, modes, mapOf(key to requested)))
            assertEquals(actual, AppPlaybackPolicy.displayedMode(key, modes, emptyMap()))
        }
    }
}
