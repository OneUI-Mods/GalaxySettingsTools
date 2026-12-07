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

    /** 指定アプリ一覧のうち、現在許可されていない（ミュート中など）アプリの件数を数える。 */
    fun countMuted(entries: Collection<Key>, modes: Map<Key, Int>): Int {
        var muted = 0
        val seen = HashSet<Key>(entries.size)
        for (key in entries) {
            if (!seen.add(key)) continue
            if (needsEnable(modes[key])) muted++
        }
        return muted
    }
}
