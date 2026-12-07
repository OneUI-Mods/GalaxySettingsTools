package net.ryuya_dev.galaxysettingstools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 実行中のサービス画面のスクロール不具合動的判定ポリシーを検証する単体テスト。 */
class RunningServicesScrollPolicyTest {
    @Test
    fun leavesHealthyOneUi8Untouched() {
        // One UI 8 相当: ナビバー分の余白がすでに親コンテナ側にあり、AppBar 折りたたみ後は画面内に収まる
        val decision = RunningServicesScrollPolicy.evaluate(
            RunningServicesScrollPolicy.LayoutMetrics(
                windowHeight = 3120,
                systemBottomInset = 120,
                listBottomInWindow = 3900, // 拡張 AppBar 900px 分だけ下にシフト
                currentPaddingBottom = 0,
                appBarRemainingCollapse = 900,
                listScrolledDown = false,
                canScrollDown = true,
                alreadyDetectedAppBarBug = false,
                extraBottomPx = 72,
            ),
        )
        assertFalse(decision.needsDisableExtendedAppBar)
        assertFalse(decision.needsPaddingFix)
        assertEquals(0, decision.desiredPaddingBottom)
    }

    @Test
    fun fixesEdgeToEdgeBottomClipWithoutDisablingWorkingAppBar() {
        // Edge-to-Edge 下部パディング欠落のみ（AppBar 折りたたみ後もナビバー 120px に隠れる）
        val decision = RunningServicesScrollPolicy.evaluate(
            RunningServicesScrollPolicy.LayoutMetrics(
                windowHeight = 3120,
                systemBottomInset = 120,
                listBottomInWindow = 4020, // 折りたたみ後 3120 > 可視下端 3000
                currentPaddingBottom = 0,
                appBarRemainingCollapse = 900,
                listScrolledDown = false,
                canScrollDown = true,
                alreadyDetectedAppBarBug = false,
                extraBottomPx = 72,
            ),
        )
        assertFalse(decision.needsDisableExtendedAppBar)
        assertTrue(decision.needsPaddingFix)
        assertEquals(192, decision.desiredPaddingBottom)
    }

    @Test
    fun disablesExtendedAppBarWhenNestedCollapseFailsDuringScroll() {
        // ListView が下へスクロールしたのに AppBar が折りたたまれていない（連動不具合を動的検知）
        val decision = RunningServicesScrollPolicy.evaluate(
            RunningServicesScrollPolicy.LayoutMetrics(
                windowHeight = 3120,
                systemBottomInset = 120,
                listBottomInWindow = 4020,
                currentPaddingBottom = 0,
                appBarRemainingCollapse = 900,
                listScrolledDown = true,
                canScrollDown = true,
                alreadyDetectedAppBarBug = false,
                extraBottomPx = 72,
            ),
        )
        assertTrue(decision.needsDisableExtendedAppBar)
        assertTrue(decision.needsPaddingFix)
        assertEquals(1092, decision.desiredPaddingBottom)
    }

    @Test
    fun disablesExtendedAppBarWhenShortListOverhangsViewport() {
        // これ以上スクロールできないのに ListView 下端が画面外へはみ出している場合も動的検知
        val decision = RunningServicesScrollPolicy.evaluate(
            RunningServicesScrollPolicy.LayoutMetrics(
                windowHeight = 3120,
                systemBottomInset = 120,
                listBottomInWindow = 3600,
                currentPaddingBottom = 0,
                appBarRemainingCollapse = 480,
                listScrolledDown = false,
                canScrollDown = false,
                alreadyDetectedAppBarBug = false,
                extraBottomPx = 72,
            ),
        )
        assertTrue(decision.needsDisableExtendedAppBar)
        assertTrue(decision.needsPaddingFix)
        assertEquals(672, decision.desiredPaddingBottom)
    }

    @Test
    fun redirectsDirectRunningServicesLaunchOnlyForSelfCallerWithDevEnabled() {
        assertTrue(
            RunningServicesHooks.shouldRedirectToRunningServices(
                hasExtra = true,
                hasSavedState = false,
                callerPackage = BuildConfig.APPLICATION_ID,
                developerOptionsEnabled = true,
            ),
        )
        assertFalse(
            RunningServicesHooks.shouldRedirectToRunningServices(
                hasExtra = false,
                hasSavedState = false,
                callerPackage = BuildConfig.APPLICATION_ID,
                developerOptionsEnabled = true,
            ),
        )
        assertFalse(
            RunningServicesHooks.shouldRedirectToRunningServices(
                hasExtra = true,
                hasSavedState = true,
                callerPackage = BuildConfig.APPLICATION_ID,
                developerOptionsEnabled = true,
            ),
        )
        assertFalse(
            RunningServicesHooks.shouldRedirectToRunningServices(
                hasExtra = true,
                hasSavedState = false,
                callerPackage = "com.example.other",
                developerOptionsEnabled = true,
            ),
        )
        assertFalse(
            RunningServicesHooks.shouldRedirectToRunningServices(
                hasExtra = true,
                hasSavedState = false,
                callerPackage = BuildConfig.APPLICATION_ID,
                developerOptionsEnabled = false,
            ),
        )
    }
}
