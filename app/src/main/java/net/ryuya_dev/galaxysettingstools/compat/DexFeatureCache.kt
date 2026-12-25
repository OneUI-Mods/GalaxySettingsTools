package net.ryuya_dev.galaxysettingstools.compat

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.os.Process
import net.ryuya_dev.galaxysettingstools.BuildConfig
import net.ryuya_dev.galaxysettingstools.ConfigProvider
import net.ryuya_dev.galaxysettingstools.HookEntry
import org.luckypray.dexkit.DexKitBridge
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/**
 * 機能ごとに独立した DexKit 解析結果を永続キャッシュするヘルパー。
 * schemaVersion / Build.FINGERPRINT / SDK_INT / ホスト longVersionCode / lastUpdateTime / 全 APK
 * (sourceDir + splitSourceDirs) を世代キーに含め、バッチ IPC で一括取得し、
 * キャッシュヒット時は libdexkit.so をロードせず即座に解決結果を返す。
 */
internal object DexFeatureCache {
    const val METHOD_READ = "dexkit_cache_read"
    const val METHOD_READ_BATCH = "dexkit_cache_read_batch"
    const val METHOD_WRITE = "dexkit_cache_write"
    const val KEY_CACHE_KEY = "dexkit_cache_key"
    const val KEY_CACHE_KEYS = "dexkit_cache_keys"
    const val KEY_ENTRIES = "dexkit_entries"
    const val KEY_HIT = "dexkit_hit"
    const val KEY_STATE = "dexkit_state"
    const val KEY_KEYS = "dexkit_keys"
    const val KEY_VALUES = "dexkit_values"

    internal const val SCHEMA_VERSION = 2
    private const val STATE_READY = "ready"
    private const val STATE_MISSING = "missing"
    private const val PREFS_NAME = "dexkit_feature_cache"
    internal const val MAX_STORED_ENTRIES = 64

    internal data class CachedEntry(
        val state: String,
        val bindings: Map<String, String>,
        val updatedAt: Long = 0L,
    )

    /** 同一起動内で複数機能が初回ミスした場合にのみ DexKitBridge を遅延共有するスコープ。 */
    private class LazyBridge(val apkPath: String, val batchMisses: Set<String>) : AutoCloseable {
        private var bridge: DexKitBridge? = null

        fun obtain(): DexKitBridge {
            bridge?.let { return it }
            loadNative()
            val created = openAndConfigureBridge(
                create = { DexKitBridge.create(apkPath) },
                configure = { it.setThreadNum(2) },
                close = { it.close() },
            )
            bridge = created
            return created
        }

        override fun close() {
            bridge?.close()
            bridge = null
        }
    }

    /** 同じホスト世代では APK のメタデータと機能名ごとの結果を再利用する。 */
    private class Host(
        val packageName: String?,
        val apk: File,
        val version: Long,
        val suffix: String,
    ) {
        val memory = ConcurrentHashMap<String, CachedEntry>()
        fun key(feature: String) = feature + suffix
    }

    @Volatile private var host: Host? = null
    private val activeBridge = ThreadLocal<LazyBridge>()
    @Volatile private var moduleInfo: ApplicationInfo? = null
    @Volatile private var nativeLoaded = false

    /** モジュール自身の APK 情報を登録し、フック先プロセス内でも libdexkit.so をロード可能にする。 */
    fun configureModule(info: ApplicationInfo) {
        clearMemoryCache()
        moduleInfo = info
    }

    /** ブリッジ生成直後の設定 (setThreadNum 等) で例外が発生しても確実に close() するヘルパー。 */
    internal fun <B> openAndConfigureBridge(
        create: () -> B,
        configure: (B) -> Unit,
        close: (B) -> Unit,
    ): B {
        val created = create()
        try {
            configure(created)
            return created
        } catch (error: Throwable) {
            runCatching { close(created) }
            throw error
        }
    }

    /** 同一 APK に対する複数機能の初期化中、キャッシュミス時のみ DexKitBridge を遅延共有する。 */
    private fun withLazyBridge(apk: File, misses: Set<String>, block: () -> Unit) {
        val previous = activeBridge.get()
        val current = LazyBridge(apk.path, misses)
        activeBridge.set(current)
        return try {
            block()
        } finally {
            if (previous == null) activeBridge.remove() else activeBridge.set(previous)
            runCatching { current.close() }
        }
    }

    @Synchronized
    private fun loadNative() {
        if (nativeLoaded) return
        val info = moduleInfo
        if (info == null) {
            System.loadLibrary("dexkit")
        } else {
            val extracted = File(info.nativeLibraryDir, "libdexkit.so")
            if (extracted.isFile) {
                System.load(extracted.absolutePath)
            } else {
                val abis = if (Process.is64Bit()) Build.SUPPORTED_64_BIT_ABIS else Build.SUPPORTED_32_BIT_ABIS
                val entry = ZipFile(info.sourceDir).use { zip ->
                    abis.map { "lib/$it/libdexkit.so" }.firstOrNull { name ->
                        zip.getEntry(name)?.method == ZipEntry.STORED
                    }
                }
                if (entry != null) {
                    System.load("${info.sourceDir}!/$entry")
                } else {
                    System.loadLibrary("dexkit")
                }
            }
        }
        nativeLoaded = true
    }

    /** 対象ホストと全 APK 情報・OS ビルド情報からキャッシュ世代キーを生成する。 */
    internal fun buildKey(
        feature: String,
        schemaVersion: Int,
        moduleVersion: Int,
        sdkInt: Int,
        fingerprint: String,
        hostVersionCode: Long,
        hostLastUpdateTime: Long,
        apkSpecs: List<String>,
    ): String {
        val normalizedApks = apkSpecs.sorted().joinToString(",")
        return "$feature|$schemaVersion|$moduleVersion|$sdkInt|$fingerprint|$hostVersionCode|$hostLastUpdateTime|$normalizedApks"
    }

    private fun cachedHost(context: Context?, apkPath: String?): Host? =
        host?.takeIf { it.apk.path == apkPath && it.packageName == context?.packageName }

    fun hostVersion(context: Context): Long = cachedHost(context, context.applicationInfo.sourceDir)?.version ?: 0L

    private fun prepareHost(context: Context?, apkPath: String?): Host? {
        cachedHost(context, apkPath)?.let { return it }
        if (isMainThread() || apkPath.isNullOrEmpty()) return null
        val apk = File(apkPath)
        if (!apk.isFile || !apk.canRead()) return null
        val pkgInfo = context?.let {
            runCatching { it.packageManager.getPackageInfo(it.packageName, 0) }.getOrNull()
        }
        val hostVersionCode = pkgInfo?.longVersionCode ?: 0L
        val hostLastUpdateTime = pkgInfo?.lastUpdateTime ?: 0L
        val rawPaths = buildList {
            val appInfo = context?.applicationInfo
            if (appInfo != null) {
                appInfo.sourceDir?.takeIf { it.isNotEmpty() }?.let(::add)
                appInfo.splitSourceDirs?.filter { it.isNotEmpty() }?.let(::addAll)
            }
            if (isEmpty()) add(apk.path)
        }.distinct()
        val apkSpecs = rawPaths.map { path ->
            val file = File(path)
            "${file.path}:${file.length()}:${file.lastModified()}"
        }
        val suffix = buildKey(
            feature = "",
            schemaVersion = SCHEMA_VERSION,
            moduleVersion = BuildConfig.VERSION_CODE,
            sdkInt = Build.VERSION.SDK_INT,
            fingerprint = Build.FINGERPRINT.orEmpty(),
            hostVersionCode = hostVersionCode,
            hostLastUpdateTime = hostLastUpdateTime,
            apkSpecs = apkSpecs,
        )
        return Host(context?.packageName, apk, hostVersionCode, suffix).also { host = it }
    }

    /** テストやリセット時にインメモリキャッシュを初期化する。 */
    internal fun clearMemoryCache() {
        host = null
    }

    /** ファイルやパッケージマネージャーへ問い合わせずに準備済みかを判定する。 */
    fun hasAllInMemory(context: Context, apkPath: String?, features: Collection<String>): Boolean {
        val prepared = cachedHost(context, apkPath) ?: return false
        return features.all(prepared.memory::containsKey)
    }

    /** バッチ応答が正常なときだけ、明示的に問い合わせた未登録キーを再照会から除く。 */
    internal fun batchMisses(requested: Collection<String>, loaded: Map<String, CachedEntry>?): Set<String> =
        if (loaded == null) emptySet() else requested.filterTo(hashSetOf()) { it !in loaded }

    fun prepare(context: Context, features: Collection<String>, resolveMissing: (Set<String>) -> Unit) {
        val prepared = prepareHost(context, context.applicationInfo.sourceDir) ?: return
        val requested = features.filterNot(prepared.memory::containsKey).associateWith(prepared::key)
        if (requested.isEmpty()) return
        val loaded = readRemoteBatch(context, requested.values.toList())
        val missing = linkedSetOf<String>()
        for ((feature, key) in requested) {
            val entry = loaded?.get(key)
            if (entry == null) missing += feature else prepared.memory[feature] = entry
        }
        if (missing.isNotEmpty()) {
            withLazyBridge(prepared.apk, batchMisses(requested.values, loaded)) { resolveMissing(missing) }
        }
    }

    /**
     * 機能単位で DexKit 解析を実行（またはキャッシュから復元）する。失敗時は null を返す。
     * メインスレッドからの呼び出し時は同期 DexKit フルスキャンを行わず、キャッシュのみ参照する。
     */
    fun resolve(
        context: Context?,
        apkPath: String?,
        feature: String,
        scan: (DexKitBridge) -> Map<String, String>?,
    ): Map<String, String>? {
        val prepared = prepareHost(context, apkPath) ?: return null
        prepared.memory[feature]?.let { cached ->
            return cached.bindings.takeIf { cached.state == STATE_READY }
        }

        // メインスレッドでは同期 Binder IPC・同期 DexKit スキャンを行わない。
        if (isMainThread()) {
            return null
        }

        val apk = prepared.apk
        val key = prepared.key(feature)
        val shared = activeBridge.get()?.takeIf { it.apkPath == apk.path }
        val persisted = if (shared?.batchMisses?.contains(key) == true) null else context?.let { readRemote(it, key) }
        if (persisted != null) {
            prepared.memory[feature] = persisted
            return persisted.bindings.takeIf { persisted.state == STATE_READY }
        }

        val entry = runCatching {
            val found = if (shared != null) {
                scan(shared.obtain())
            } else {
                loadNative()
                val bridge = openAndConfigureBridge(
                    create = { DexKitBridge.create(apk.path) },
                    configure = { it.setThreadNum(2) },
                    close = { it.close() },
                )
                bridge.use(scan)
            }
            val now = System.currentTimeMillis()
            if (found != null && found.isNotEmpty()) {
                HookEntry.log("DEXKIT_RESOLVED feature=$feature bindings=${found.size}")
                CachedEntry(STATE_READY, found, now)
            } else {
                HookEntry.log("DEXKIT_UNMATCHED feature=$feature apk=${apk.name}")
                CachedEntry(STATE_MISSING, emptyMap(), now)
            }
        }.onFailure { error ->
            HookEntry.log("DEXKIT_FAILED feature=$feature ${error.javaClass.simpleName}: ${error.message}")
        }.getOrNull() ?: return null

        prepared.memory[feature] = entry
        context?.let { writeRemote(it, key, entry) }
        return entry.bindings.takeIf { entry.state == STATE_READY }
    }

    private fun isMainThread(): Boolean = runCatching {
        Looper.myLooper() == Looper.getMainLooper()
    }.getOrDefault(false)

    private fun readRemote(context: Context, key: String): CachedEntry? {
        val reply = ConfigProvider.callDexCache(
            context,
            METHOD_READ,
            Bundle().apply { putString(KEY_CACHE_KEY, key) },
        ) ?: return null
        return decodeBundleEntry(reply)
    }

    private fun readRemoteBatch(context: Context, keys: List<String>): Map<String, CachedEntry>? {
        if (keys.isEmpty()) return emptyMap()
        val reply = ConfigProvider.callDexCache(
            context,
            METHOD_READ_BATCH,
            Bundle().apply { putStringArrayList(KEY_CACHE_KEYS, ArrayList(keys)) },
        ) ?: return null
        val entriesBundle = reply.getBundle(KEY_ENTRIES) ?: return null
        val result = linkedMapOf<String, CachedEntry>()
        for (key in keys) {
            val item = entriesBundle.getBundle(key) ?: continue
            result[key] = decodeBundleEntry(item) ?: return null
        }
        return result
    }

    private fun decodeBundleEntry(reply: Bundle): CachedEntry? {
        if (!reply.getBoolean(KEY_HIT, false)) return null
        val state = reply.getString(KEY_STATE) ?: return null
        val keys = reply.getStringArrayList(KEY_KEYS).orEmpty()
        val values = reply.getStringArrayList(KEY_VALUES).orEmpty()
        if (keys.size != values.size) return null
        val map = LinkedHashMap<String, String>(keys.size)
        for (i in keys.indices) {
            map[keys[i]] = values[i]
        }
        return CachedEntry(state, map)
    }

    private fun writeRemote(context: Context, key: String, entry: CachedEntry) {
        val keys = ArrayList<String>(entry.bindings.size)
        val values = ArrayList<String>(entry.bindings.size)
        for ((k, v) in entry.bindings) {
            keys.add(k)
            values.add(v)
        }
        ConfigProvider.callDexCache(
            context,
            METHOD_WRITE,
            Bundle().apply {
                putString(KEY_CACHE_KEY, key)
                putString(KEY_STATE, entry.state)
                putStringArrayList(KEY_KEYS, keys)
                putStringArrayList(KEY_VALUES, values)
            },
        )
    }

    /** Provider 側：永続キャッシュを単一キーで読み出す。 */
    @Synchronized
    fun readFromStore(context: Context, key: String): Bundle {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return readEntryFromPrefs(prefs.getString(key, null))
    }

    /** Provider 側：永続キャッシュを複数キーまとめて 1 回の IPC 用に読み出す。 */
    @Synchronized
    fun readBatchFromStore(context: Context, cacheKeys: List<String>): Bundle {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val entries = Bundle()
        for (key in cacheKeys) {
            if (key.isEmpty()) continue
            val raw = prefs.getString(key, null) ?: continue
            val item = readEntryFromPrefs(raw)
            if (item.getBoolean(KEY_HIT, false)) {
                entries.putBundle(key, item)
            }
        }
        return Bundle().apply { putBundle(KEY_ENTRIES, entries) }
    }

    private fun readEntryFromPrefs(raw: String?): Bundle {
        val decoded = raw?.let(::decode) ?: return Bundle().apply { putBoolean(KEY_HIT, false) }
        val keys = ArrayList<String>(decoded.bindings.size)
        val values = ArrayList<String>(decoded.bindings.size)
        for ((k, v) in decoded.bindings) {
            keys.add(k)
            values.add(v)
        }
        return Bundle().apply {
            putBoolean(KEY_HIT, true)
            putString(KEY_STATE, decoded.state)
            putStringArrayList(KEY_KEYS, keys)
            putStringArrayList(KEY_VALUES, values)
        }
    }

    /**
     * Provider 側：永続キャッシュへ同期保存 (commit) する。
     * 同一機能の旧世代を除去し、上限超過時は全消去せず最も古いエントリから超過分のみ削除する。
     */
    @Synchronized
    fun writeToStore(context: Context, key: String, state: String, keys: List<String>, values: List<String>) {
        if (keys.size != values.size) return
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val all = prefs.all
        val timestamps = LinkedHashMap<String, Long>(all.size)
        for ((existingKey, rawValue) in all) {
            val updatedAt = (rawValue as? String)?.let(::decode)?.updatedAt ?: 0L
            timestamps[existingKey] = updatedAt
        }
        val toRemove = selectEvictionKeys(timestamps, key, MAX_STORED_ENTRIES)
        val edit = prefs.edit()
        for (obsolete in toRemove) {
            edit.remove(obsolete)
        }
        val map = LinkedHashMap<String, String>(keys.size)
        for (i in keys.indices) {
            map[keys[i]] = values[i]
        }
        edit.putString(key, encode(CachedEntry(state, map, System.currentTimeMillis()))).commit()
    }

    /**
     * 新規キー保存時に削除すべき既存キー一覧を選定する純粋ロジック。
     * 1) 同一機能プレフィックスの旧世代キーを除去
     * 2) それでも上限 (maxEntries) を超える場合のみ更新時刻の古い順に超過分を除去（全消去しない）
     */
    internal fun selectEvictionKeys(
        existingTimestamps: Map<String, Long>,
        incomingKey: String,
        maxEntries: Int = MAX_STORED_ENTRIES,
    ): List<String> {
        val featurePrefix = incomingKey.substringBefore('|') + "|"
        val evicted = linkedSetOf<String>()
        val remaining = mutableListOf<Pair<String, Long>>()

        for ((existingKey, timestamp) in existingTimestamps) {
            if (existingKey == incomingKey) continue
            if (existingKey.startsWith(featurePrefix)) {
                evicted += existingKey
            } else {
                remaining += existingKey to timestamp
            }
        }

        val allowedOther = (maxEntries - 1).coerceAtLeast(0)
        val overflow = remaining.size - allowedOther
        if (overflow > 0) {
            remaining
                .sortedWith(compareBy<Pair<String, Long>> { it.second }.thenBy { it.first })
                .take(overflow)
                .forEach { (staleKey, _) -> evicted += staleKey }
        }
        return evicted.toList()
    }

    internal fun encode(state: String, bindings: Map<String, String>, updatedAt: Long = 0L): String =
        encode(CachedEntry(state, bindings, updatedAt))

    internal fun decodeRaw(raw: String): Pair<String, Map<String, String>>? =
        decode(raw)?.let { it.state to it.bindings }

    internal fun decodeEntry(raw: String): CachedEntry? = decode(raw)

    private fun encode(entry: CachedEntry): String = buildString {
        append(entry.state)
        if (entry.updatedAt > 0L) {
            append('|').append(entry.updatedAt)
        }
        for ((k, v) in entry.bindings) {
            append('\n').append(k).append('=').append(v)
        }
    }

    private fun decode(raw: String): CachedEntry? {
        val lines = raw.split('\n')
        val header = lines.firstOrNull() ?: return null
        val statePart = header.substringBefore('|')
        val state = statePart.takeIf { it == STATE_READY || it == STATE_MISSING } ?: return null
        val updatedAt = if ('|' in header) header.substringAfter('|').toLongOrNull() ?: 0L else 0L
        val bindings = LinkedHashMap<String, String>()
        for (index in 1 until lines.size) {
            val line = lines[index]
            val sep = line.indexOf('=')
            if (sep <= 0) continue
            bindings[line.substring(0, sep)] = line.substring(sep + 1)
        }
        return CachedEntry(state, bindings, updatedAt)
    }
}
