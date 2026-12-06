package net.ryuya_dev.galaxysettingstools

import android.content.Context
import android.content.res.Configuration
import android.os.Looper
import net.ryuya_dev.galaxysettingstools.compat.SystemUiDexResolvers

internal class NavigationFragmentReload private constructor() {
    private data class Change(
        val current: Configuration,
        val previous: Configuration,
    )

    private var pending: Change? = null

    fun configurationChanged(previous: Configuration?, current: Configuration) {
        if (previous != null) {
            pending = Change(Configuration(current), Configuration(previous))
        } else if (pending?.let { differentAssets(it.current, current) } == true) {
            pending = null
        }
    }

    private fun hook(app: Context, loader: ClassLoader) {
        val dex = SystemUiDexResolvers.resolveNavigationFragmentReload(app)
        val host = loader.loadClass("com.android.systemui.fragments.FragmentHostManager")
        val hostState = loader.loadClass("com.android.systemui.fragments.FragmentService\$FragmentHostState")
        val callback = loader.loadClass(dex?.callbackClass ?: (hostState.name + "\$\$ExternalSyntheticLambda0"))
        val fragmentHost = hostState.getDeclaredField("mFragmentHostManager").apply { isAccessible = true }
        val changes = host.getDeclaredField("mConfigChanges").apply { isAccessible = true }
        val callbackHost = callback.getDeclaredField(dex?.hostField ?: "f\$0").apply { isAccessible = true }
        val callbackConfiguration = callback.getDeclaredField(dex?.configField ?: "f\$1").apply { isAccessible = true }
        val lastConfiguration = changes.type.getDeclaredField("mLastConfiguration").apply { isAccessible = true }
        val reloadFlags = changes.type.getDeclaredField("mFlags").apply { isAccessible = true }
        val apply = changes.type.getDeclaredMethod("applyNewConfig", Configuration::class.java)
        val run = callback.getDeclaredMethod("run")
        val main = Looper.getMainLooper()

        var configuring: Pair<Any, Change>? = null

        ModernHook.aroundMethod(run) { chain ->
            if (Looper.myLooper() !== main) return@aroundMethod chain.proceed()
            val change = pending ?: return@aroundMethod chain.proceed()
            val next = callbackConfiguration.get(chain.thisObject) as Configuration
            // SystemUI posts a separate Configuration with the same overlay generation.
            if (change.current.diff(next) != 0 || next.diff(change.current) != 0) {
                return@aroundMethod chain.proceed()
            }

            val manager = fragmentHost.get(callbackHost.get(chain.thisObject))
            val outer = configuring
            configuring = changes.get(manager) to change
            try {
                chain.proceed()
            } finally {
                configuring = outer
            }
        }
        ModernHook.aroundMethod(apply) { chain ->
            if (Looper.myLooper() !== main) return@aroundMethod chain.proceed()
            val (owner, change) = configuring ?: return@aroundMethod chain.proceed()
            if (owner !== chain.thisObject) return@aroundMethod chain.proceed()

            val previous = lastConfiguration.get(owner) as Configuration
            val next = chain.args[0] as Configuration
            // The host's snapshot can differ from the controller in fields that never trigger a reload.
            val reloadChanges = previous.diff(next) and reloadFlags.getInt(owner)
            val navigationOnly = reloadChanges == NavigationOverlayAssets.CONFIG_ASSETS_PATHS &&
                !differentAssets(previous, change.previous) && !differentAssets(next, change.current)
            val reload = chain.proceed()
            if (!navigationOnly || reload != true) return@aroundMethod reload

            // Keep the stock configuration snapshot and dispatch to the existing fragments.
            HookEntry.log("NAVIGATION_ONLY_FRAGMENT_RELOAD_SKIPPED")
            false
        }
        ModernHook.deoptimize(run)
    }

    private fun differentAssets(before: Configuration, after: Configuration): Boolean =
        before.diff(after) and NavigationOverlayAssets.CONFIG_ASSETS_PATHS != 0

    companion object {
        fun install(app: Context, loader: ClassLoader): NavigationFragmentReload? = runCatching {
            NavigationFragmentReload().apply { hook(app, loader) }
        }.onFailure {
            HookEntry.log("NAVIGATION_FRAGMENT_RELOAD_UNAVAILABLE " + it.javaClass.simpleName + ": " + it.message)
        }.getOrNull()
    }
}
