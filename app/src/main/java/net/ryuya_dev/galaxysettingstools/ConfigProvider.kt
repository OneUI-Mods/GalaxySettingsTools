package net.ryuya_dev.galaxysettingstools

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Process
import android.provider.Settings
import net.ryuya_dev.galaxysettingstools.compat.DexFeatureCache

/** No host API accepts package names, AppOps values, or other privileged requests. */
class ConfigProvider : ContentProvider() {
    override fun onCreate() = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val callingUid = Binder.getCallingUid()
        val host = callingUid == Process.SYSTEM_UID && callingPackage == HookEntry.SETTINGS
        val self = callingUid == Process.myUid()
        if (method == DexFeatureCache.METHOD_READ || method == DexFeatureCache.METHOD_WRITE) {
            if (!host && !self && !isAllowedDexCacheCaller(callingUid, callingPackage)) {
                throw SecurityException("Hooked host only")
            }
            val appContext = requireNotNull(context)
            val cacheKey = extras?.getString(DexFeatureCache.KEY_CACHE_KEY)?.takeIf { it.isNotEmpty() }
                ?: return Bundle.EMPTY
            return when (method) {
                DexFeatureCache.METHOD_READ -> DexFeatureCache.readFromStore(appContext, cacheKey)
                DexFeatureCache.METHOD_WRITE -> {
                    val state = extras.getString(DexFeatureCache.KEY_STATE) ?: return Bundle.EMPTY
                    val keys = extras.getStringArrayList(DexFeatureCache.KEY_KEYS).orEmpty()
                    val values = extras.getStringArrayList(DexFeatureCache.KEY_VALUES).orEmpty()
                    DexFeatureCache.writeToStore(appContext, cacheKey, state, keys, values)
                    Bundle.EMPTY
                }
                else -> Bundle.EMPTY
            }
        }
        if (method == METHOD_GUARD_STATE || method == METHOD_GUARD_BLOCKED) {
            if (!host && !self && !isAllowedDexCacheCaller(callingUid, callingPackage)) {
                throw SecurityException("Hooked host only")
            }
            val appContext = requireNotNull(context)
            val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            return when (method) {
                METHOD_GUARD_STATE -> Bundle().apply {
                    putLong(GUARD_RESET_EPOCH, prefs.getLong(GUARD_RESET_EPOCH, 0L))
                }
                METHOD_GUARD_BLOCKED -> {
                    val process = extras?.getString(GUARD_BLOCKED_PROCESS).orEmpty()
                    val count = bootCount(appContext)
                    prefs.edit()
                        .putBoolean(GUARD_BLOCKED, true)
                        .putString(GUARD_BLOCKED_PROCESS, process)
                        .putInt(GUARD_BLOCKED_BOOT, count)
                        .putInt(ACTIVE_VERSION, 0)
                        .apply()
                    Bundle.EMPTY
                }
                else -> Bundle.EMPTY
            }
        }
        if (!host && !self) throw SecurityException("Settings only")
        val prefs = requireNotNull(context).getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return when (method) {
            "read" -> Bundle().apply {
                putBoolean("enabled", prefs.getBoolean(ANIMATION, true))
                putBoolean("configured", prefs.contains(ANIMATION))
                putBoolean(BATTERY_HEALTH_INFO, prefs.getBoolean(BATTERY_HEALTH_INFO, true))
                putBoolean(RUNNING_SERVICES_FIX, prefs.getBoolean(RUNNING_SERVICES_FIX, true))
                putLong(GUARD_RESET_EPOCH, prefs.getLong(GUARD_RESET_EPOCH, 0L))
            }
            "migrate" -> {
                val fallback = extras?.getBoolean("enabled", true) ?: true
                val selected = synchronized(animationLock) {
                    if (host && !prefs.contains(ANIMATION)) prefs.edit().putBoolean(ANIMATION, fallback).apply()
                    prefs.getBoolean(ANIMATION, fallback)
                }
                Bundle().apply { putBoolean("enabled", selected) }
            }
            "ready" -> {
                if (host && extras?.getInt(ACTIVE_VERSION) == BuildConfig.VERSION_CODE) {
                    val count = bootCount(requireNotNull(context))
                    if (count >= 0 && (prefs.getInt(ACTIVE_VERSION, 0) != BuildConfig.VERSION_CODE ||
                            prefs.getInt(BOOT, -1) != count ||
                            prefs.getBoolean(GUARD_BLOCKED, false))) {
                        prefs.edit()
                            .putInt(ACTIVE_VERSION, BuildConfig.VERSION_CODE)
                            .putInt(BOOT, count)
                            .putBoolean(GUARD_BLOCKED, false)
                            .remove(GUARD_BLOCKED_PROCESS)
                            .apply()
                    }
                }
                Bundle.EMPTY
            }
            else -> null
        }
    }

    override fun query(uri: Uri, p: Array<String>?, s: String?, a: Array<String>?, sort: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri = throw SecurityException("Read only")
    override fun update(uri: Uri, values: ContentValues?, s: String?, a: Array<String>?): Int = throw SecurityException("Read only")
    override fun delete(uri: Uri, s: String?, a: Array<String>?): Int = throw SecurityException("Read only")

    /** DexKit キャッシュ読み書きを許可するフック対象ホストかを判定する。 */
    private fun isAllowedDexCacheCaller(callingUid: Int, callerPackage: String?): Boolean {
        if (callerPackage == null) return false
        if (callerPackage != HookEntry.SYSTEM_UI && callerPackage != HookEntry.LAUNCHER) return false
        if (callingUid == Process.SYSTEM_UID) return true
        val expectedUid = runCatching {
            requireNotNull(context).packageManager.getPackageUid(callerPackage, 0)
        }.getOrNull() ?: return false
        return callingUid == expectedUid
    }

    companion object {
        val URI: Uri = Uri.parse("content://net.ryuya_dev.galaxysettingstools.config/settings")
        const val PREFS = "settings_tools"
        const val ANIMATION = "animation_editor"
        const val BATTERY_HEALTH_INFO = "battery_health_info"
        const val RUNNING_SERVICES_FIX = "running_services_fix"
        const val ACTIVE_VERSION = "active_version"
        const val BOOT = "boot"
        const val GUARD_RESET_EPOCH = "guard_reset_epoch"
        const val GUARD_BLOCKED = "guard_blocked"
        const val GUARD_BLOCKED_PROCESS = "guard_blocked_process"
        const val GUARD_BLOCKED_BOOT = "guard_blocked_boot"
        const val METHOD_GUARD_STATE = "guard_state"
        const val METHOD_GUARD_BLOCKED = "guard_blocked"
        private val animationLock = Any()
        private val batteryHealthLock = Any()
        private val runningServicesLock = Any()
        private val guardResetLock = Any()
        @Volatile private var knownBoot = -1

        fun bootCount(context: Context): Int {
            val cached = knownBoot
            if (cached >= 0) return cached
            return Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
                .also { if (it >= 0) knownBoot = it }
        }

        fun saveAnimation(context: Context, enabled: Boolean) {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val changed = synchronized(animationLock) {
                if (prefs.contains(ANIMATION) && prefs.getBoolean(ANIMATION, true) == enabled) false
                else {
                    prefs.edit().putBoolean(ANIMATION, enabled).apply()
                    true
                }
            }
            if (changed) context.contentResolver.notifyChange(URI, null)
        }

        /** 端末情報のバッテリー詳細表示トグルを保存し変更を通知する。 */
        fun saveBatteryHealthInfo(context: Context, enabled: Boolean) {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val changed = synchronized(batteryHealthLock) {
                if (prefs.contains(BATTERY_HEALTH_INFO) &&
                    prefs.getBoolean(BATTERY_HEALTH_INFO, true) == enabled
                ) false
                else {
                    prefs.edit().putBoolean(BATTERY_HEALTH_INFO, enabled).apply()
                    true
                }
            }
            if (changed) context.contentResolver.notifyChange(URI, null)
        }

        /** 設定アプリ側からバッテリー詳細表示機能の有効状態を読み取る。 */
        fun batteryHealthInfoEnabled(context: Context): Boolean {
            val reply = runCatching {
                context.contentResolver.call(URI, "read", null, null)
            }.getOrNull() ?: return true
            return reply.getBoolean(BATTERY_HEALTH_INFO, true)
        }

        /** 実行中のサービスのメモリ集計・スクロール修正トグルを保存し変更を通知する。 */
        fun saveRunningServicesFix(context: Context, enabled: Boolean) {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val changed = synchronized(runningServicesLock) {
                if (prefs.contains(RUNNING_SERVICES_FIX) &&
                    prefs.getBoolean(RUNNING_SERVICES_FIX, true) == enabled
                ) false
                else {
                    prefs.edit().putBoolean(RUNNING_SERVICES_FIX, enabled).apply()
                    true
                }
            }
            if (changed) context.contentResolver.notifyChange(URI, null)
        }

        /** 設定アプリ側から実行中のサービス修正機能の有効状態を読み取る。 */
        fun runningServicesFixEnabled(context: Context): Boolean {
            val reply = runCatching {
                context.contentResolver.call(URI, "read", null, null)
            }.getOrNull() ?: return true
            return reply.getBoolean(RUNNING_SERVICES_FIX, true)
        }
        private val OLD = Uri.parse("content://net.ryuya_dev.oneuihometweaks.config/modes")

        /** GUI からクラッシュ保護解除エポックを更新し、待機中・ブロック中のホストへ即時通知する。 */
        fun resetCrashGuard(context: Context): Long {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val nextEpoch = synchronized(guardResetLock) {
                val prev = prefs.getLong(GUARD_RESET_EPOCH, 0L)
                val next = maxOf(System.currentTimeMillis(), prev + 1L)
                prefs.edit()
                    .putLong(GUARD_RESET_EPOCH, next)
                    .putBoolean(GUARD_BLOCKED, false)
                    .remove(GUARD_BLOCKED_PROCESS)
                    .apply()
                next
            }
            context.contentResolver.notifyChange(URI, null)
            return nextEpoch
        }

        /** ホスト側から最新のクラッシュ保護解除エポックを取得する。 */
        fun guardResetEpoch(context: Context): Long = runCatching {
            context.contentResolver.call(URI, METHOD_GUARD_STATE, null, null)
                ?.getLong(GUARD_RESET_EPOCH, 0L) ?: 0L
        }.getOrDefault(0L)

        /** ブロック状態に入ったホストプロセスをマネージャーへ通知する。 */
        fun reportGuardBlocked(context: Context, process: String) {
            runCatching {
                context.contentResolver.call(
                    URI,
                    METHOD_GUARD_BLOCKED,
                    null,
                    Bundle().apply { putString(GUARD_BLOCKED_PROCESS, process) },
                )
            }
        }

        fun callDexCache(context: Context, method: String, extras: Bundle): Bundle? =
            runCatching { context.contentResolver.call(URI, method, null, extras) }.getOrNull()

        fun animationEnabled(context: Context): Boolean {
            val resolver = context.contentResolver
            val reply = requireNotNull(resolver.call(URI, "read", null, null))
            if (reply.getBoolean("configured")) return reply.getBoolean("enabled")
            val migrated = runCatching {
                resolver.query(OLD, null, null, null, null)?.use { cursor ->
                    val editor = cursor.getColumnIndex("settings_enabled")
                    if (editor < 0 || !cursor.moveToFirst()) null else {
                        val master = cursor.getColumnIndex("enabled")
                        cursor.getInt(editor) != 0 && (master < 0 || cursor.getInt(master) != 0)
                    }
                }
            }.getOrNull() ?: return reply.getBoolean("enabled", true)
            return resolver.call(URI, "migrate", null, Bundle().apply { putBoolean("enabled", migrated) })
                ?.getBoolean("enabled", migrated) ?: migrated
        }
    }
}

internal object HostStatus {
    fun report(context: Context?, state: String?, detail: String?) {
        if (context != null) HookEntry.log("ANIMATION_EDITOR $state ${detail.orEmpty()}")
    }
}
