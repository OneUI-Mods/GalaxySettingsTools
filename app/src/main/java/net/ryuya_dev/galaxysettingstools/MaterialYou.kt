package net.ryuya_dev.galaxysettingstools

import android.content.Context
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.color.DynamicColors
import com.google.android.material.materialswitch.MaterialSwitch

internal fun isMaterialYouSupported() = DynamicColors.isDynamicColorAvailable()

internal fun isMaterialYouEnabled(context: Context) =
    context.getSharedPreferences("app_ui", Context.MODE_PRIVATE).getBoolean("dynamic", true)

internal fun setMaterialYouEnabled(context: Context, enabled: Boolean) {
    context.getSharedPreferences("app_ui", Context.MODE_PRIVATE).edit().putBoolean("dynamic", enabled).apply()
}

internal fun AppCompatActivity.bindMaterialYou(root: View) {
    val supported = isMaterialYouSupported()
    root.requireViewById<TextView>(R.id.material_you_description).setText(
        if (supported) R.string.material_you_summary else R.string.material_you_unavailable
    )
    root.requireViewById<MaterialSwitch>(R.id.dynamic_ui).apply {
        isEnabled = supported
        isChecked = supported && isMaterialYouEnabled(context)
        setOnCheckedChangeListener { _, enabled ->
            setMaterialYouEnabled(context, enabled)
            recreate()
        }
    }
}
