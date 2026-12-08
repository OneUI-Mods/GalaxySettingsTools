package net.ryuya_dev.galaxysettingstools

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Process
import android.os.SystemClock
import android.util.AtomicFile
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.util.Properties
import kotlin.jvm.JvmStatic
import kotlin.jvm.Synchronized
import kotlin.math.max

/* Host-private persistent startup protection; never touches system partitions. */
class CrashGuard private constructor(context: Context, fileName: String) {
    private val file: AtomicFile
    private val state: Properties = Properties()

    init {
        file = AtomicFile(File(context.getFilesDir(), fileName))
    }

    fun blocked(): Boolean {
        return state.getProperty("blocked", "false").toBoolean()
    }

    @Synchronized
    fun healthy() {
        if (blocked()) return
        state.setProperty("healthy", "true")
        state.setProperty("attempts", "0")
        try {
            save()
        } catch (e: Exception) {
            HookEntry.log("GUARD_HEALTH_WRITE_ERROR " + e.javaClass.getSimpleName())
        }
    }

    @Synchronized
    @Throws(IOException::class)
    private fun save() {
        var out: FileOutputStream? = null
        try {
            out = file.startWrite()
            state.store(out, "Galaxy Settings Tools startup protection")
            file.finishWrite(out)
        } catch (e: IOException) {
            if (out != null) file.failWrite(out)
            throw e
        }
    }

    companion object {
        const val FILE: String = "net.ryuya_dev.galaxysettingstools.guard"
        @JvmStatic
        @Throws(Exception::class)
        fun enter(context: Context, resetEpoch: Long = 0L): CrashGuard =
            enter(context, context.packageName, FILE, resetEpoch)

        internal fun resume(context: Context): CrashGuard = CrashGuard(context, FILE).also { guard ->
            try {
                guard.file.openRead().use(guard.state::load)
            } catch (_: FileNotFoundException) {
                // ホットリロード時にガードファイルが未作成・削除済みでも安全に継続する。
            }
        }

        private fun enter(
            context: Context,
            processName: String,
            fileName: String,
            resetEpoch: Long,
        ): CrashGuard {
            val guard = CrashGuard(context, fileName)
            try {
                guard.file.openRead().use { `in` ->
                    guard.state.load(`in`)
                }
            } catch (ignored: FileNotFoundException) {}
            val now = System.currentTimeMillis()
            val elapsed = SystemClock.elapsedRealtime()
            val savedModuleVersion = guard.state.getProperty("moduleVersion", "0").toIntOrNull() ?: 0
            val savedHostVersion = guard.state.getProperty("hostVersion", "0").toLongOrNull() ?: 0L
            val savedResetEpoch = guard.state.getProperty("resetEpoch", "0").toLongOrNull() ?: 0L
            val currentHostVersion = runCatching {
                context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode
            }.getOrDefault(0L)
            val versionChanged = StartupPolicy.shouldResetBlockForVersion(
                savedModuleVersion = savedModuleVersion,
                currentModuleVersion = BuildConfig.VERSION_CODE,
                savedHostVersion = savedHostVersion,
                currentHostVersion = currentHostVersion,
            )
            val epochReset = StartupPolicy.shouldResetBlockForEpoch(
                savedResetEpoch = savedResetEpoch,
                currentResetEpoch = resetEpoch,
            )
            if (versionChanged || epochReset) {
                val wasBlocked = guard.state.getProperty("blocked", "false").toBoolean()
                guard.state.setProperty("blocked", "false")
                guard.state.remove("blockedSince")
                guard.state.remove("blockedReason")
                guard.state.setProperty("attempts", "0")
                guard.state.setProperty("healthy", "true")
                if (wasBlocked) {
                    HookEntry.log(
                        if (epochReset) {
                            "GUARD_RESET_BY_USER process=$processName epoch=$savedResetEpoch->$resetEpoch"
                        } else {
                            "GUARD_RESET_ON_VERSION_CHANGE process=$processName " +
                                "module=$savedModuleVersion->${BuildConfig.VERSION_CODE} " +
                                "host=$savedHostVersion->$currentHostVersion"
                        },
                    )
                }
            }
            var count = guard.state.getProperty("attempts", "0").toInt()
            if ("2" != guard.state.getProperty("schema")) count = max(0, count - 1)
            val previous = guard.state.getProperty("started", "0").toLong()
            val previousPid = guard.state.getProperty("pid", "0").toInt()
            val healthy = guard.state.getProperty("healthy", "true").toBoolean()
            if (!guard.state.getProperty("blocked", "false").toBoolean()) {
                var lastExit = StartupPolicy.Exit.UNKNOWN
                // Android が提供する終了理由を確認し、意図的な再起動はクラッシュ回数へ加算しない。
                try {
                    val am = context.getSystemService<ActivityManager?>(ActivityManager::class.java)
                    for (exit in
                        am?.getHistoricalProcessExitReasons(
                                context.getPackageName(),
                                if (previousPid > 0) previousPid else 0,
                                8,
                            )
                            .orEmpty()) {
                        if (
                            (processName != exit.getProcessName()) ||
                                (previousPid > 0 && exit.getPid() != previousPid) ||
                                exit.getTimestamp() < previous
                        )
                            continue
                        lastExit =
                            StartupPolicy.classifyExit(
                                reason = exit.getReason(),
                                importance = exit.getImportance(),
                                description = exit.getDescription(),
                            )
                        break
                    }
                } catch (ignored: RuntimeException) {
                    /* 終了履歴取得失敗時は既定フォールバックを維持 */
                }
                count =
                    StartupPolicy.nextCount(
                        count,
                        healthy,
                        guard.state.getProperty("elapsed", "0").toLong(),
                        elapsed,
                        lastExit,
                    )
                guard.state.setProperty("blocked", (count >= 3).toString())
                if (count >= 3) {
                    guard.state.setProperty("blockedSince", now.toString())
                    guard.state.setProperty("blockedReason", lastExit.name)
                }
                guard.state.setProperty("lastExit", lastExit.name)
            }
            guard.state.setProperty("schema", "2")
            guard.state.setProperty("moduleVersion", BuildConfig.VERSION_CODE.toString())
            if (currentHostVersion > 0L) {
                guard.state.setProperty("hostVersion", currentHostVersion.toString())
            }
            if (resetEpoch > 0L) {
                guard.state.setProperty("resetEpoch", resetEpoch.toString())
            }
            guard.state.setProperty("attempts", count.toString())
            guard.state.setProperty("started", now.toString())
            guard.state.setProperty("elapsed", elapsed.toString())
            guard.state.setProperty("pid", Process.myPid().toString())
            guard.state.setProperty("healthy", "false")
            guard.save()
            return guard
        }
    }
}
