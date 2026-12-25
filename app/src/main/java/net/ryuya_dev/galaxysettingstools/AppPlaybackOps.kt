package net.ryuya_dev.galaxysettingstools

import android.annotation.SuppressLint
import android.app.AppOpsManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Process
import android.os.UserHandle
import android.os.UserManager

/** 純正アプリ一覧が示すパッケージ名と UID の組に対してのみ音声再生を操作する。 */
internal class AppPlaybackOps(private val context: Context) {
    private val manager = requireNotNull(context.getSystemService(AppOpsManager::class.java))
    private val users = requireNotNull(context.getSystemService(UserManager::class.java))
    private val currentUser = Process.myUserHandle()
    private val createContextAsUser = Context::class.java.getMethod(
        "createContextAsUser", UserHandle::class.java, Int::class.javaPrimitiveType,
    )
    private val setMode = AppOpsManager::class.java.getMethod(
        "setMode", String::class.java, Int::class.javaPrimitiveType,
        String::class.java, Int::class.javaPrimitiveType,
    )
    private val getPackagesForOps = runCatching {
        AppOpsManager::class.java.getMethod("getPackagesForOps", Array<String>::class.java)
    }.getOrNull()

    private class PackageMethods(type: Class<*>) {
        val name = type.getMethod("getPackageName")
        val uid = type.getMethod("getUid")
        val ops = type.getMethod("getOps")
    }

    private class EntryMethods(type: Class<*>) {
        val op = type.getMethod("getOpStr")
        val mode = type.getMethod("getMode")
    }

    // 一括読取は一覧の直列ワーカーからのみ実行される。
    private val packageMethods = HashMap<Class<*>, PackageMethods>()
    private val entryMethods = HashMap<Class<*>, EntryMethods>()

    fun read(info: ApplicationInfo): Int = read(info.packageName, info.uid)

    fun read(key: AppPlaybackPolicy.Key): Int = read(key.packageName, key.uid)

    private fun read(packageName: String, uid: Int): Int {
        if (Build.VERSION.SDK_INT < 36) throw UnsupportedOperationException("App playback operations require API 36")
        return manager.checkOpRawNoThrow(OP, uid, packageName, null)
    }

    /**
     * `AppOpsManager.getPackagesForOps` を用いて `android:play_audio` の明示設定を 1 回の IPC で一括取得する。
     * API や権限の制約で利用できない場合は null を返し、呼び出し側で個別読み取りへフォールバックする。
     */
    fun readAllOverrides(): Map<AppPlaybackPolicy.Key, Int>? {
        if (Build.VERSION.SDK_INT < 36) return null
        val method = getPackagesForOps ?: return null
        return runCatching {
            val packages = method.invoke(manager, arrayOf(OP)) as? List<*> ?: return@runCatching emptyMap()
            val result = LinkedHashMap<AppPlaybackPolicy.Key, Int>(packages.size)
            for (pkgOps in packages) {
                if (pkgOps == null) continue
                val methods = packageMethods.getOrPut(pkgOps.javaClass) { PackageMethods(pkgOps.javaClass) }
                val packageName = methods.name.invoke(pkgOps) as? String ?: continue
                val uid = methods.uid.invoke(pkgOps) as? Int ?: continue
                val opsList = methods.ops.invoke(pkgOps) as? List<*> ?: continue
                for (opEntry in opsList) {
                    if (opEntry == null) continue
                    val entry = entryMethods.getOrPut(opEntry.javaClass) { EntryMethods(opEntry.javaClass) }
                    val opStr = entry.op.invoke(opEntry) as? String
                    if (opStr == OP) {
                        val mode = entry.mode.invoke(opEntry) as? Int ?: continue
                        result[AppPlaybackPolicy.Key(packageName, uid)] = mode
                        break
                    }
                }
            }
            result
        }.getOrNull()
    }

    @SuppressLint("MissingPermission")
    fun set(key: AppPlaybackPolicy.Key, mode: Int): Int {
        require(mode == AppOpsManager.MODE_ALLOWED || mode == AppOpsManager.MODE_IGNORED)
        val user = UserHandle.getUserHandleForUid(key.uid)
        val profileContext = if (user == currentUser) context else {
            check(user in users.userProfiles && users.isUserUnlocked(user) && !users.isQuietModeEnabled(user))
            (createContextAsUser.invoke(context, user, 0) as Context).also {
                check(it.getSystemService(UserManager::class.java)?.isManagedProfile == true)
            }
        }
        val current = profileContext.packageManager.getApplicationInfo(key.packageName, 0)
        check(current.uid == key.uid)
        if (read(current) != mode) setMode.invoke(manager, OP, current.uid, current.packageName, mode)
        return read(current)
    }

    private companion object {
        const val OP = "android:play_audio"
    }
}
