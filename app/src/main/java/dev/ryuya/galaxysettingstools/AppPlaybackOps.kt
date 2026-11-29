package dev.ryuya.galaxysettingstools

import android.Manifest
import android.annotation.SuppressLint
import android.app.AppOpsManager
import android.app.usage.UsageStats
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Process
import android.os.UserHandle
import java.io.File
import java.text.Collator
import java.util.Calendar
import dev.ryuya.galaxysettingstools.AppPlaybackOptions.Filter
import dev.ryuya.galaxysettingstools.AppPlaybackOptions.Sort

/** Package-level playback only. Use the existing Settings process permissions. */
internal class AppPlaybackOps(private val context: Context) {
    private val manager = requireNotNull(context.getSystemService(AppOpsManager::class.java))
    private val packages = context.packageManager
    private val usage = requireNotNull(context.getSystemService(UsageStatsManager::class.java))
    private val setMode = AppOpsManager::class.java.getMethod(
        "setMode", String::class.java, Int::class.javaPrimitiveType,
        String::class.java, Int::class.javaPrimitiveType,
    )
    private val user = Process.myUserHandle()

    data class App(val info: ApplicationInfo, val label: String, val mode: Int, val time: Long?)

    fun list(options: AppPlaybackOptions): List<App> {
        val homeApps: Set<String> = if (options.showSystem) emptySet() else sequenceOf(Intent.CATEGORY_LAUNCHER, Intent.CATEGORY_HOME)
            .flatMap { category ->
                packages.queryIntentActivities(
                    Intent(Intent.ACTION_MAIN).addCategory(category), PackageManager.MATCH_DISABLED_COMPONENTS,
                ).asSequence()
            }.map { it.activityInfo.packageName }.toHashSet()
        val recent = if (options.sort == Sort.LAST_USED) recentUsage() else emptyMap()
        val collator = Collator.getInstance()
        return packages.getInstalledApplications(0).asSequence()
            .filter { UserHandle.getUserHandleForUid(it.uid) == user }
            .filter { options.showSystem || !it.isSystem() || it.packageName in homeApps }
            .filter { matches(it, options.filter) }
            .map { info ->
                val time = when (options.sort) {
                    Sort.NAME -> null
                    Sort.LAST_USED -> recent[info.packageName]?.lastTimeUsed
                    Sort.LAST_UPDATED -> info.sourceDir?.let { File(it).lastModified() }
                }?.takeIf { it > 0 }
                App(info, info.loadLabel(packages).toString(), read(info), time)
            }
            .sortedWith(compareByDescending<App> { it.time ?: Long.MIN_VALUE }.thenComparator { a, b ->
                val byLabel = collator.compare(a.label, b.label)
                if (byLabel == 0) a.info.packageName.compareTo(b.info.packageName) else byLabel
            }).toList()
    }

    // Lint sees the module manifest. These calls use the host Settings identity and its grant.
    @SuppressLint("MissingPermission")
    private fun recentUsage(): Map<String, UsageStats> {
        if (context.checkSelfPermission(Manifest.permission.PACKAGE_USAGE_STATS) != PackageManager.PERMISSION_GRANTED) {
            throw SecurityException("Settings has no access to app usage")
        }
        val start = Calendar.getInstance().apply { add(Calendar.MONTH, -6) }.timeInMillis
        return usage.queryAndAggregateUsageStats(start, System.currentTimeMillis())
    }

    private fun matches(info: ApplicationInfo, filter: Filter): Boolean = when (filter) {
        Filter.ALL -> true
        Filter.ENABLED -> info.enabled
        Filter.DISABLED -> !info.enabled
        Filter.INSTALLED -> !info.isSystem() && runCatching {
            val source = packages.getInstallSourceInfo(info.packageName)
            source.installingPackageName != null || source.originatingPackageName != null
        }.getOrDefault(false)
    }

    private fun ApplicationInfo.isSystem(): Boolean = flags and ApplicationInfo.FLAG_SYSTEM != 0

    fun read(info: ApplicationInfo): Int =
        manager.checkOpRawNoThrow(OP, info.uid, info.packageName, null)

    fun set(app: App, mode: Int): Int {
        require(mode == AppOpsManager.MODE_ALLOWED || mode == AppOpsManager.MODE_IGNORED)
        val current = packages.getApplicationInfo(app.info.packageName, 0)
        check(current.uid == app.info.uid && UserHandle.getUserHandleForUid(current.uid) == user)
        if (read(current) != mode) setMode.invoke(manager, OP, current.uid, current.packageName, mode)
        return read(current)
    }

    private companion object {
        const val OP = "android:play_audio"
    }
}
