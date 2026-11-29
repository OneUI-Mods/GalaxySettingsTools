package dev.ryuya.galaxysettingstools

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.WindowInsets
import android.widget.Button
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView

class MainActivity : Activity() {
    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = getString(R.string.app_name)
        val prefs = getSharedPreferences(ConfigProvider.PREFS, MODE_PRIVATE)
        val pad = (20 * resources.displayMetrics.density).toInt()
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setOnApplyWindowInsetsListener { view, insets ->
                val safe = insets.getInsets(WindowInsets.Type.systemBars())
                view.setPadding(pad + safe.left, pad + safe.top, pad + safe.right, pad + safe.bottom)
                insets
            }
        }
        status = TextView(this)
        body.addView(status)
        body.addView(TextView(this).apply { setText(R.string.module_note) })
        body.addView(Switch(this).apply {
            setText(R.string.scope_settings)
            isChecked = prefs.getBoolean(ConfigProvider.ANIMATION, true)
            minHeight = 3 * pad
            setOnCheckedChangeListener { _, on ->
                prefs.edit().putBoolean(ConfigProvider.ANIMATION, on).apply()
                contentResolver.notifyChange(ConfigProvider.URI, null)
            }
        })
        addLink(body, R.string.open_developer_options, Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
        addLink(body, R.string.open_sound, Settings.ACTION_SOUND_SETTINGS)
        setContentView(body)
    }

    private fun addLink(body: LinearLayout, label: Int, action: String) {
        body.addView(Button(this).apply {
            setText(label)
            setOnClickListener { startActivity(Intent(action)) }
        }, LinearLayout.LayoutParams(-1, -2))
    }

    override fun onResume() {
        super.onResume()
        val prefs = getSharedPreferences(ConfigProvider.PREFS, MODE_PRIVATE)
        val boot = Settings.Global.getInt(contentResolver, Settings.Global.BOOT_COUNT, -1)
        val active = prefs.getInt("active_version", 0) == BuildConfig.VERSION_CODE &&
            prefs.getInt("boot", -2) == boot
        status.setText(if (active) R.string.status_ready else R.string.status_waiting)
    }
}
