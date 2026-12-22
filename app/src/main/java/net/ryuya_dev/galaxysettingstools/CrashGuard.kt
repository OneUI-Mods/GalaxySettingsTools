package net.ryuya_dev.galaxysettingstools

import android.app.ActivityManager
import android.content.Context
import dev.ryuya.xposedkit.AppCrashGuard
import dev.ryuya.xposedkit.CrashGuardPolicy
import dev.ryuya.xposedkit.CrashGuardState
import dev.ryuya.xposedkit.CrashGuardStorage
import java.io.File
import java.io.IOException

private val CrashGuardState.hasPendingAttempt: Boolean
    get() = strikes > 0 && !disabled

private fun CrashGuardState.asHealthy(): CrashGuardState =
    CrashGuardPolicy.evaluateHealthy(moduleVersion, scopeSignature, resetEpoch)

/** ホストの起動試行を記録し、正常確認がないまま起動を繰り返した場合にフックを停止する。 */
class CrashGuard private constructor(
    private val file: File,
    private val state: CrashGuardState,
    private val isBlocked: Boolean,
) {
    fun blocked(): Boolean = isBlocked

    @Synchronized
    fun healthy() {
        if (isBlocked) return
        CrashGuardStorage.write(file, state.asHealthy(), onWarn = { _, error ->
            HookEntry.log("GUARD_HEALTH_WRITE_ERROR ${error?.javaClass?.simpleName}")
        })
    }

    companion object {
        const val FILE: String = "net.ryuya_dev.galaxysettingstools.guard"
        private val hostGuard = AppCrashGuard(FILE, "GalaxySettingsTools")

        @JvmStatic
        @Throws(Exception::class)
        fun enter(context: Context, resetEpoch: Long = 0L): CrashGuard {
            val file = File(context.filesDir, FILE)
            val previous = read(file)
            val hostSignature = hostGuard.hostSignature(context)
            val exit = if (previous.hasPendingAttempt) {
                lastExit(context, previous.lastAttemptAtMs)
            } else {
                StartupPolicy.Exit.UNKNOWN
            }
            val decision = evaluateAttempt(
                previous, BuildConfig.VERSION_CODE, hostSignature, resetEpoch, System.currentTimeMillis(), exit,
            )
            val guard = recordAttempt(file, decision)
            if (previous.disabled && !guard.blocked()) {
                val process = context.packageName
                HookEntry.log(
                    if (previous.resetEpoch != guard.state.resetEpoch) {
                        "GUARD_RESET_BY_USER process=$process epoch=${previous.resetEpoch}->${guard.state.resetEpoch}"
                    } else {
                        "GUARD_RESET_ON_VERSION_CHANGE process=$process " +
                            "module=${previous.moduleVersion}->${BuildConfig.VERSION_CODE} " +
                            "host=${previous.scopeSignature}->$hostSignature"
                    },
                )
            }
            return guard
        }

        internal fun resume(context: Context): CrashGuard = resume(File(context.filesDir, FILE))

        // 稼働中の世代を引き継ぐため、3回目の試行中でも次回用の停止フラグは適用しない。
        internal fun resume(file: File): CrashGuard = CrashGuard(file, read(file), isBlocked = false)

        private fun read(file: File): CrashGuardState =
            CrashGuardStorage.read(file, onWarn = { message, error -> throw IOException(message, error) })

        internal fun enterForTest(
            file: File,
            moduleVersion: Int,
            hostSignature: String,
            resetEpoch: Long,
            nowMs: Long,
            lastExit: StartupPolicy.Exit,
        ): CrashGuard {
            val decision = evaluateAttempt(read(file), moduleVersion, hostSignature, resetEpoch, nowMs, lastExit)
            return recordAttempt(file, decision)
        }

        internal fun evaluateAttempt(
            previous: CrashGuardState,
            moduleVersion: Int,
            hostSignature: String,
            resetEpoch: Long,
            nowMs: Long,
            lastExit: StartupPolicy.Exit,
        ): Pair<Boolean, CrashGuardState> {
            val current = if (previous.hasPendingAttempt && lastExit == StartupPolicy.Exit.INTENTIONAL) {
                previous.asHealthy()
            } else {
                previous
            }
            // プロバイダーに接続できない場合は、ホスト更新時も適用済みのリセット世代を保持する。
            val effectiveEpoch = if (resetEpoch > 0L) resetEpoch else previous.resetEpoch
            return CrashGuardPolicy.evaluateBegin(current, moduleVersion, hostSignature, effectiveEpoch, nowMs)
        }

        private fun recordAttempt(file: File, decision: Pair<Boolean, CrashGuardState>): CrashGuard {
            val (allowed, next) = decision
            if (allowed && !CrashGuardStorage.write(file, next)) {
                throw IOException("起動試行を保存できません: $file")
            }
            // 3回目は正常確認の機会を残し、未確認のまま次に起動したときだけ停止する。
            return CrashGuard(file, next, isBlocked = !allowed)
        }

        private fun lastExit(context: Context, lastAttemptAtMs: Long): StartupPolicy.Exit {
            val process = context.packageName
            return try {
                val manager = context.getSystemService(ActivityManager::class.java)
                val exit = manager?.getHistoricalProcessExitReasons(process, 0, 8)
                    ?.firstOrNull { it.processName == process && it.timestamp >= lastAttemptAtMs }
                    ?: return StartupPolicy.Exit.UNKNOWN
                StartupPolicy.classifyExit(exit.reason, exit.importance, exit.description)
            } catch (_: RuntimeException) {
                // 終了履歴が取得できない場合も未完了の試行は維持する。
                StartupPolicy.Exit.UNKNOWN
            }
        }
    }
}
