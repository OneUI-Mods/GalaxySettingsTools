package dev.ryuya.galaxysettingstools

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NavigationOverlayAssetsTest {
    private val framework = "/system/framework/framework-res.apk"
    private val buttons = "/product/overlay/NavigationBarMode3Button/NavigationBarMode3ButtonOverlay.apk"
    private val gestures = "/product/overlay/NavigationBarModeGestural/NavigationBarModeGesturalOverlay.apk"
    private val theme = "/data/resource-cache/system-color-theme"

    @Test
    fun recognizesBothDirections() {
        val before = listOf(framework, gestures, theme)
        val after = listOf(framework, buttons, theme)
        assertTrue(NavigationOverlayAssets.changedOnlyNavigation(before, after))
        assertTrue(NavigationOverlayAssets.changedOnlyNavigation(after, before))
    }

    @Test
    fun keepsStockBehaviorWhenAnotherResourceChanges() {
        val before = listOf(framework, gestures, theme)
        assertFalse(NavigationOverlayAssets.changedOnlyNavigation(before, listOf(framework, buttons)))
        assertFalse(NavigationOverlayAssets.changedOnlyNavigation(before, listOf(framework, buttons, gestures, theme)))
        assertFalse(NavigationOverlayAssets.changedOnlyNavigation(before, listOf(framework, gestures, theme)))
    }
}
