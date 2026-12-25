package net.ryuya_dev.galaxysettingstools

import android.content.Intent
import android.content.SharedPreferences
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.DynamicColors
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.snackbar.Snackbar

class MainActivity : AppCompatActivity() {
    private lateinit var prefs: SharedPreferences
    private lateinit var statusCard: MaterialCardView
    private lateinit var status: TextView
    private lateinit var setup: View
    private lateinit var guardSummary: TextView
    private lateinit var animation: MaterialSwitch
    private lateinit var batteryHealth: MaterialSwitch
    private lateinit var runningServices: MaterialSwitch
    private var renderedState: Int? = null

    private val preferencesChanged = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        when {
            key == ConfigProvider.ACTIVE_VERSION ||
                key == ConfigProvider.BOOT ||
                key == ConfigProvider.GUARD_RESET_EPOCH ||
                key?.startsWith(ConfigProvider.GUARD_BLOCKED) == true -> updateStatus()
            key == ConfigProvider.ANIMATION -> animation.isChecked = prefs.getBoolean(ConfigProvider.ANIMATION, true)
            key == ConfigProvider.BATTERY_HEALTH_INFO ->
                batteryHealth.isChecked = prefs.getBoolean(ConfigProvider.BATTERY_HEALTH_INFO, true)
            key == ConfigProvider.RUNNING_SERVICES_FIX ->
                runningServices.isChecked = prefs.getBoolean(ConfigProvider.RUNNING_SERVICES_FIX, true)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        if (isMaterialYouEnabled(this)) DynamicColors.applyToActivityIfAvailable(this)
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_main)
        bindMaterialYou(window.decorView)
        findViewById<android.view.View>(R.id.license_documents).setOnClickListener { LicenseDocuments.show(this) }
        val root = requireViewById<View>(R.id.settings_tools_root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
            WindowInsetsCompat.CONSUMED
        }
        ViewCompat.requestApplyInsets(root)
        prefs = getSharedPreferences(ConfigProvider.PREFS, MODE_PRIVATE)
        statusCard = requireViewById(R.id.host_card)
        status = requireViewById(R.id.host_status)
        setup = requireViewById(R.id.host_setup)
        guardSummary = requireViewById(R.id.crash_guard_summary)
        requireViewById<View>(R.id.reset_crash_guard).setOnClickListener {
            confirmResetCrashGuard(root)
        }
        animation = requireViewById<MaterialSwitch>(R.id.animation_editor).apply {
            isChecked = prefs.getBoolean(ConfigProvider.ANIMATION, true)
            setOnCheckedChangeListener { _, on -> ConfigProvider.saveAnimation(this@MainActivity, on) }
        }
        batteryHealth = requireViewById<MaterialSwitch>(R.id.battery_health_info).apply {
            isChecked = prefs.getBoolean(ConfigProvider.BATTERY_HEALTH_INFO, true)
            setOnCheckedChangeListener { _, on -> ConfigProvider.saveBatteryHealthInfo(this@MainActivity, on) }
        }
        runningServices = requireViewById<MaterialSwitch>(R.id.running_services_fix).apply {
            isChecked = prefs.getBoolean(ConfigProvider.RUNNING_SERVICES_FIX, true)
            setOnCheckedChangeListener { _, on -> ConfigProvider.saveRunningServicesFix(this@MainActivity, on) }
        }
        requireViewById<View>(R.id.open_battery_info).setOnClickListener {
            openBatteryInfo()
        }
        requireViewById<View>(R.id.open_running_services).setOnClickListener {
            openRunningServices()
        }
        requireViewById<View>(R.id.open_developer_options).setOnClickListener {
            startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
        }
        val sound = requireViewById<View>(R.id.open_sound)
        if (Build.VERSION.SDK_INT < 37) {
            requireViewById<View>(R.id.app_playback_card).visibility = View.GONE
            requireViewById<TextView>(R.id.host_setup).setText(R.string.module_note_settings_only)
        } else {
            sound.setOnClickListener { startActivity(Intent(Settings.ACTION_SOUND_SETTINGS)) }
        }
    }

    override fun onStart() {
        super.onStart()
        prefs.registerOnSharedPreferenceChangeListener(preferencesChanged)
        animation.isChecked = prefs.getBoolean(ConfigProvider.ANIMATION, true)
        batteryHealth.isChecked = prefs.getBoolean(ConfigProvider.BATTERY_HEALTH_INFO, true)
        runningServices.isChecked = prefs.getBoolean(ConfigProvider.RUNNING_SERVICES_FIX, true)
        updateStatus()
    }

    override fun onStop() {
        prefs.unregisterOnSharedPreferenceChangeListener(preferencesChanged)
        super.onStop()
    }

    private fun updateStatus() {
        val boot = ConfigProvider.bootCount(this)
        val version = prefs.getInt(ConfigProvider.ACTIVE_VERSION, 0)
        val lastBoot = prefs.getInt(ConfigProvider.BOOT, -1)
        val active = version == BuildConfig.VERSION_CODE && lastBoot >= 0 && lastBoot == boot
        // いずれかのホスト（Settings / SystemUI / Launcher）が現在ブートでブロック中なら必ず警告状態を表示する。
        val blocked = ConfigProvider.blockedHosts(prefs, boot).isNotEmpty()
        val nextState = when {
            blocked -> STATE_BLOCKED
            active -> STATE_READY
            else -> STATE_WAITING
        }
        if (renderedState == nextState) return
        renderedState = nextState
        val palette = when (nextState) {
            STATE_BLOCKED -> com.google.android.material.R.attr.colorErrorContainer
            STATE_READY -> com.google.android.material.R.attr.colorPrimaryContainer
            else -> com.google.android.material.R.attr.colorSurfaceContainerHigh
        }
        val foreground = when (nextState) {
            STATE_BLOCKED -> com.google.android.material.R.attr.colorOnErrorContainer
            STATE_READY -> com.google.android.material.R.attr.colorOnPrimaryContainer
            else -> com.google.android.material.R.attr.colorOnSurface
        }
        statusCard.setCardBackgroundColor(MaterialColors.getColor(statusCard, palette))
        status.setTextColor(MaterialColors.getColor(status, foreground))
        status.setText(
            when (nextState) {
                STATE_BLOCKED -> R.string.status_crash_guard_blocked
                STATE_READY -> R.string.status_ready
                else -> R.string.status_waiting
            },
        )
        setup.visibility = if (nextState == STATE_READY) View.GONE else View.VISIBLE
        if (nextState == STATE_BLOCKED) {
            (setup as? TextView)?.setText(R.string.crash_guard_blocked_hint)
            guardSummary.setText(R.string.crash_guard_blocked_summary)
        } else {
            (setup as? TextView)?.setText(
                if (Build.VERSION.SDK_INT < 37) R.string.module_note_settings_only else R.string.module_note,
            )
            guardSummary.setText(R.string.crash_guard_summary)
        }
    }

    /** クラッシュ保護の解除確認ダイアログを表示し、承認時に全ホストへ解除エポックを通知する。 */
    private fun confirmResetCrashGuard(anchor: View) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.crash_guard_reset)
            .setMessage(R.string.crash_guard_reset_confirm)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.crash_guard_reset_action) { _, _ ->
                val reset = requireViewById<View>(R.id.reset_crash_guard)
                reset.isEnabled = false
                val app = applicationContext
                Thread({
                    val saved = runCatching { ConfigProvider.resetCrashGuard(app) }.getOrDefault(false)
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        reset.isEnabled = true
                        updateStatus()
                        val message = if (saved) R.string.crash_guard_reset_done else R.string.animation_scale_failed
                        Snackbar.make(anchor, message, Snackbar.LENGTH_LONG).show()
                    }
                }, "SettingsToolsReset").start()
            }
            .show()
    }

    companion object {
        private const val STATE_WAITING = 0
        private const val STATE_READY = 1
        private const val STATE_BLOCKED = 2
    }

    /** 端末情報のバッテリー情報画面を直接開く（非対応時は端末情報画面へフォールバック）。 */
    private fun openBatteryInfo() {
        val direct = Intent().setClassName("com.android.settings", "com.android.settings.Settings\$BatteryInfoActivity")
        runCatching { startActivity(direct) }
            .onFailure { startActivity(Intent(Settings.ACTION_DEVICE_INFO_SETTINGS)) }
    }

    /**
     * 開発者向けオプションの実行中のサービス画面を直接開く。
     * One UI では Settings$RunningServicesActivity が通常アプリ一覧に紐づくため、
     * モジュール有効時は設定側フックで SubSettings(RunningServices) へ直接転送し、
     * モジュール無効時は開発者向けオプションの「実行中のサービス」項目を強調表示する。
     */
    private fun openRunningServices() {
        val intent = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
            .putExtra(":settings:fragment_args_key", "running_apps")
            .putExtra(RunningServicesHooks.EXTRA_OPEN_RUNNING_SERVICES, true)
        runCatching { startActivity(intent) }
            .onFailure { startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) }
    }
}
