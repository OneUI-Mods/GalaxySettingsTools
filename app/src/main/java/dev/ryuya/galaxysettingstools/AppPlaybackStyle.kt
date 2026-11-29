package dev.ryuya.galaxysettingstools

import android.app.Activity
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ProgressBar

/** Resolve the same palette and search glyph used by this Settings host. */
internal class AppPlaybackStyle(private val activity: Activity) {
    private val dark = activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
        Configuration.UI_MODE_NIGHT_YES

    val background = color("sec_widget_round_and_bgcolor", if (dark) Color.BLACK else 0xfff3f3f5.toInt())
    val card = color(if (dark) "sesl_background_color_dark" else "sesl_background_color_light",
        if (dark) 0xff17171a.toInt() else Color.WHITE)
    val divider = color("sec_widget_list_divider_color", if (dark) 0xff3a3a3d.toInt() else 0xffe4e4e7.toInt())
    val secondary = color(if (dark) "sesl_search_view_background_icon_color_dark"
        else "sesl_search_view_background_icon_color_light", if (dark) 0xffbdbdc3.toInt() else 0xff525259.toInt())

    fun loadingView(parent: ViewGroup): View {
        val id = activity.resources.getIdentifier("loading_container", "layout", activity.packageName)
        if (id != 0) return activity.layoutInflater.inflate(id, parent, false)
        return FrameLayout(activity).apply {
            addView(
                ProgressBar(activity, null, android.R.attr.progressBarStyleLarge),
                FrameLayout.LayoutParams(-2, -2, Gravity.CENTER),
            )
        }
    }

    fun row(first: Boolean, last: Boolean) = GradientDrawable().apply {
        setColor(card)
        val top = if (first) dp(24).toFloat() else 0f
        val bottom = if (last) dp(24).toFloat() else 0f
        cornerRadii = floatArrayOf(top, top, top, top, bottom, bottom, bottom, bottom)
    }

    fun dp(value: Int) = (value * activity.resources.displayMetrics.density + 0.5f).toInt()

    private fun color(name: String, fallback: Int): Int {
        val id = activity.resources.getIdentifier(name, "color", activity.packageName)
        return if (id == 0) fallback else activity.getColor(id)
    }
}
