package net.ryuya_dev.galaxysettingstools

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.SharedPreferences
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Process
import android.provider.Settings
import net.ryuya_dev.galaxysettingstools.compat.DexFeatureCache

/** ホストプロセスとの設定・DexKit キャッシュ・クラッシュ保護状態の連携を担う ContentProvider。 */
class ConfigProvider : ContentProvider() {
    override fun onCreate() = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val callingUid = Binder.getCallingUid()
        val callerPkg = callingPackage
        val host = callingUid == Process.SYSTEM_UID && callerPkg == HookEntry.SETTINGS
        val self = callingUid == Process.myUid()
        if (method == DexFeatureCache.METHOD_READ ||
            method == DexFeatureCache.METHOD_READ_BATCH ||
            method == DexFeatureCache.METHOD_WRITE
        ) {
            if (!host && !self && !isAllowedDexCacheCaller(callingUid, callerPkg)) {
                throw SecurityException("Hooked host only")
            }
            val appContext = requireNotNull(context)
            return when (method) {
                DexFeatureCache.METHOD_READ -> {
                    val cacheKey = extras?.getString(DexFeatureCache.KEY_CACHE_KEY)?.takeIf { it.isNotEmpty() }
                        ?: return Bundle.EMPTY
                    DexFeatureCache.readFromStore(appContext, cacheKey)
                }
                DexFeatureCache.METHOD_READ_BATCH -> {
                    val cacheKeys = extras?.getStringArrayList(DexFeatureCache.KEY_CACHE_KEYS).orEmpty()
                    if (cacheKeys.isEmpty()) Bundle.EMPTY
                    else DexFeatureCache.readBatchFromStore(appContext, cacheKeys)
                }
                DexFeatureCache.METHOD_WRITE -> {
                    val cacheKey = extras?.getString(DexFeatureCache.KEY_CACHE_KEY)?.takeIf { it.isNotEmpty() }
                        ?: return Bundle.EMPTY
                    val state = extras.getString(DexFeatureCache.KEY_STATE) ?: return Bundle.EMPTY
                    val keys = extras.getStringArrayList(DexFeatureCache.KEY_KEYS).orEmpty()
                    val values = extras.getStringArrayList(DexFeatureCache.KEY_VALUES).orEmpty()
                    DexFeatureCache.writeToStore(appContext, cacheKey, state, keys, values)
                    Bundle.EMPTY
                }
                else -> Bundle.EMPTY
            }
        }
        if (method == METHOD_GUARD_STATE || method == METHOD_GUARD_BLOCKED || method == METHOD_GUARD_READY) {
            if (!host && !self && !isAllowedDexCacheCaller(callingUid, callerPkg)) {
                throw SecurityException("Hooked host only")
            }
            val appContext = requireNotNull(context)
            val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            return when (method) {
                METHOD_GUARD_STATE -> synchronized(guardResetLock) {
                    Bundle().apply { putLong(GUARD_RESET_EPOCH, prefs.getLong(GUARD_RESET_EPOCH, 0L)) }
                }
                METHOD_GUARD_BLOCKED -> {
                    val process = normalizeHostProcess(extras?.getString(GUARD_BLOCKED_PROCESS), callerPkg)
                    val count = bootCount(appContext)
                    synchronized(guardResetLock) {
                        // 起動時の判定後に解除された場合、遅れて届いた停止報告で上書きしない。
                        if (extras?.containsKey(GUARD_RESET_EPOCH) == true &&
                            StartupPolicy.shouldResetBlockForEpoch(
                                extras.getLong(GUARD_RESET_EPOCH), prefs.getLong(GUARD_RESET_EPOCH, 0L),
                            )
                        ) return Bundle.EMPTY
                        val edit = prefs.edit()
                            .putBoolean(guardBlockedKey(process), true)
                            .putInt(guardBlockedBootKey(process), count)
                        // Settings 自身のブロック時のみ ACTIVE_VERSION をクリアし、他ホストで上書きしない。
                        if (process == HookEntry.SETTINGS) {
                            edit.putInt(ACTIVE_VERSION, 0)
                        }
                        edit.commit()
                    }
                    Bundle.EMPTY
                }
                METHOD_GUARD_READY -> {
                    val process = normalizeHostProcess(extras?.getString(GUARD_BLOCKED_PROCESS), callerPkg)
                    synchronized(guardResetLock) {
                        prefs.edit()
                            .putBoolean(guardBlockedKey(process), false)
                            .remove(guardBlockedBootKey(process))
                            .commit()
                    }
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
                    val settingsBlockedKey = guardBlockedKey(HookEntry.SETTINGS)
                    val settingsBootKey = guardBlockedBootKey(HookEntry.SETTINGS)
                    if (count >= 0 && (prefs.getInt(ACTIVE_VERSION, 0) != BuildConfig.VERSION_CODE ||
                            prefs.getInt(BOOT, -1) != count ||
                            prefs.getBoolean(settingsBlockedKey, false) ||
                            prefs.getBoolean(GUARD_BLOCKED, false))) {
                        synchronized(guardResetLock) {
                            // Settings のブロック状態のみ解除し、SystemUI / Launcher のブロック状態は保持する。
                            prefs.edit()
                                .putInt(ACTIVE_VERSION, BuildConfig.VERSION_CODE)
                                .putInt(BOOT, count)
                                .putBoolean(settingsBlockedKey, false)
                                .remove(settingsBootKey)
                                .putBoolean(GUARD_BLOCKED, false)
                                .remove(GUARD_BLOCKED_PROCESS)
                                .remove(GUARD_BLOCKED_BOOT)
                                .apply()
                        }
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

    /**
     * DexKit キャッシュ読み書きおよびガード通信を許可するフック対象ホストかを判定する。
     * targetSdk=37 のパッケージ可視性制限を受けない getPackagesForUid(callingUid) ベースで検証する。
     */
    private fun isAllowedDexCacheCaller(callingUid: Int, callerPackage: String?): Boolean {
        val uidPackages = runCatching {
            requireNotNull(context).packageManager.getPackagesForUid(callingUid)
        }.getOrNull()
        return isAllowedCallerPackages(callingUid, callerPackage, uidPackages)
    }

    companion object {
        val URI: Uri by lazy { Uri.parse("content://net.ryuya_dev.galaxysettingstools.config/settings") }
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
        const val METHOD_GUARD_READY = "guard_ready"
        val TRACKED_HOSTS: List<String> = listOf(HookEntry.SETTINGS, HookEntry.SYSTEM_UI, HookEntry.LAUNCHER)
        private val ALLOWED_HOST_PACKAGES: Set<String> = TRACKED_HOSTS.toSet()
        private val animationLock = Any()
        private val batteryHealthLock = Any()
        private val runningServicesLock = Any()
        private val guardResetLock = Any()
        @Volatile private var knownBoot = -1

        /** getPackagesForUid の結果から許可ホスト呼び出し元かを検証する純粋関数。 */
        internal fun isAllowedCallerPackages(
            callingUid: Int,
            callerPackage: String?,
            uidPackages: Array<String>?,
        ): Boolean {
            if (callingUid == Process.SYSTEM_UID) {
                if (callerPackage != null && callerPackage in ALLOWED_HOST_PACKAGES) return true
                return uidPackages?.any { it in ALLOWED_HOST_PACKAGES } == true
            }
            val packages = uidPackages?.takeIf { it.isNotEmpty() } ?: return false
            if (callerPackage != null) {
                return callerPackage in ALLOWED_HOST_PACKAGES && callerPackage in packages
            }
            return packages.any { it in ALLOWED_HOST_PACKAGES }
        }

        /** ホストプロセス名を正規化して識別子へ変換する。 */
        internal fun normalizeHostProcess(process: String?, fallbackPackage: String?): String {
            val candidate = process?.takeIf { it.isNotBlank() } ?: fallbackPackage.orEmpty()
            return when (candidate) {
                HookEntry.SETTINGS -> HookEntry.SETTINGS
                HookEntry.SYSTEM_UI -> HookEntry.SYSTEM_UI
                HookEntry.LAUNCHER -> HookEntry.LAUNCHER
                else -> HookEntry.SETTINGS
            }
        }

        private fun hostSuffix(process: String): String = when (process) {
            HookEntry.SETTINGS -> "settings"
            HookEntry.SYSTEM_UI -> "systemui"
            HookEntry.LAUNCHER -> "launcher"
            else -> "settings"
        }

        /** ホスト別のクラッシュ保護ブロック状態キーを返す。 */
        fun guardBlockedKey(process: String): String = "${GUARD_BLOCKED}_${hostSuffix(process)}"

        /** ホスト別のクラッシュ保護ブロック発生ブート番号キーを返す。 */
        fun guardBlockedBootKey(process: String): String = "${GUARD_BLOCKED_BOOT}_${hostSuffix(process)}"

        /** 現在のブートでクラッシュ保護によりブロック中の全ホストを返す。 */
        fun blockedHosts(prefs: SharedPreferences, currentBoot: Int): Set<String> {
            val blocked = linkedSetOf<String>()
            for (host in TRACKED_HOSTS) {
                if (prefs.getBoolean(guardBlockedKey(host), false) &&
                    prefs.getInt(guardBlockedBootKey(host), -1) == currentBoot
                ) {
                    blocked += host
                }
            }
            // 旧バージョンの単一キーが残存している場合の後方互換判定
            if (blocked.isEmpty() &&
                prefs.getBoolean(GUARD_BLOCKED, false) &&
                prefs.getInt(GUARD_BLOCKED_BOOT, -1) == currentBoot
            ) {
                blocked += normalizeHostProcess(prefs.getString(GUARD_BLOCKED_PROCESS, null), null)
            }
            return blocked
        }

        fun bootCount(context: Context): Int {
            val cached = knownBoot
            if (cached >= 0) return cached
            return Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
                .also { if (it >= 0) knownBoot = it }
        }

        /** モジュール更新時の道連れ終了を防ぐため unstable client 経由で ConfigProvider を呼び出す。 */
        private fun callProvider(
            context: Context,
            method: String,
            arg: String? = null,
            extras: Bundle? = null,
        ): Bundle? =
            context.contentResolver.acquireUnstableContentProviderClient(URI)?.use { client ->
                client.call(method, arg, extras)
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

        private val OLD: Uri by lazy { Uri.parse("content://net.ryuya_dev.oneuihometweaks.config/modes") }

        /** 保存の成功を確認してから待機中のホストに通知する。 */
        fun resetCrashGuard(context: Context): Boolean {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            if (!saveGuardReset(prefs, System.currentTimeMillis())) return false
            context.contentResolver.notifyChange(URI, null)
            return true
        }

        internal fun saveGuardReset(prefs: SharedPreferences, now: Long): Boolean = synchronized(guardResetLock) {
            val previous = prefs.all
            val next = maxOf(now, prefs.getLong(GUARD_RESET_EPOCH, 0L) + 1L)
            val edit = prefs.edit()
                .putLong(GUARD_RESET_EPOCH, next)
                .putBoolean(GUARD_BLOCKED, false)
                .remove(GUARD_BLOCKED_PROCESS)
                .remove(GUARD_BLOCKED_BOOT)
            for (host in TRACKED_HOSTS) {
                edit.putBoolean(guardBlockedKey(host), false)
                edit.remove(guardBlockedBootKey(host))
            }
            if (runCatching { edit.commit() }.getOrDefault(false)) return@synchronized true

            // commit が失敗してもメモリ上の値は変わるため、解除対象だけ元へ戻す。
            val restore = prefs.edit()
            val keys = mutableListOf(GUARD_RESET_EPOCH, GUARD_BLOCKED, GUARD_BLOCKED_PROCESS, GUARD_BLOCKED_BOOT)
            for (host in TRACKED_HOSTS) {
                keys += guardBlockedKey(host)
                keys += guardBlockedBootKey(host)
            }
            for (key in keys) {
                when (val value = previous[key]) {
                    is Boolean -> restore.putBoolean(key, value)
                    is Int -> restore.putInt(key, value)
                    is Long -> restore.putLong(key, value)
                    is String -> restore.putString(key, value)
                    else -> restore.remove(key)
                }
            }
            restore.apply()
            false
        }

        /** ホスト側から最新のクラッシュ保護解除エポックを取得する。 */
        fun guardResetEpoch(context: Context): Long = runCatching {
            callProvider(context, METHOD_GUARD_STATE)?.getLong(GUARD_RESET_EPOCH, 0L) ?: 0L
        }.getOrDefault(0L)

        /** ブロック状態に入ったホストプロセスをマネージャーへ通知する。 */
        fun reportGuardBlocked(context: Context, process: String, resetEpoch: Long) {
            runCatching {
                callProvider(
                    context,
                    METHOD_GUARD_BLOCKED,
                    null,
                    Bundle().apply {
                        putString(GUARD_BLOCKED_PROCESS, process)
                        putLong(GUARD_RESET_EPOCH, resetEpoch)
                    },
                )
            }
        }

        /** ホストプロセスが正常起動したことをマネージャーへ通知し、当該ホストのブロック表示のみ解除する。 */
        fun reportHostReady(context: Context, process: String) {
            runCatching {
                callProvider(
                    context,
                    METHOD_GUARD_READY,
                    null,
                    Bundle().apply { putString(GUARD_BLOCKED_PROCESS, process) },
                )
            }
        }

        /** Settings 側の正常起動とモジュール稼働バージョンを報告する。 */
        fun reportSettingsReady(context: Context) {
            runCatching {
                callProvider(
                    context,
                    "ready",
                    null,
                    Bundle().apply { putInt(ACTIVE_VERSION, BuildConfig.VERSION_CODE) },
                )
            }
        }

        fun callDexCache(context: Context, method: String, extras: Bundle): Bundle? =
            runCatching { callProvider(context, method, null, extras) }.getOrNull()

        /** 変更通知ごとに一度だけ取得し、三つのフックで同じ設定を使う。 */
        internal fun readSettings(context: Context): HostSettings? = runCatching {
            val reply = callProvider(context, "read") ?: return null
            HostSettings(
                animation = animationEnabled(context, reply),
                battery = reply.getBoolean(BATTERY_HEALTH_INFO, true),
                services = reply.getBoolean(RUNNING_SERVICES_FIX, true),
            )
        }.getOrNull()

        private fun animationEnabled(context: Context, reply: Bundle): Boolean {
            val resolver = context.contentResolver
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
            return callProvider(context, "migrate", null, Bundle().apply { putBoolean("enabled", migrated) })
                ?.getBoolean("enabled", migrated) ?: migrated
        }
    }
}

internal data class HostSettings(val animation: Boolean, val battery: Boolean, val services: Boolean)

internal object HostStatus {
    fun report(context: Context?, state: String?, detail: String?) {
        if (context != null) HookEntry.log("ANIMATION_EDITOR $state ${detail.orEmpty()}")
    }
}
