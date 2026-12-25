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
    internal val resetEpoch: Long get() = state.resetEpoch

    @Synchronized
    fun healthy() {
        if (isBlocked || state.strikes == 0 || read(file) != state) return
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
            val guard = recordAttempt(file, previous, decision)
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

        // 稼働中の世代だけが再接続する。旧版で許可された3回目も正常確認できるようにする。
        internal fun resume(file: File): CrashGuard = CrashGuard(file, read(file), isBlocked = false)

        private fun read(file: File): CrashGuardState {
            // キットは警告コールバックの例外を吸収するため、読取失敗は戻り値の取得後に伝える。
            var failure: IOException? = null
            val saved = CrashGuardStorage.read(file, onWarn = { message, error -> failure = IOException(message, error) })
            failure?.let { throw it }
            return saved
        }

        internal fun enterForTest(
            file: File,
            moduleVersion: Int,
            hostSignature: String,
            resetEpoch: Long,
            nowMs: Long,
            lastExit: StartupPolicy.Exit,
        ): CrashGuard {
            val previous = read(file)
            val decision = evaluateAttempt(previous, moduleVersion, hostSignature, resetEpoch, nowMs, lastExit)
            return recordAttempt(file, previous, decision)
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
            val decision = CrashGuardPolicy.evaluateBegin(current, moduleVersion, hostSignature, effectiveEpoch, nowMs)
            // 回数の上限判定はキットに任せ、許可した試行は3回目も正常確認待ちとして保存する。
            // 旧形式の disabled=true は確定済みの停止と区別できないため、従来どおり停止を維持する。
            return if (decision.first && decision.second.disabled) {
                true to decision.second.copy(disabled = false)
            } else decision
        }

        private fun recordAttempt(file: File, previous: CrashGuardState, decision: Pair<Boolean, CrashGuardState>): CrashGuard {
            val (allowed, next) = decision
            if ((allowed || !previous.disabled) && !CrashGuardStorage.write(file, next)) {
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

/** 直列ワーカー上で、停止中の同一試行への二重解除を防ぐ。失敗時は同じ通知で再試行できる。 */
internal class GuardReset(private val blockedEpoch: Long) {
    private var processing: Long? = null
    private var applied: Long? = null

    fun <T : Any> applyOnce(epoch: Long, action: () -> T?): T? {
        if (processing != null || applied != null || !StartupPolicy.shouldResetBlockForEpoch(blockedEpoch, epoch)) {
            return null
        }
        processing = epoch
        return try {
            action()?.also { applied = epoch }
        } finally {
            processing = null
        }
    }
}
