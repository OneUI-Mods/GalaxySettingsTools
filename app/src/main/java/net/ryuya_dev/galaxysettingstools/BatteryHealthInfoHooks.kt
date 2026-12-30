package net.ryuya_dev.galaxysettingstools

import android.app.Application
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.io.File
import java.lang.reflect.Method
import java.text.NumberFormat
import java.util.Locale
import java.util.WeakHashMap
import java.util.concurrent.Executor
import kotlin.math.abs
import kotlin.math.roundToInt
import dev.ryuya.xposedkit.snapshotKeys
import dev.ryuya.xposedkit.snapshotPairs
import net.ryuya_dev.galaxysettingstools.compat.SettingsDexResolvers

/**
 * 設定 → 端末情報 → バッテリー情報 画面に、バッテリー性能(%)・使用回数・製造日・最初の使用日
 * および ASOC、実質バッテリー健康度、実使用・理論フル充電容量を表示するフック。
 */
internal class BatteryHealthInfoHooks(private val worker: Executor) {
    private val main = Handler(Looper.getMainLooper())
    private val hooks = mutableListOf<ModernHook.Handle>()
    @Volatile private var enabled = true
    @Volatile private var snapshot: BatterySnapshot? = null
    private var reading = false
    private var applying = false
    private var revision = 0L
    private var moduleContext: Context? = null
    private var preferences: PreferenceApi? = null
    private val fragments = WeakHashMap<Any, Unit>()
    private val screens = WeakHashMap<Any, BatteryOrder>()

    fun install(hostApp: Application, loader: ClassLoader) {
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
                    val fallback = snapshot?.health ?: return
                    param.setResult(arrayListOf(formatPercent(fallback)))
                }
            })
        }

        val fragmentClass = runCatching {
            loader.loadClass(dex?.fragmentClass ?: DEFAULT_FRAGMENT_CLASS)
        }.getOrNull()
        if (fragmentClass != null) {
            preferences = runCatching { PreferenceApi(fragmentClass, loader) }
                .onFailure { HookEntry.log("BATTERY_PREFERENCES_UNAVAILABLE ${it.javaClass.simpleName}") }.getOrNull()
            hookFragmentRefresh(fragmentClass)
        }
        HookEntry.log("BATTERY_HEALTH_HOOK_READY hooks=${hooks.size} enabled=$enabled")
    }

    private fun hookFragmentRefresh(fragmentClass: Class<*>) {
        val methods = linkedSetOf<Method>()
        findMethodInHierarchy(fragmentClass, "onResume")?.let(methods::add)
        findMethodInHierarchy(fragmentClass, "updatePreferenceStates")?.let(methods::add)
        for (method in methods) {
            hooks += ModernHook.hookMethod(method, object : ModernHook.Callback() {
                override fun afterHookedMethod(param: ModernHook.Param) {
                    if (param.hasThrowable()) return
                    val fragment = param.thisObject ?: return
                    if (!fragmentClass.isInstance(fragment)) return
                    if (applying) return
                    fragments[fragment] = Unit
                    if (enabled) refresh()
                }
            })
        }
    }

    /** 同じ画面更新中の onResume と updatePreferenceStates は一度の読取にまとめる。 */
    private fun refresh() {
        if (reading || !enabled) return
        reading = true
        val request = revision
        worker.execute {
            val latest = readBatterySnapshot(::readNode)
            main.post {
                if (request != revision || !enabled) return@post
                reading = false
                val previous = snapshot
                snapshot = latest
                applying = true
                try {
                    for (fragment in fragments.snapshotKeys()) {
                        runCatching {
                            val api = preferences ?: return@runCatching
                            val context = api.context.invoke(fragment) as? Context ?: return@runCatching
                            val screen = api.screen.invoke(fragment) ?: return@runCatching
                            if (latest.health != previous?.health) {
                                runCatching { api.update?.invoke(fragment) }
                            }
                            syncExtraPreferences(api, screen, context, latest)
                        }.onFailure { Log.w(TAG, "Battery extra preferences skipped: ${it.javaClass.simpleName}") }
                    }
                } finally {
                    applying = false
                }
            }
        }
    }

    /** メソッドとコンストラクターはホストのクラスローダーごとに一度だけ解決する。 */
    private class PreferenceApi(fragment: Class<*>, loader: ClassLoader) {
        private val pref = loader.loadClass("androidx.preference.Preference")
        private val group = loader.loadClass("androidx.preference.PreferenceGroup")
        private val bool = Boolean::class.javaPrimitiveType!!
        val screen = requireNotNull(findMethodInHierarchy(fragment, "getPreferenceScreen"))
        val context = requireNotNull(findMethodInHierarchy(fragment, "getContext"))
        val update = findMethodInHierarchy(fragment, "updatePreferenceStates")
        val find = requireNotNull(findMethodInHierarchy(group, "findPreference", CharSequence::class.java))
        val add = requireNotNull(findMethodInHierarchy(group, "addPreference", pref))
        val remove = requireNotNull(findMethodInHierarchy(group, "removePreference", pref))
        val ordering = findMethodInHierarchy(group, "isOrderingAsAdded")
        val orderingField = if (ordering != null) null else runCatching {
            group.getDeclaredField("mOrderingAsAdded").apply { isAccessible = true }
        }.getOrNull()
        val setOrdering = findMethodInHierarchy(group, "setOrderingAsAdded", bool)
        val order = findMethodInHierarchy(pref, "getOrder")
        val setOrder = findMethodInHierarchy(pref, "setOrder", Int::class.javaPrimitiveType!!)
        val constructor = pref.getConstructor(Context::class.java)
        val key = requireNotNull(findMethodInHierarchy(pref, "setKey", String::class.java))
        val persistent = findMethodInHierarchy(pref, "setPersistent", bool)
        val selectable = findMethodInHierarchy(pref, "setSelectable", bool)
        val title = requireNotNull(findMethodInHierarchy(pref, "setTitle", CharSequence::class.java))
        val summary = requireNotNull(findMethodInHierarchy(pref, "setSummary", CharSequence::class.java))
    }

    private fun syncExtraPreferences(api: PreferenceApi, screen: Any, context: Context, data: BatterySnapshot) {
        val strings = moduleContext ?: context.createPackageContext(BuildConfig.APPLICATION_ID, 0)
            .also { moduleContext = it }
        val original = screens.getOrPut(screen) {
            BatteryOrder(api.ordering?.invoke(screen) as? Boolean ?: api.orderingField?.getBoolean(screen))
        }
        if (original.orderingAsAdded != null) api.setOrdering?.invoke(screen, false)
        if (api.order != null && api.setOrder != null) {
            for ((key, order) in PREFERRED_ORDERS) {
                val pref = api.find.invoke(screen, key) ?: continue
                original.remember(pref) { api.order.invoke(pref) as Int }
                api.setOrder.invoke(pref, order)
            }
        }

        fun upsert(key: String, title: Int, summary: String?, order: Int) {
            val existing = api.find.invoke(screen, key)
            if (summary == null) {
                if (existing != null) api.remove.invoke(screen, existing)
                return
            }
            val pref = existing ?: api.constructor.newInstance(context).also { created ->
                api.key.invoke(created, key)
                api.persistent?.invoke(created, false)
                api.selectable?.invoke(created, false)
            }
            api.setOrder?.invoke(pref, order)
            api.title.invoke(pref, strings.getText(title))
            api.summary.invoke(pref, summary)
            if (existing == null) api.add.invoke(screen, pref)
        }
        val locale = strings.resources.configuration.locales[0] ?: Locale.getDefault()
        val summaries = data.formatSummaries(locale, strings::getString)
        upsert(KEY_ASOC, R.string.battery_asoc_title, summaries.asoc, 45)
        upsert(KEY_REAL_HEALTH, R.string.battery_real_health_title, summaries.realHealth, 47)
        upsert(KEY_ACTUAL_FULL_CAPACITY, R.string.battery_actual_full_capacity_title, summaries.actualFullCapacity, 55)
        upsert(KEY_FULL_CAPACITY, R.string.battery_full_capacity_title, summaries.fullCapacity, 57)
    }

    fun setEnabled(value: Boolean) {
        if (enabled == value) return
        enabled = value
        revision++
        reading = false
        if (value) {
            if (fragments.isNotEmpty()) refresh()
            return
        }
        val api = preferences ?: return
        for ((screen, original) in screens.snapshotPairs()) {
            for (key in listOf(KEY_ASOC, KEY_REAL_HEALTH, KEY_ACTUAL_FULL_CAPACITY, KEY_FULL_CAPACITY)) {
                runCatching { api.find.invoke(screen, key)?.let { api.remove.invoke(screen, it) } }
            }
            original.restore(
                setOrder = { pref, order -> api.setOrder?.invoke(pref, order) },
                setOrdering = { api.setOrdering?.invoke(screen, it) },
            )
        }
        screens.clear()
    }

    fun close() {
        setEnabled(false)
        main.removeCallbacksAndMessages(null)
        hooks.forEach { runCatching { it.unhook() } }
        hooks.clear()
        fragments.clear()
        moduleContext = null
        preferences = null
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
        const val KEY_REAL_HEALTH = "galaxysettingstools_battery_real_health"
        const val KEY_ACTUAL_FULL_CAPACITY = "galaxysettingstools_battery_actual_fullcap"
        const val KEY_FULL_CAPACITY = "galaxysettingstools_battery_fullcap"
        val PREFERRED_ORDERS = listOf(
            "battery_status" to 10, "battery_level" to 20, "battery_life" to 30,
            "battery_health_state" to 40, "battery_capacity" to 50, "battery_cycle" to 60,
            "battery_manufacture_date" to 70, "battery_first_date" to 80, "battery_capacity_typical_desc" to 100,
        )

        fun readNode(path: String): String? = runCatching {
            File(path).bufferedReader().use { it.readText() }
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

/** 元の順序は初期値だけを記録し、画面の再描画で上書きしない。 */
internal class BatteryOrder(val orderingAsAdded: Boolean?) {
    private val orders = WeakHashMap<Any, Int>()

    fun remember(preference: Any, read: () -> Int) {
        orders.getOrPut(preference, read)
    }

    fun restore(setOrder: (Any, Int) -> Unit, setOrdering: (Boolean) -> Unit) {
        for ((pref, order) in orders.snapshotPairs()) runCatching { setOrder(pref, order) }
        orders.clear()
        orderingAsAdded?.let { runCatching { setOrdering(it) } }
    }
}

internal data class BatterySnapshot(
    val asoc: Int?,
    val health: Int?,
    val nominalFullCapacityMah: Int?,
    val reportedFullCapacityMah: Int? = null,
    val initialPeakCapacityMah: Int? = null,
    val capacityMaxPermille: Int? = null,
    val dailyMinCapacityMah: Int? = null,
    val dailyMaxCapacityMah: Int? = null,
)

private const val BATTERY_PATH = "/sys/class/power_supply/battery"
private val CAPACITY_RANGE = 500..20_000
private val WHITESPACE = Regex("\\s+")
private val HEX_TOKEN = Regex("0x[0-9a-fA-F]+")

/** MAX77775 と単位や並びが異なる端末を除くため、独立した FullCapNom の値と照合する。 */
private fun parseReportedCapacity(raw: String, nominal: Int): Int? {
    val tokens = raw.trim().split(WHITESPACE, limit = 7)
    if (tokens.size < 6 || (0..5).any { !HEX_TOKEN.matches(tokens[it]) }) return null
    fun capacity(index: Int) = tokens[index].substring(2).toIntOrNull(16)?.takeIf { it in CAPACITY_RANGE }
    val embeddedNominal = capacity(4) ?: return null
    if (abs(embeddedNominal - nominal) > maxOf(100, nominal * 5 / 100)) return null
    return capacity(0)
}

// CISD は外側の波括弧がないため、引用符で囲まれた対象キーと数値だけを取り出す。
private fun cisdPattern(key: String) = Regex("\"$key\"\\s*:\\s*\"(\\d+)\"")
private val INITIAL_PEAK = cisdPattern("CAP_MAX")
private val DAILY_MIN = cisdPattern("CAP_MIN_D")
private val DAILY_MAX = cisdPattern("CAP_MAX_D")

private fun Regex.capacityIn(raw: String?): Int? =
    raw?.let { find(it) }?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in CAPACITY_RANGE }

/** 性能の代替値と最大容量表示で同じ ASOC の測定値を共有する。 */
internal fun readBatterySnapshot(read: (String) -> String?): BatterySnapshot {
    fun node(name: String) = read("$BATTERY_PATH/$name")
    fun String?.numberIn(range: IntRange) = this?.trim()?.toIntOrNull()?.takeIf { it in range }

    val asoc = read("/efs/FactoryApp/asoc").numberIn(1..100)
    val health = asoc ?: node("fg_asoc").numberIn(1..150)?.coerceAtMost(100)
    val nominal = node("fg_fullcapnom").numberIn(CAPACITY_RANGE)
    val reported = if (nominal != null) node("fg_capacity")?.let { parseReportedCapacity(it, nominal) } else null
    val daily = node("cisd_data_d_json")
    val min = DAILY_MIN.capacityIn(daily)
    val max = DAILY_MAX.capacityIn(daily)
    val validDaily = min != null && max != null && min <= max
    return BatterySnapshot(
        asoc = asoc,
        health = health,
        nominalFullCapacityMah = nominal,
        reportedFullCapacityMah = reported,
        initialPeakCapacityMah = INITIAL_PEAK.capacityIn(node("cisd_data_json")),
        capacityMaxPermille = node("batt_capacity_max").numberIn(500..1100),
        dailyMinCapacityMah = min.takeIf { validDaily },
        dailyMaxCapacityMah = max.takeIf { validDaily },
    )
}

internal data class BatterySummaries(
    val asoc: String?,
    val realHealth: String?,
    val actualFullCapacity: String?,
    val fullCapacity: String?,
)

private fun formatPercent(value: Int, locale: Locale = Locale.getDefault()): String =
    NumberFormat.getPercentInstance(locale).format(value / 100.0)

/** 値を取得できない項目は null にして、前回表示した行も取り除けるようにする。 */
internal fun BatterySnapshot.formatSummaries(locale: Locale, string: (Int) -> String): BatterySummaries {
    val integer = NumberFormat.getIntegerInstance(locale)
    val percent = NumberFormat.getPercentInstance(locale).apply {
        minimumFractionDigits = 1
        maximumFractionDigits = 1
    }
    fun format(id: Int, vararg args: String) = string(id).format(locale, *args)
    fun formatPermille(value: Int) = percent.format(value / 1000.0)

    val factor = capacityMaxPermille?.let(::formatPermille)
    val reported = reportedFullCapacityMah
    val peak = initialPeakCapacityMah
    val realHealth = when {
        reported != null && peak != null -> {
            val ratio = formatPermille((reported * 1000.0 / peak).roundToInt())
            val current = integer.format(reported)
            val initial = integer.format(peak)
            if (factor != null) {
                format(R.string.battery_real_health_with_factor, ratio, current, initial, factor)
            } else {
                format(R.string.battery_real_health_ratio, ratio, current, initial)
            }
        }
        factor != null -> format(R.string.battery_real_health_factor, factor)
        else -> null
    }
    val actual = reported?.let {
        val current = integer.format(it)
        val min = dailyMinCapacityMah
        val max = dailyMaxCapacityMah
        when {
            min == null || max == null -> format(R.string.battery_capacity_mah, current)
            min == max -> format(R.string.battery_capacity_today, current, integer.format(min))
            else -> format(R.string.battery_capacity_today_range, current, integer.format(min), integer.format(max))
        }
    }
    return BatterySummaries(
        asoc = asoc?.let { formatPercent(it, locale) },
        realHealth = realHealth,
        actualFullCapacity = actual,
        fullCapacity = nominalFullCapacityMah?.let { format(R.string.battery_capacity_mah, integer.format(it)) },
    )
}
