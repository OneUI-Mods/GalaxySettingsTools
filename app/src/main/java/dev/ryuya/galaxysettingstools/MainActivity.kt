package dev.ryuya.galaxysettingstools

import android.app.Activity
import android.content.Intent
import android.content.SharedPreferences
import android.os.Bundle
import android.provider.Settings
import android.view.WindowInsets
import android.widget.Button
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView

class MainActivity : Activity() {
    private lateinit var prefs: SharedPreferences
    private lateinit var status: TextView
    private lateinit var animation: Switch
    private val preferencesChanged = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        when (key) {
            ConfigProvider.ACTIVE_VERSION, ConfigProvider.BOOT -> updateStatus()
            ConfigProvider.ANIMATION -> animation.isChecked = prefs.getBoolean(ConfigProvider.ANIMATION, true)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = getString(R.string.app_name)
        prefs = getSharedPreferences(ConfigProvider.PREFS, MODE_PRIVATE)
        val pad = (20 * resources.displayMetrics.density).toInt()
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setOnApplyWindowInsetsListener { view, insets ->
                val safe = insets.getInsets(WindowInsets.Type.systemBars())
                view.setPadding(pad + safe.left, pad + safe.top, pad + safe.right, pad + safe.bottom)
                insets
            }
        }
        status = TextView(this).apply { setText(R.string.status_waiting) }
        body.addView(status)
        body.addView(TextView(this).apply { setText(R.string.module_note) })
        animation = Switch(this).apply {
            setText(R.string.scope_settings)
            isChecked = prefs.getBoolean(ConfigProvider.ANIMATION, true)
            minHeight = 3 * pad
            setOnCheckedChangeListener { _, on ->
                ConfigProvider.saveAnimation(this@MainActivity, on)
            }
        }
        body.addView(animation)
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

    override fun onStart() {
        super.onStart()
        prefs.registerOnSharedPreferenceChangeListener(preferencesChanged)
        animation.isChecked = prefs.getBoolean(ConfigProvider.ANIMATION, true)
        updateStatus()
    }

    override fun onStop() {
        prefs.unregisterOnSharedPreferenceChangeListener(preferencesChanged)
        super.onStop()
    }

    private fun updateStatus() {
        val version = prefs.getInt(ConfigProvider.ACTIVE_VERSION, 0)
        val lastBoot = prefs.getInt(ConfigProvider.BOOT, -1)
        val active = version == BuildConfig.VERSION_CODE && lastBoot >= 0 && lastBoot == ConfigProvider.bootCount(this)
        val text = getText(if (active) R.string.status_ready else R.string.status_waiting)
        if (status.text != text) status.text = text
    }
}
