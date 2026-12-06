package net.ryuya_dev.galaxysettingstools

import android.app.Application
import android.content.DialogInterface
import android.os.Looper
import net.ryuya_dev.galaxysettingstools.compat.SettingsDexResolvers
import java.lang.reflect.Field

/** Coalesces list rebuilds and removes a repeated installer predicate in the stock Apps screen. */
internal class StockAppsFilterHooks {
    private class Change(val adapter: Any, var requests: Int = 0)

    private class InstallerFilter(
        val selected: Field,
        val predicate: Field,
        val composite: Field,
        val kind: Field,
        val first: Field,
        val second: Field,
        val installed: Any,
    ) {
        fun withoutDuplicate(adapter: Any, original: Any?): Any? {
            if (original == null || !kind.declaringClass.isInstance(original) || kind.getInt(original) == 0) return null
            val filter = selected.get(adapter) ?: return null
            if (predicate.get(filter) !== installed || first.get(original) !== installed) return null
            return second.get(original)?.takeIf { predicate.type.isInstance(it) }
        }
    }

    private val applying = ThreadLocal<Change>()
    private var storage: StockAppsStorage? = null

    fun install(app: Application, loader: ClassLoader, optimizeStorage: Boolean) {
        runCatching {
            val dex = SettingsDexResolvers.resolveStockAppsFilter(app)
            val screen = loader.loadClass("com.android.settings.applications.manageapplications.ManageApplications")
            val adapter = loader.loadClass(screen.name + "\$ApplicationsAdapter")
            if (optimizeStorage) storage = runCatching {
                SettingsFeatureContracts.storageDeferral(loader)
                StockAppsStorage(loader, screen, adapter).also(StockAppsStorage::install)
            }.onFailure { log("storage scan deferral unavailable: ${it.javaClass.simpleName}") }.getOrNull()

            SettingsFeatureContracts.appsFilter(loader)
            val confirm = SettingsFeatureContracts.appsFilterConfirmation(loader, adapter, dex?.filterConfirmClass)
            val nativeScreen = adapter.field("mManageApplications")
            val listType = screen.field("mListType")
            val owner = confirm.field("this\$0")
            val rebuild = adapter.getDeclaredMethod("rebuild").apply { isAccessible = true }
            val click = confirm.getDeclaredMethod("onClick", DialogInterface::class.java, Int::class.javaPrimitiveType)
            val installer = runCatching {
                val compositeName = SettingsFeatureContracts.installerFilter(loader, dex?.compositeFilterClass)
                val state = loader.loadClass("com.android.settingslib.applications.ApplicationsState")
                val pair = loader.loadClass(compositeName)
                val selected = adapter.field("mAppFilter")
                InstallerFilter(
                    selected,
                    selected.type.field("mFilter"),
                    adapter.field("mCompositeFilter"),
                    pair.field("\$r8\$classId"),
                    pair.field("mUnknownSourcePackageInfos"),
                    pair.field("mUnknownSourcePackageNames"),
                    state.getDeclaredField("FILTER_INSTALLED_APP_BY_USER").get(null),
                )
            }.onFailure { log("installer filter unavailable ${it.javaClass.simpleName}: ${it.message}") }.getOrNull()

            fun isAppsList(value: Any): Boolean = listType.getInt(nativeScreen.get(value)) == 0

            ModernHook.aroundMethod(click) { chain ->
                val target = owner.get(chain.thisObject) ?: return@aroundMethod chain.proceed()
                if (!isAppsList(target) || Looper.myLooper() != Looper.getMainLooper() || applying.get() != null) {
                    return@aroundMethod chain.proceed()
                }
                val change = Change(target)
                applying.set(change)
                val result = try {
                    chain.proceed()
                } finally {
                    applying.remove()
                }
                if (change.requests > 0) {
                    storage?.onUserSelection(target)
                    rebuild.invoke(target)
                    log("stock rebuild requests=${change.requests} executed=1")
                }
                result
            }
            ModernHook.aroundMethod(rebuild) { chain ->
                val target = chain.thisObject ?: return@aroundMethod chain.proceed()
                val change = applying.get()
                if (change?.adapter === target) {
                    change.requests++
                    return@aroundMethod null
                }
                if (Looper.myLooper() != Looper.getMainLooper() || !isAppsList(target)) {
                    return@aroundMethod chain.proceed()
                }
                storage?.beforeRebuild(target)
                if (installer == null) return@aroundMethod chain.proceed()

                // rebuild() builds the filter synchronously and captures it in the worker's task.
                // Use the same predicates in the same order with one installer lookup per app.
                val original = installer.composite.get(target)
                val simplified = installer.withoutDuplicate(target, original) ?: return@aroundMethod chain.proceed()
                installer.composite.set(target, simplified)
                try {
                    chain.proceed().also { log("removed repeated installer predicate") }
                } finally {
                    installer.composite.set(target, original)
                }
            }
            listOf(click, rebuild).forEach(ModernHook::deoptimize)
        }.onFailure { log("unavailable ${it.javaClass.simpleName}: ${it.message}") }
    }

    fun readyForHotReload(): Boolean = storage?.readyForHotReload() != false

    fun liveState(): List<Any> = storage?.liveState().orEmpty()

    fun reattach(previous: Array<*>) {
        storage?.reattach(previous)
    }

    fun close() {
        applying.remove()
        storage?.close()
        storage = null
    }

    private fun Class<*>.field(name: String): Field = getDeclaredField(name).apply { isAccessible = true }

    private fun log(message: String) = HookEntry.log("STOCK_APPS_FILTER $message")
}
