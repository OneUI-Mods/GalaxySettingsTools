package net.ryuya_dev.galaxysettingstools

import org.junit.Assert.*
import org.junit.Test

open class StartupPolicyTest {
    @Test
    open fun threeConfirmedEarlyCrashesBlockNextStart() {
        var n: Int = 0
        n = StartupPolicy.nextCount(n, false, 500, 1000, StartupPolicy.Exit.CRASH)
        assertEquals(1, n)
        n = StartupPolicy.nextCount(n, false, 1000, 2000, StartupPolicy.Exit.CRASH)
        assertEquals(2, n)
        assertEquals(3, StartupPolicy.nextCount(n, false, 2000, 3000, StartupPolicy.Exit.CRASH))
    }

    @Test
    open fun intentionalRestartsDoNotAccumulate() {
        assertEquals(
            0,
            StartupPolicy.nextCount(2, false, 1000, 2000, StartupPolicy.Exit.INTENTIONAL),
        )
    }

    @Test
    open fun stableAndWidelySpacedRunsReset() {
        assertEquals(0, StartupPolicy.nextCount(2, true, 1000, 2000, StartupPolicy.Exit.UNKNOWN))
        assertEquals(0, StartupPolicy.nextCount(2, false, 1000, 602000, StartupPolicy.Exit.CRASH))
    }

    @Test
    open fun NewBootResetsMonotonicHistory() {
        assertEquals(
            0,
            StartupPolicy.nextCount(2, false, 1000000, 2000, StartupPolicy.Exit.UNKNOWN),
        )
    }

    @Test
    open fun unknownExitDoesNotCreateFalseCrashLoop() {
        assertEquals(0, StartupPolicy.nextCount(2, false, 1000, 2000, StartupPolicy.Exit.UNKNOWN))
        assertEquals(
            3,
            StartupPolicy.nextCount(Int.MAX_VALUE, false, 1000, 2000, StartupPolicy.Exit.CRASH),
        )
    }

    @Test
    open fun moduleOrHostVersionChangeResetsCrashBlock() {
        assertTrue(StartupPolicy.shouldResetBlockForVersion(73, 74, 37L, 37L))
        assertTrue(StartupPolicy.shouldResetBlockForVersion(0, 74, 0L, 37L))
        assertTrue(StartupPolicy.shouldResetBlockForVersion(74, 74, 37L, 38L))
        assertFalse(StartupPolicy.shouldResetBlockForVersion(74, 74, 37L, 37L))
        assertFalse(StartupPolicy.shouldResetBlockForVersion(74, 74, 0L, 37L))
    }

    @Test
    open fun backgroundAnrIsExcludedFromCrashCount() {
        // 純正 BatteryManagerReceiver のような bg anr (importance=125/230) はクラッシュ扱いしない。
        assertEquals(
            StartupPolicy.Exit.INTENTIONAL,
            StartupPolicy.classifyExit(
                reason = StartupPolicy.REASON_ANR,
                importance = 125,
                description = "bg anr: Broadcast of Intent { act=com.samsung.battery.ACTION_BATTERY_INFO_CHANGED }",
            ),
        )
        assertEquals(
            StartupPolicy.Exit.INTENTIONAL,
            StartupPolicy.classifyExit(
                reason = StartupPolicy.REASON_ANR,
                importance = 230,
                description = "Broadcast timeout",
            ),
        )
        // フォアグラウンド・可視プロセスの ANR と Java/Native クラッシュは引き続き CRASH 扱い。
        assertEquals(
            StartupPolicy.Exit.CRASH,
            StartupPolicy.classifyExit(
                reason = StartupPolicy.REASON_ANR,
                importance = 100,
                description = "Input dispatching timed out",
            ),
        )
        assertEquals(
            StartupPolicy.Exit.CRASH,
            StartupPolicy.classifyExit(
                reason = StartupPolicy.REASON_CRASH,
                importance = 300,
                description = "NullPointerException",
            ),
        )
        assertEquals(
            StartupPolicy.Exit.CRASH,
            StartupPolicy.classifyExit(
                reason = StartupPolicy.REASON_CRASH_NATIVE,
                importance = 300,
                description = "SIGSEGV",
            ),
        )
    }

    @Test
    open fun resetEpochUnblocksCrashGuardWhenUpdated() {
        assertFalse(StartupPolicy.shouldResetBlockForEpoch(savedResetEpoch = 0L, currentResetEpoch = 0L))
        assertFalse(StartupPolicy.shouldResetBlockForEpoch(savedResetEpoch = 100L, currentResetEpoch = 100L))
        assertTrue(StartupPolicy.shouldResetBlockForEpoch(savedResetEpoch = 0L, currentResetEpoch = 100L))
        assertTrue(StartupPolicy.shouldResetBlockForEpoch(savedResetEpoch = 100L, currentResetEpoch = 200L))
    }

    @Test
    open fun platformSupportDoesNotDependOnManufacturer() {
        assertFalse(StartupPolicy.supportsPlatform(34))
        assertTrue(StartupPolicy.supportsPlatform(35))
        assertTrue(StartupPolicy.supportsPlatform(37))
    }
}
