package net.ryuya_dev.galaxysettingstools

import dev.ryuya.xposedkit.CrashGuardState
import dev.ryuya.xposedkit.CrashGuardStorage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CrashGuardTest {
    @get:Rule val folder = TemporaryFolder()

    private val file get() = File(folder.root, CrashGuard.FILE)
    private val healthyState = CrashGuardState(moduleVersion = 7, scopeSignature = "host-1", resetEpoch = 10L)

    private fun enter(
        nowMs: Long,
        lastExit: StartupPolicy.Exit = StartupPolicy.Exit.CRASH,
        moduleVersion: Int = healthyState.moduleVersion,
        hostSignature: String = healthyState.scopeSignature,
        resetEpoch: Long = healthyState.resetEpoch,
    ): CrashGuard = CrashGuard.enterForTest(file, moduleVersion, hostSignature, resetEpoch, nowMs, lastExit)

    private fun thirdAttempt(): CrashGuard {
        assertFalse(enter(1_000L, StartupPolicy.Exit.UNKNOWN).blocked())
        assertFalse(enter(2_000L).blocked())
        return enter(3_000L).also { assertFalse(it.blocked()) }
    }

    @Test
    fun threeUnconfirmedAttemptsBlockFromTheFourthStart() {
        thirdAttempt()
        val pending = CrashGuardStorage.read(file)
        assertEquals(3, pending.strikes)
        assertFalse(pending.disabled)

        val fourth = enter(4_000L)
        assertTrue(fourth.blocked())
        fourth.healthy()
        assertTrue(enter(5_000L, StartupPolicy.Exit.INTENTIONAL).blocked())
        assertEquals(pending.copy(disabled = true), CrashGuardStorage.read(file))
    }

    @Test
    fun thirdAttemptExcludesIntentionalExitAndBackgroundAnrBeforeBlocking() {
        for (exit in listOf(
            StartupPolicy.Exit.INTENTIONAL,
            StartupPolicy.classifyExit(StartupPolicy.REASON_ANR, 230, null),
            StartupPolicy.classifyExit(StartupPolicy.REASON_ANR, 125, "bg anr: Broadcast"),
        )) {
            thirdAttempt()
            val next = enter(4_000L, exit)
            assertFalse(next.blocked())
            val saved = CrashGuardStorage.read(file)
            assertFalse(saved.disabled)
            assertEquals(1, saved.strikes)
            assertEquals(4_000L, saved.windowStartAtMs)
            next.healthy()
        }
    }

    @Test
    fun unknownExitConfirmsStopAndLateHealthCannotUndoIt() {
        val stale = thirdAttempt()
        assertTrue(enter(4_000L, StartupPolicy.Exit.UNKNOWN).blocked())
        stale.healthy()
        assertTrue(CrashGuardStorage.read(file).disabled)
        assertTrue(enter(5_000L, StartupPolicy.Exit.INTENTIONAL).blocked())
    }

    @Test
    fun legacyBlockSurvivesIntentionalExitUntilReset() {
        val legacy = healthyState.copy(strikes = 3, disabled = true, lastAttemptAtMs = 1_000L)
        assertTrue(CrashGuardStorage.write(file, legacy))
        assertTrue(enter(2_000L, StartupPolicy.Exit.INTENTIONAL).blocked())
        assertFalse(enter(3_000L, resetEpoch = 11L).blocked())
    }

    @Test
    fun intentionalRestartAndBackgroundAnrEachStartANewWindow() {
        val backgroundAnr = StartupPolicy.classifyExit(StartupPolicy.REASON_ANR, 125, "bg anr: Broadcast")
        enter(1_000L)
        enter(2_000L)
        assertFalse(enter(3_000L, StartupPolicy.Exit.INTENTIONAL).blocked())
        assertEquals(1, CrashGuardStorage.read(file).strikes)
        enter(4_000L)
        assertFalse(enter(5_000L, backgroundAnr).blocked())
        val current = CrashGuardStorage.read(file)
        assertEquals(1, current.strikes)
        assertEquals(5_000L, current.windowStartAtMs)
        assertFalse(current.disabled)
    }

    @Test
    fun healthyThirdAttemptClearsThePendingBlock() {
        thirdAttempt().healthy()
        assertEquals(healthyState, CrashGuardStorage.read(file))
        assertFalse(enter(4_000L).blocked())
        assertEquals(1, CrashGuardStorage.read(file).strikes)
    }

    @Test
    fun hotReloadDuringThirdAttemptCanStillConfirmHealth() {
        thirdAttempt()
        val pending = CrashGuardStorage.read(file)
        val resumed = CrashGuard.resume(file)
        assertFalse(resumed.blocked())
        assertEquals(pending, CrashGuardStorage.read(file))
        resumed.healthy()
        assertEquals(healthyState, CrashGuardStorage.read(file))
        assertFalse(enter(4_000L).blocked())
    }

    @Test
    fun moduleUpdateReleasesBlock() {
        thirdAttempt()
        assertTrue(enter(4_000L).blocked())
        assertFalse(enter(5_000L, moduleVersion = 8).blocked())
        val current = CrashGuardStorage.read(file)
        assertEquals(8, current.moduleVersion)
        assertEquals(1, current.strikes)
    }

    @Test
    fun hostUpdateReleasesBlock() {
        thirdAttempt()
        assertTrue(enter(4_000L).blocked())
        assertFalse(enter(5_000L, hostSignature = "host-2", resetEpoch = 0L).blocked())
        val current = CrashGuardStorage.read(file)
        assertEquals("host-2", current.scopeSignature)
        assertEquals(healthyState.resetEpoch, current.resetEpoch)
        assertEquals(1, current.strikes)
    }

    @Test
    fun onlyChangedPositiveEpochReleasesBlock() {
        thirdAttempt()
        assertTrue(enter(4_000L, resetEpoch = 0L).blocked())
        assertTrue(enter(5_000L, resetEpoch = 10L).blocked())
        assertFalse(enter(6_000L, resetEpoch = 11L).blocked())
        val current = CrashGuardStorage.read(file)
        assertEquals(11L, current.resetEpoch)
        assertEquals(1, current.strikes)
    }

    @Test
    fun observerRecheckAndDuplicateNotificationsRecordOnlyOneAttempt() {
        thirdAttempt()
        val blocked = enter(4_000L)
        val reset = GuardReset(blocked.resetEpoch)
        var calls = 0
        fun resetTo(epoch: Long) = reset.applyOnce(epoch) {
            calls++
            enter(5_000L, resetEpoch = epoch)
        }
        resetTo(0L)
        resetTo(blocked.resetEpoch)
        assertEquals(0, calls)
        assertFalse(resetTo(11L)!!.blocked())
        resetTo(11L)
        resetTo(12L)
        assertEquals(1, calls)
        assertEquals(1, CrashGuardStorage.read(file).strikes)
    }

    @Test
    fun failedResetCanRetryAndReentryIsIgnored() {
        val reset = GuardReset(10L)
        val failed = runCatching {
            reset.applyOnce<Boolean>(11L) {
                assertEquals(null, reset.applyOnce(11L) { true })
                throw java.io.IOException()
            }
        }
        assertTrue(failed.exceptionOrNull() is java.io.IOException)
        assertEquals(true, reset.applyOnce(11L) { true })
    }
}
