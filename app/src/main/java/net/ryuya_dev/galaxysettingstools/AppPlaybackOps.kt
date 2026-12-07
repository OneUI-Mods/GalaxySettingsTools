package net.ryuya_dev.galaxysettingstools

import android.annotation.SuppressLint
import android.app.AppOpsManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Process
import android.os.UserHandle
import android.os.UserManager

/** PLAY_AUDIO belongs to the exact (package, UID) supplied by the stock Apps list. */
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

    fun read(info: ApplicationInfo): Int {
        if (Build.VERSION.SDK_INT < 36) throw UnsupportedOperationException("App playback operations require API 36")
        return manager.checkOpRawNoThrow(OP, info.uid, info.packageName, null)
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
                val pkgClass = pkgOps.javaClass
                val packageName = pkgClass.getMethod("getPackageName").invoke(pkgOps) as? String ?: continue
                val uid = pkgClass.getMethod("getUid").invoke(pkgOps) as? Int ?: continue
                val opsList = pkgClass.getMethod("getOps").invoke(pkgOps) as? List<*> ?: continue
                for (opEntry in opsList) {
                    if (opEntry == null) continue
                    val entryClass = opEntry.javaClass
                    val opStr = entryClass.getMethod("getOpStr").invoke(opEntry) as? String
                    if (opStr == OP) {
                        val mode = entryClass.getMethod("getMode").invoke(opEntry) as? Int ?: continue
                        result[AppPlaybackPolicy.Key(packageName, uid)] = mode
                        break
                    }
                }
            }
            result
        }.getOrNull()
    }

    @SuppressLint("MissingPermission")
    fun set(info: ApplicationInfo, mode: Int): Int {
        require(mode == AppOpsManager.MODE_ALLOWED || mode == AppOpsManager.MODE_IGNORED)
        val user = UserHandle.getUserHandleForUid(info.uid)
        val profileContext = if (user == currentUser) context else {
            check(user in users.userProfiles && users.isUserUnlocked(user) && !users.isQuietModeEnabled(user))
            (createContextAsUser.invoke(context, user, 0) as Context).also {
                check(it.getSystemService(UserManager::class.java)?.isManagedProfile == true)
            }
        }
        val current = profileContext.packageManager.getApplicationInfo(info.packageName, 0)
        check(current.uid == info.uid)
        if (read(current) != mode) setMode.invoke(manager, OP, current.uid, current.packageName, mode)
        return read(current)
    }

    private companion object {
        const val OP = "android:play_audio"
    }
}
