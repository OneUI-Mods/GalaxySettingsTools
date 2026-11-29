package dev.ryuya.galaxysettingstools

import android.content.DialogInterface
import android.os.Looper
import java.util.IdentityHashMap

/** One rebuild per confirmed Apps filter, with a pass-local cache for repeated installer queries. */
internal class StockAppsFilterHooks {
    private class Change(val adapter: Any, var requests: Int = 0)
    private class Pass(val installed: IdentityHashMap<Any, Boolean> = IdentityHashMap(), var hits: Int = 0)

    private val applying = ThreadLocal<Change>()
    private val reading = ThreadLocal<Pass>()

    fun install(loader: ClassLoader) {
        runCatching {
            val screen = loader.loadClass("com.android.settings.applications.manageapplications.ManageApplications")
            val adapter = loader.loadClass(screen.name + "\$ApplicationsAdapter")
            val confirm = loader.loadClass(adapter.name + "\$6")
            val nativeScreen = adapter.getDeclaredField("mManageApplications").apply { isAccessible = true }
            val listType = screen.getDeclaredField("mListType").apply { isAccessible = true }
            val owner = confirm.getDeclaredField("this\$0").apply { isAccessible = true }
            val rebuild = adapter.getDeclaredMethod("rebuild").apply { isAccessible = true }
            val click = confirm.getDeclaredMethod("onClick", DialogInterface::class.java, Int::class.javaPrimitiveType)
            val state = loader.loadClass("com.android.settingslib.applications.ApplicationsState")
            val session = loader.loadClass(state.name + "\$Session")
            val callbacks = session.getDeclaredField("mCallbacks").apply { isAccessible = true }
            val runRebuild = session.getDeclaredMethod("handleRebuildList")
            val installed = state.getDeclaredField("FILTER_INSTALLED_APP_BY_USER").get(null)
            val entry = loader.loadClass(state.name + "\$AppEntry")
            val testInstalled = installed.javaClass.getDeclaredMethod("filterApp", entry)
            fun isAppsList(value: Any?): Boolean =
                value != null && adapter.isInstance(value) && listType.getInt(nativeScreen.get(value)) == 0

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
                    rebuild.invoke(target)
                    log("stock rebuild requests=${change.requests} executed=1")
                }
                result
            }
            ModernHook.aroundMethod(rebuild) { chain ->
                val change = applying.get()
                if (change != null && change.adapter === chain.thisObject) {
                    change.requests++
                    null
                } else chain.proceed()
            }
            ModernHook.aroundMethod(runRebuild) { chain ->
                if (!isAppsList(callbacks.get(chain.thisObject)) || reading.get() != null) {
                    return@aroundMethod chain.proceed()
                }
                val pass = Pass()
                reading.set(pass)
                try {
                    chain.proceed()
                } finally {
                    reading.remove()
                    if (pass.hits != 0) log("installer checks=${pass.installed.size} duplicates skipped=${pass.hits}")
                }
            }
            ModernHook.aroundMethod(testInstalled) { chain ->
                val pass = reading.get()
                val item = chain.args.firstOrNull()
                if (pass == null || chain.thisObject !== installed || item == null) {
                    return@aroundMethod chain.proceed()
                }
                val known = pass.installed[item]
                if (known != null) {
                    pass.hits++
                    known
                } else (chain.proceed() as Boolean).also { pass.installed[item] = it }
            }
            listOf(click, rebuild, runRebuild, testInstalled).forEach(ModernHook::deoptimize)
        }.onFailure { log("unavailable ${it.javaClass.simpleName}: ${it.message}") }
    }

    fun close() {
        applying.remove()
        reading.remove()
    }

    private fun log(message: String) = HookEntry.log("STOCK_APPS_FILTER $message")
}
