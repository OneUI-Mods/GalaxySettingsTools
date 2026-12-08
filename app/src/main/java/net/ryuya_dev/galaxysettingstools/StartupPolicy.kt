package net.ryuya_dev.galaxysettingstools

import kotlin.jvm.JvmStatic
import kotlin.math.max
import kotlin.math.min

/* Monotonic-time startup policy, independent of host APIs. */
object StartupPolicy {
    /** `ApplicationExitInfo.REASON_CRASH` の定数値。 */
    const val REASON_CRASH: Int = 4

    /** `ApplicationExitInfo.REASON_CRASH_NATIVE` の定数値。 */
    const val REASON_CRASH_NATIVE: Int = 5

    /** `ApplicationExitInfo.REASON_ANR` の定数値。 */
    const val REASON_ANR: Int = 6

    /** `ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE` の定数値。 */
    const val IMPORTANCE_VISIBLE: Int = 200

    @JvmStatic
    fun nextCount(
        previousCount: Int,
        healthy: Boolean,
        previousElapsed: Long,
        elapsed: Long,
        exit: StartupPolicy.Exit?,
    ): Int {
        val count = max(0, min(3, previousCount))
        if (
            healthy ||
                previousElapsed <= 0 ||
                elapsed < previousElapsed ||
                elapsed - previousElapsed > 600000 ||
                exit != StartupPolicy.Exit.CRASH
        )
            return 0
        return min(3, count + 1)
    }

    /**
     * プロセス終了理由をクラッシュ保護の判定区分へ分類する。
     *
     * バックグラウンドブロードキャスト受信中などの非可視 ANR（例: 純正 `BatteryManagerReceiver` の
     * `bg anr`）はモジュール起因の起動クラッシュループと誤認しないよう対象外とする。
     */
    @JvmStatic
    fun classifyExit(reason: Int, importance: Int, description: String?): Exit {
        if (reason == REASON_CRASH || reason == REASON_CRASH_NATIVE) return Exit.CRASH
        if (reason == REASON_ANR) {
            val isBackgroundAnr =
                importance > IMPORTANCE_VISIBLE ||
                    description?.trimStart()?.startsWith("bg anr", ignoreCase = true) == true
            return if (isBackgroundAnr) Exit.INTENTIONAL else Exit.CRASH
        }
        return Exit.INTENTIONAL
    }

    /** モジュールまたはホスト APK のバージョンが変わった場合、過去のクラッシュ保護ブロックを解除すべきか判定する。 */
    @JvmStatic
    fun shouldResetBlockForVersion(
        savedModuleVersion: Int,
        currentModuleVersion: Int,
        savedHostVersion: Long,
        currentHostVersion: Long,
    ): Boolean {
        if (savedModuleVersion != currentModuleVersion) return true
        return savedHostVersion > 0L && currentHostVersion > 0L && savedHostVersion != currentHostVersion
    }

    /** GUI から発行されたリセットエポックが更新された場合、クラッシュ保護ブロックを解除すべきか判定する。 */
    @JvmStatic
    fun shouldResetBlockForEpoch(savedResetEpoch: Long, currentResetEpoch: Long): Boolean =
        currentResetEpoch > 0L && currentResetEpoch != savedResetEpoch

    /** メーカー名に依存せず対応 SDK レベルでプラットフォーム対応を判定する。 */
    @JvmStatic
    fun supportsPlatform(sdk: Int): Boolean = sdk >= 35

    enum class Exit {
        CRASH,
        INTENTIONAL,
        UNKNOWN,
    }
}
