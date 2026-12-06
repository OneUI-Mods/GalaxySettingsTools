package net.ryuya_dev.galaxysettingstools

/**
 * 実行中のサービス画面（ListView）で「最下部までスクロールしきれない不具合」が
 * 現在の端末・One UI 実装で実際に発生しているかを、OS バージョン固定ではなく
 * ビュー配置の実測ジオメトリから動的に判定するポリシー。
 */
internal object RunningServicesScrollPolicy {

    /** レイアウト実測値のスナップショット（すべてウィンドウ座標・px 単位）。 */
    internal data class LayoutMetrics(
        val windowHeight: Int,
        val systemBottomInset: Int,
        val listBottomInWindow: Int,
        val currentPaddingBottom: Int,
        val appBarRemainingCollapse: Int,
        val listScrolledDown: Boolean,
        val canScrollDown: Boolean,
        val alreadyDetectedAppBarBug: Boolean,
        val extraBottomPx: Int,
    )

    /** 動的判定の結果。不具合が検知されない環境（正常な One UI 8 等）では無介入になる。 */
    internal data class Decision(
        val needsDisableExtendedAppBar: Boolean,
        val needsPaddingFix: Boolean,
        val desiredPaddingBottom: Int,
    )

    /**
     * 1. AppBar が完全に折りたたまれたと仮定しても末尾行がシステムバー領域に隠れる場合
     *    （Edge-to-Edge 下部インセット未適用）は下部パディング補正を有効化する。
     * 2. ListView がすでに下へスクロールしているのに拡張 AppBar が折りたたまれていない場合、
     *    またはこれ以上スクロールできないのに ListView 下端が画面外へはみ出している場合は、
     *    ListView と拡張 AppBar の連動不具合と判定して拡張 AppBar 無効化＋はみ出し補正を行う。
     */
    internal fun evaluate(m: LayoutMetrics): Decision {
        if (m.windowHeight <= 0 || m.listBottomInWindow <= 0) {
            return Decision(
                needsDisableExtendedAppBar = false,
                needsPaddingFix = false,
                desiredPaddingBottom = m.currentPaddingBottom,
            )
        }

        val visibleBottomLimit = (m.windowHeight - m.systemBottomInset.coerceAtLeast(0)).coerceAtLeast(0)
        val remainingCollapse = m.appBarRemainingCollapse.coerceAtLeast(0)
        val overhang = (m.listBottomInWindow - m.windowHeight).coerceAtLeast(0)

        // 理論上 AppBar を最大まで折りたたんだ後の ListView 下端位置
        val postCollapseListBottom = (m.listBottomInWindow - remainingCollapse).coerceAtLeast(0)
        val clippedAfterCollapse =
            (postCollapseListBottom - m.currentPaddingBottom) - visibleBottomLimit

        val nestedCollapseBroken = m.alreadyDetectedAppBarBug ||
            (m.listScrolledDown && remainingCollapse > 0) ||
            (!m.canScrollDown && overhang > 0)

        val edgeInsetMissing = clippedAfterCollapse > 0

        if (!nestedCollapseBroken && !edgeInsetMissing) {
            return Decision(
                needsDisableExtendedAppBar = false,
                needsPaddingFix = false,
                desiredPaddingBottom = m.currentPaddingBottom,
            )
        }

        // 不具合を検知した場合のみ、現在の下端はみ出し＋ナビバー領域＋余裕分を確保する。
        val requiredClearance = if (nestedCollapseBroken) {
            (m.listBottomInWindow - visibleBottomLimit).coerceAtLeast(0)
        } else {
            (postCollapseListBottom - visibleBottomLimit).coerceAtLeast(0)
        }
        val desiredPadding = (requiredClearance + m.extraBottomPx.coerceAtLeast(0))
            .coerceAtLeast(m.currentPaddingBottom)

        return Decision(
            needsDisableExtendedAppBar = nestedCollapseBroken,
            needsPaddingFix = true,
            desiredPaddingBottom = desiredPadding,
        )
    }
}
