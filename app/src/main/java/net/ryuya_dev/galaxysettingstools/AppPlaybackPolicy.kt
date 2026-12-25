package net.ryuya_dev.galaxysettingstools

/**
 * アプリごとの音声再生モード判定・プリロード統合・一括有効化対象の純粋ロジック。
 */
internal object AppPlaybackPolicy {
    /** `AppOpsManager.MODE_ALLOWED` の定数値。 */
    const val MODE_ALLOWED: Int = 0

    /** 取得または変更に失敗したことを表すセンチネル値。 */
    const val MODE_UNAVAILABLE: Int = -1

    data class Key(val packageName: String, val uid: Int)

    data class BulkEnableResult(
        val enabledCount: Int,
        val failedCount: Int,
        val alreadyAllowedCount: Int,
    )

    /** 音声再生が許可（スイッチ ON）とみなされるモードかを返す。 */
    fun isAllowed(mode: Int?): Boolean = mode == MODE_ALLOWED

    /** 一括有効化で `MODE_ALLOWED` への変更対象とすべきモードかを返す。 */
    fun needsEnable(mode: Int?): Boolean =
        mode != null && mode != MODE_ALLOWED && mode != MODE_UNAVAILABLE

    /**
     * `getPackagesForOps` で取得した明示設定マップと表示対象アプリ一覧を統合する。
     * `android:play_audio` の既定値は許可のため、明示設定に無いアプリは `MODE_ALLOWED` とする。
     */
    fun mergePreload(entries: Collection<Key>, overrides: Map<Key, Int>): Map<Key, Int> {
        val result = LinkedHashMap<Key, Int>(entries.size + overrides.size)
        for (entry in entries) {
            result[entry] = overrides[entry] ?: MODE_ALLOWED
        }
        for ((key, mode) in overrides) {
            result.putIfAbsent(key, mode)
        }
        return result
    }

    /** 確認時点で判明した変更対象だけを、プロファイル別に重複を除いて固定する。 */
    fun enableTargets(entries: Iterable<Key>, modes: Map<Key, Int>, writing: Map<Key, Int> = emptyMap()): Set<Key> =
        entries.filterTo(linkedSetOf()) { it !in writing && needsEnable(modes[it]) }

    fun countMuted(entries: Collection<Key>, modes: Map<Key, Int>): Int = enableTargets(entries, modes).size

    /** 確認後に状態が変わっても、対象は増やさず許可済みと取得失敗を除いて実行する。 */
    inline fun enableConfirmed(
        targets: Set<Key>,
        updated: MutableMap<Key, Int>,
        read: (Key) -> Int,
        enable: (Key) -> Int,
    ): BulkEnableResult {
        var enabled = 0
        var failed = 0
        var alreadyAllowed = 0
        for (key in targets) {
            val current = read(key)
            val actual = if (needsEnable(current)) enable(key) else current
            updated[key] = actual
            when {
                isAllowed(current) -> alreadyAllowed++
                isAllowed(actual) -> enabled++
                else -> failed++
            }
        }
        return BulkEnableResult(enabled, failed, alreadyAllowed)
    }

    /** 書き込み完了までは再バインドや再読込があっても要求値を優先する。 */
    fun displayedMode(key: Key, modes: Map<Key, Int>, writing: Map<Key, Int>): Int? =
        writing[key] ?: modes[key]
}
