package com.samsung.android.settings.display.controller

import android.app.UiModeManager

/** 実機のコントローラーとコールバックの宣言だけを再現する。 */
internal class SecDarkModePreferenceController {
    fun getSelectedValue(): String = "0"
    fun isDarkModeScheduled(): Boolean = false
}

internal class `SecDarkModePreferenceController$1` : Runnable {
    @JvmField val `val$uiModeManager`: UiModeManager? = null
    @JvmField val `val$value`: Int = 0

    override fun run() = Unit
}
