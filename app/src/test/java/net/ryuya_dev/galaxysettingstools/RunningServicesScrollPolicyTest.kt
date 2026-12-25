package net.ryuya_dev.galaxysettingstools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** 実行中のサービス画面のスクロール不具合動的判定ポリシーを検証する単体テスト。 */
class RunningServicesScrollPolicyTest {
    private interface OffsetListener {
        fun onOffsetChanged(appBar: Any, offset: Int)
    }

    @Test
    fun appBarProxyForwardsOffsetsAndCanBeRemovedByIdentity() {
        val listenerClass = OffsetListener::class.java
        val loader = requireNotNull(listenerClass.classLoader)
        val offsets = mutableListOf<Int>()
        val proxy = RunningServicesHooks.createAppBarOffsetProxy(loader, listenerClass) {
            offsets.add(it)
        } as OffsetListener
        val other = RunningServicesHooks.createAppBarOffsetProxy(loader, listenerClass) {} as OffsetListener

        assertTrue(proxy.equals(proxy))
        assertFalse(proxy.equals(other))
        assertFalse(proxy.equals(null))
        assertEquals(System.identityHashCode(proxy), proxy.hashCode())
        assertEquals("RunningServicesAppBarOffsetListener", proxy.toString())

        val listeners = ArrayList<OffsetListener>()
        listeners.add(other)
        listeners.add(proxy)
        proxy.onOffsetChanged(Any(), -48)
        proxy.onOffsetChanged(Any(), 0)
        assertTrue(listeners.remove(proxy))
        assertSame(other, listeners.single())
        assertEquals(listOf(-48, 0), offsets)
    }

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

    @Test
    fun restorationRevertsNestedClippingPaddingAndAppBarOnlyOnce() {
        class Screen(var bottom: Int, var clipped: Boolean, var expanded: Boolean)
        val list = Screen(24, true, false)
        val parent = Screen(0, false, false)
        val appBar = Screen(0, false, true)
        val changes = ScrollChanges()
        val bottom = list.bottom
        changes.remember(list) { it.bottom = bottom }
        for (view in listOf(list, parent)) {
            val clip = view.clipped
            changes.remember(view) { it.clipped = clip }
            view.clipped = false
        }
        changes.remember(appBar) { it.expanded = true }
        changes.remember(parent) { error("無効なビュー") }
        list.bottom = 240
        appBar.expanded = false
        changes.restore()
        assertEquals(24, list.bottom)
        assertTrue(list.clipped)
        assertFalse(parent.clipped)
        assertTrue(appBar.expanded)
        list.bottom = 48
        changes.restore()
        assertEquals(48, list.bottom)
    }

    private class Bar(var isExpanded: Boolean) {
        fun getTotalScrollRange() = 240
    }

    private class Host(val bar: Bar, var isExtendedAppBarDisabled: Boolean) {
        fun disableExtendedAppBar(value: Boolean) {
            isExtendedAppBarDisabled = value
            bar.isExpanded = !value
        }
    }

    @Test
    fun appBarRestoresBothExtensionAndExpansionIncludingInitiallyCollapsedState() {
        val disable = Host::class.java.getDeclaredMethod("disableExtendedAppBar", Boolean::class.javaPrimitiveType)
            .apply { isAccessible = true }
        val access = RunningServicesHooks.AppBarAccess(Bar::class.java, Host::class.java, disable)
        for (expanded in listOf(true, false)) {
            for (disabled in listOf(true, false)) {
                val bar = Bar(expanded)
                val host = Host(bar, disabled)
                val changes = ScrollChanges()
                assertEquals(240, access.totalRange(bar))
                access.collapse(changes, host, bar, 240)
                assertTrue(host.isExtendedAppBarDisabled)
                assertFalse(bar.isExpanded)
                changes.restore()
                assertEquals(disabled, host.isExtendedAppBarDisabled)
                assertEquals(expanded, bar.isExpanded)
            }
        }
    }
}
