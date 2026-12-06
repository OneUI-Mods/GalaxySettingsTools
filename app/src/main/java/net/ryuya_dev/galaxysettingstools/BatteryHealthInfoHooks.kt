package net.ryuya_dev.galaxysettingstools

import android.app.Application
import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.io.File
import java.lang.reflect.Method
import java.text.NumberFormat
import java.util.Locale
import net.ryuya_dev.galaxysettingstools.compat.SettingsDexResolvers

/**
 * 設定 → 端末情報 → バッテリー情報 画面に、バッテリー性能(%)・使用回数・製造日・最初の使用日
 * および ASOC / 推定フル充電容量を表示するフック。
 */
internal class BatteryHealthInfoHooks {
    private val main = Handler(Looper.getMainLooper())
    private val hooks = mutableListOf<ModernHook.Handle>()
    @Volatile private var app: Application? = null
    @Volatile private var enabled = true
    private var observer: ContentObserver? = null

    fun install(hostApp: Application, loader: ClassLoader) {
        app = hostApp
        enabled = ConfigProvider.batteryHealthInfoEnabled(hostApp)
        registerObserver(hostApp)

        val dex = SettingsDexResolvers.resolveBatteryHealthInfo(hostApp)
        val utilsClass = runCatching {
            loader.loadClass(dex?.utilsClass ?: DEFAULT_UTILS_CLASS)
        }.getOrNull()
        val availableMethod = utilsClass?.let { cls ->
            runCatching {
                cls.getDeclaredMethod(dex?.availableMethod ?: "isAvailableBatteryRegulatory", Context::class.java)
            }.getOrNull()
        }
        if (availableMethod != null) {
            hooks += ModernHook.hookMethod(availableMethod, object : ModernHook.Callback() {
                override fun beforeHookedMethod(param: ModernHook.Param) {
                    if (enabled) {
                        param.setResult(true)
                    }
                }
            })
        } else {
            HookEntry.log("BATTERY_HEALTH_UTILS_UNAVAILABLE")
        }

        val healthClass = runCatching {
            loader.loadClass(dex?.healthControllerClass ?: DEFAULT_HEALTH_CONTROLLER)
        }.getOrNull()
        val healthValuesMethod = healthClass?.let { cls ->
            runCatching {
                cls.getDeclaredMethod(dex?.healthValuesMethod ?: "getBatteryRegulatoryValues")
            }.getOrNull()
        }
        if (healthValuesMethod != null) {
            hooks += ModernHook.hookMethod(healthValuesMethod, object : ModernHook.Callback() {
                override fun afterHookedMethod(param: ModernHook.Param) {
                    if (!enabled || param.hasThrowable()) return
                    val current = (param.getResult() as? List<*>)?.map { it as? String ?: "" }
                    if (current != null && current.any { it.isNotBlank() }) return
                    val fallbackPercent = readFallbackHealthPercent() ?: return
                    param.setResult(arrayListOf(fallbackPercent))
                }
            })
        }

        val fragmentClass = runCatching {
            loader.loadClass(dex?.fragmentClass ?: DEFAULT_FRAGMENT_CLASS)
        }.getOrNull()
        if (fragmentClass != null) {
            hookFragmentRefresh(fragmentClass, loader)
        }
        HookEntry.log("BATTERY_HEALTH_HOOK_READY hooks=${hooks.size} enabled=$enabled")
    }

    private fun hookFragmentRefresh(fragmentClass: Class<*>, loader: ClassLoader) {
        val methods = linkedSetOf<Method>()
        findMethodInHierarchy(fragmentClass, "onResume")?.let(methods::add)
        findMethodInHierarchy(fragmentClass, "updatePreferenceStates")?.let(methods::add)
        for (method in methods) {
            hooks += ModernHook.hookMethod(method, object : ModernHook.Callback() {
                override fun afterHookedMethod(param: ModernHook.Param) {
                    if (param.hasThrowable()) return
                    val fragment = param.thisObject ?: return
                    if (!fragmentClass.isInstance(fragment)) return
                    runCatching { syncExtraPreferences(fragment, loader) }
                        .onFailure { Log.w(TAG, "Battery extra preferences skipped: ${it.javaClass.simpleName}") }
                }
            })
        }
    }

    /** バッテリー情報画面に ASOC・推定フル充電容量の補助項目を重複なく同期する。 */
    private fun syncExtraPreferences(fragment: Any, loader: ClassLoader) {
        val getScreen = findMethodInHierarchy(fragment.javaClass, "getPreferenceScreen") ?: return
        val screen = getScreen.invoke(fragment) ?: return
        val getContext = findMethodInHierarchy(fragment.javaClass, "getContext") ?: return
        val context = getContext.invoke(fragment) as? Context ?: return

        val prefClass = loader.loadClass("androidx.preference.Preference")
        val groupClass = loader.loadClass("androidx.preference.PreferenceGroup")
        val findPref = findMethodInHierarchy(groupClass, "findPreference", CharSequence::class.java) ?: return
        val addPref = findMethodInHierarchy(groupClass, "addPreference", prefClass) ?: return
        val removePref = findMethodInHierarchy(groupClass, "removePreference", prefClass) ?: return

        if (!enabled) {
            for (key in listOf(KEY_ASOC, KEY_FULL_CAPACITY)) {
                val existing = findPref.invoke(screen, key)
                if (existing != null) removePref.invoke(screen, existing)
            }
            return
        }

        val moduleContext = runCatching {
            context.createPackageContext(BuildConfig.APPLICATION_ID, 0)
        }.getOrNull() ?: context

        val setOrderingAsAdded =
            findMethodInHierarchy(groupClass, "setOrderingAsAdded", Boolean::class.javaPrimitiveType!!)
        val setOrder = findMethodInHierarchy(prefClass, "setOrder", Int::class.javaPrimitiveType!!)
        setOrderingAsAdded?.invoke(screen, false)

        // 現在の状態 → 性能・最大容量 → 容量(mAh) → 使用回数・日付 → 注釈 の順に見やすく整列する。
        val preferredOrders = listOf(
            "battery_status" to 10,
            "battery_level" to 20,
            "battery_life" to 30,
            "battery_health_state" to 40,
            // 45: バッテリー最大容量 (ASOC)
            "battery_capacity" to 50,
            // 55: 推定フル充電容量 (mAh)
            "battery_cycle" to 60,
            "battery_manufacture_date" to 70,
            "battery_first_date" to 80,
            "battery_capacity_typical_desc" to 100,
        )
        if (setOrder != null) {
            for ((prefKey, order) in preferredOrders) {
                val pref = findPref.invoke(screen, prefKey) ?: continue
                setOrder.invoke(pref, order)
            }
        }

        val asocValue = readAsocPercent()
        upsertPreference(
            screen = screen,
            context = context,
            prefClass = prefClass,
            findPref = findPref,
            addPref = addPref,
            removePref = removePref,
            key = KEY_ASOC,
            title = moduleContext.getString(R.string.battery_asoc_title),
            summary = asocValue,
            order = 45,
        )

        val fullCapValue = readFullCapacitySummary()
        upsertPreference(
            screen = screen,
            context = context,
            prefClass = prefClass,
            findPref = findPref,
            addPref = addPref,
            removePref = removePref,
            key = KEY_FULL_CAPACITY,
            title = moduleContext.getString(R.string.battery_full_capacity_title),
            summary = fullCapValue,
            order = 55,
        )
    }

    private fun upsertPreference(
        screen: Any,
        context: Context,
        prefClass: Class<*>,
        findPref: Method,
        addPref: Method,
        removePref: Method,
        key: String,
        title: String,
        summary: String?,
        order: Int,
    ) {
        val existing = findPref.invoke(screen, key)
        if (summary == null) {
            if (existing != null) removePref.invoke(screen, existing)
            return
        }
        val pref = existing ?: prefClass.getConstructor(Context::class.java).newInstance(context).also { created ->
            findMethodInHierarchy(prefClass, "setKey", String::class.java)?.invoke(created, key)
            findMethodInHierarchy(prefClass, "setPersistent", Boolean::class.javaPrimitiveType!!)?.invoke(created, false)
            findMethodInHierarchy(prefClass, "setSelectable", Boolean::class.javaPrimitiveType!!)?.invoke(created, false)
            findMethodInHierarchy(prefClass, "setOrder", Int::class.javaPrimitiveType!!)?.invoke(created, order)
            addPref.invoke(screen, created)
        }
        findMethodInHierarchy(prefClass, "setTitle", CharSequence::class.java)?.invoke(pref, title)
        findMethodInHierarchy(prefClass, "setSummary", CharSequence::class.java)?.invoke(pref, summary)
    }

    private fun registerObserver(hostApp: Application) {
        val contentObserver = object : ContentObserver(main) {
            override fun onChange(selfChange: Boolean) {
                enabled = ConfigProvider.batteryHealthInfoEnabled(hostApp)
            }
        }
        runCatching {
            hostApp.contentResolver.registerContentObserver(ConfigProvider.URI, false, contentObserver)
            observer = contentObserver
        }
    }

    fun close() {
        observer?.let { obs ->
            runCatching { app?.contentResolver?.unregisterContentObserver(obs) }
        }
        observer = null
        hooks.forEach { runCatching { it.unhook() } }
        hooks.clear()
        app = null
    }

    private companion object {
        const val TAG = "GalaxySettingsTools"
        const val DEFAULT_UTILS_CLASS =
            "com.samsung.android.settings.deviceinfo.batteryinfo.BatteryInfoUtils"
        const val DEFAULT_HEALTH_CONTROLLER =
            "com.samsung.android.settings.deviceinfo.batteryinfo.BatteryHealthPreferenceController"
        const val DEFAULT_FRAGMENT_CLASS =
            "com.samsung.android.settings.deviceinfo.batteryinfo.SecBatteryInfoFragment"
        const val KEY_ASOC = "galaxysettingstools_battery_asoc"
        const val KEY_FULL_CAPACITY = "galaxysettingstools_battery_fullcap"
        const val EFS_ASOC = "/efs/FactoryApp/asoc"
        const val SYS_FG_ASOC = "/sys/class/power_supply/battery/fg_asoc"
        const val SYS_FG_FULLCAPNOM = "/sys/class/power_supply/battery/fg_fullcapnom"

        fun formatPercent(value: Int): String =
            NumberFormat.getPercentInstance(Locale.getDefault()).format(value / 100.0)

        /** BSOH API が未対応 (-1) の端末向けに ASOC ノードからバッテリー性能(%)を補完する。 */
        fun readFallbackHealthPercent(): String? {
            val efsAsoc = readIntNode(EFS_ASOC)?.takeIf { it in 1..100 }
            if (efsAsoc != null) return formatPercent(efsAsoc)
            val fgAsoc = readIntNode(SYS_FG_ASOC)?.takeIf { it in 1..150 }?.coerceAtMost(100)
            return fgAsoc?.let(::formatPercent)
        }

        /** EFS の ASOC (実測劣化具合 %) を読み取る。 */
        fun readAsocPercent(): String? {
            val asoc = readIntNode(EFS_ASOC)?.takeIf { it in 1..100 } ?: return null
            return formatPercent(asoc)
        }

        /** フューエルゲージの推定フル充電容量 (mAh) を読み取る。 */
        fun readFullCapacitySummary(): String? {
            val mah = readIntNode(SYS_FG_FULLCAPNOM)?.takeIf { it in 500..20_000 } ?: return null
            return "$mah mAh"
        }

        fun readIntNode(path: String): Int? = runCatching {
            val file = File(path)
            if (!file.isFile || !file.canRead()) return@runCatching null
            file.readText().trim().toIntOrNull()
        }.getOrNull()

        fun findMethodInHierarchy(
            start: Class<*>,
            name: String,
            vararg params: Class<*>,
        ): Method? {
            var current: Class<*>? = start
            while (current != null) {
                runCatching {
                    return current.getDeclaredMethod(name, *params).apply { isAccessible = true }
                }
                current = current.superclass
            }
            return null
        }
    }
}
