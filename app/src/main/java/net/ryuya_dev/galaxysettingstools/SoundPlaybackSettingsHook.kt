package net.ryuya_dev.galaxysettingstools

import android.app.Activity
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.widget.Toast
import net.ryuya_dev.galaxysettingstools.compat.DexSymbols
import net.ryuya_dev.galaxysettingstools.compat.compatibleDeclaredMethod
import net.ryuya_dev.galaxysettingstools.compat.compatibleMethod
import java.lang.ref.WeakReference
import java.lang.reflect.Proxy
import java.util.WeakHashMap

internal class SoundPlaybackSettingsHook {
    private val screens = WeakHashMap<Any, WeakReference<Any>>()
    private var playback: NativeAppPlaybackList? = null
    private var buildPlayback: (() -> NativeAppPlaybackList)? = null
    private var reconnect: ((Any) -> Unit)? = null
    private var remove: ((Any) -> Unit)? = null

    fun install(app: Application, loader: ClassLoader): Boolean = runCatching {
        val sound = DexSymbols.findClass("com.samsung.android.settings.asbase.audio.SoundSettings", loader)
        val preference = DexSymbols.findClass("androidx.preference.Preference", loader)
        val group = DexSymbols.findClass("androidx.preference.PreferenceGroup", loader)
        val click = DexSymbols.findClass("androidx.preference.Preference\$OnPreferenceClickListener", loader)
        val deepPage = ComponentName(app.packageName, NativeAppPlaybackList.SUB_SETTINGS)
        val scope = checkNotNull(SystemUiHookScopes.bound())
        fun isAudioPage(activity: Activity?) =
            activity != null && activity.componentName == deepPage && NativeAppPlaybackList.isAudioIntent(activity.intent)
        buildPlayback = {
            check(app.checkSelfPermission("android.permission.MANAGE_APP_OPS_MODES") == PackageManager.PERMISSION_GRANTED)
            val details = app.packageManager.getActivityInfo(deepPage, 0)
            check(!details.exported && details.processName == app.packageName)
            val native = NativeAppPlaybackList(app, ::isAudioPage)
            try {
                SystemUiHookScopes.bind(scope) { native.install(loader) }
                native
            } catch (error: Exception) {
                native.close()
                throw error
            }
        }
        // Also cover Android restoring the private activity after a process death.
        val settings = loader.loadClass("com.android.settings.SettingsActivity")
        val create = settings.compatibleDeclaredMethod("onCreate", Bundle::class.java)
        ModernHook.hookMethod(create, object : ModernHook.Callback() {
            override fun beforeHookedMethod(call: ModernHook.Param) {
                val activity = call.thisObject as? Activity ?: return
                if (isAudioPage(activity) && ensurePlayback() == null) activity.finish()
            }
        })
        ModernHook.deoptimize(create)
        val getActivity = sound.compatibleMethod("getActivity")
        val getScreen = sound.compatibleMethod("getPreferenceScreen")
        val find = group.compatibleMethod("findPreference", CharSequence::class.java)
        val add = group.compatibleMethod("addPreference", preference)
        val removePreference = group.compatibleMethod("removePreference", preference)
        val constructor = preference.getConstructor(Context::class.java)
        val setKey = preference.compatibleMethod("setKey", String::class.java)
        val setTitle = preference.compatibleMethod("setTitle", CharSequence::class.java)
        val setSummary = preference.compatibleMethod("setSummary", CharSequence::class.java)
        val getOrder = preference.compatibleMethod("getOrder")
        val setOrder = preference.compatibleMethod("setOrder", Int::class.javaPrimitiveType)
        val setPersistent = preference.compatibleMethod("setPersistent", Boolean::class.javaPrimitiveType)
        val listen = preference.compatibleMethod("setOnPreferenceClickListener", click)

        remove = { screen -> find.invoke(screen, KEY)?.let { removePreference.invoke(screen, it) } }
        reconnect = attach@{ fragment ->
            if (!sound.isInstance(fragment)) return@attach
            val activity = getActivity.invoke(fragment) as? Activity ?: return@attach
            val screen = getScreen.invoke(fragment) ?: return@attach
            if (find.invoke(screen, KEY) != null) return@attach
            val strings = activity.createPackageContext(BuildConfig.APPLICATION_ID, 0)
            val item = constructor.newInstance(activity)
            setKey.invoke(item, KEY)
            setTitle.invoke(item, strings.getText(R.string.app_playback_title))
            setSummary.invoke(item, strings.getText(R.string.app_playback_summary))
            setPersistent.invoke(item, false)
            val anchor = find.invoke(screen, "multi_sound") ?: find.invoke(screen, "sound_effect")
            val order = anchor?.let { getOrder.invoke(it) as Int }
            if (order != null && order < Int.MAX_VALUE) setOrder.invoke(item, order + 1)
            val listener = Proxy.newProxyInstance(click.classLoader, arrayOf(click)) { proxy, method, args ->
                when (method.name) {
                    "onPreferenceClick" -> {
                        runCatching {
                            openPage(activity, strings)
                        }.onFailure { HookEntry.log("APP_PLAYBACK_NAVIGATE ${it.javaClass.simpleName}") }
                        true
                    }
                    "toString" -> KEY
                    "hashCode" -> System.identityHashCode(proxy)
                    "equals" -> proxy === args?.firstOrNull()
                    else -> null
                }
            }
            listen.invoke(item, listener)
            check(add.invoke(screen, item) == true)
            screens[fragment] = WeakReference(screen)
        }
        val resume = sound.compatibleDeclaredMethod("onResume")
        ModernHook.hookMethod(resume, object : ModernHook.Callback() {
            override fun afterHookedMethod(call: ModernHook.Param) {
                if (!call.hasThrowable()) attach(call.thisObject)
            }
        })
        ModernHook.deoptimize(resume)
    }.onFailure { HookEntry.log("APP_PLAYBACK_SETTINGS ${it.javaClass.simpleName}") }.isSuccess

    fun readyForHotReload(): Boolean = playback?.readyForHotReload() != false

    fun liveState(): List<Any> = screens.keys.map(::WeakReference) + playback?.liveState().orEmpty()

    fun reattach(state: Array<*>) {
        for (entry in state) when (entry) {
            is WeakReference<*> -> {
                val live = entry.get()
                attach(live)
                if (live?.javaClass?.name == NativeAppPlaybackList.ADAPTER) ensurePlayback()?.reattach(live)
            }
            // Versions before the native list stored the host activity and scroll state here.
            is Array<*> -> {
                val old = (entry.firstOrNull() as? WeakReference<*>)?.get() as? Activity ?: continue
                if (old.isFinishing || old.isDestroyed) continue
                runCatching {
                    if (openPage(old, old.createPackageContext(BuildConfig.APPLICATION_ID, 0))) old.finish()
                }.onFailure { HookEntry.log("APP_PLAYBACK_MIGRATE ${it.javaClass.simpleName}") }
            }
        }
    }

    private fun ensurePlayback(): NativeAppPlaybackList? {
        playback?.let { return it }
        val install = buildPlayback ?: return null
        return runCatching(install).onSuccess {
            playback = it
            HookEntry.log("APP_PLAYBACK_NATIVE_READY")
        }.onFailure {
            HookEntry.log("APP_PLAYBACK_NATIVE_UNAVAILABLE ${it.javaClass.simpleName}: ${it.message}")
        }.getOrNull()
    }

    private fun openPage(activity: Activity, strings: Context): Boolean {
        if (ensurePlayback() == null) {
            Toast.makeText(activity, strings.getText(R.string.app_playback_failed), Toast.LENGTH_SHORT).show()
            return false
        }
        activity.startActivity(Intent().setClassName(activity.packageName, NativeAppPlaybackList.SUB_SETTINGS)
            .putExtra(KEY, true)
            .putExtra(NativeAppPlaybackList.SHOW_FRAGMENT, NativeAppPlaybackList.PROFILE_FRAGMENT)
            .putExtra(":settings:show_fragment_title", strings.getText(R.string.app_playback_title)))
        return true
    }

    private fun attach(fragment: Any?) {
        if (fragment == null) return
        runCatching { reconnect?.invoke(fragment) }
            .onFailure { HookEntry.log("APP_PLAYBACK_ATTACH ${it.javaClass.simpleName}") }
    }

    fun close() {
        playback?.close()
        playback = null
        buildPlayback = null
        for (ref in screens.values) {
            runCatching { ref.get()?.let { remove?.invoke(it) } }
                .onFailure { HookEntry.log("APP_PLAYBACK_RETIRE ${it.javaClass.simpleName}") }
        }
        screens.clear()
        reconnect = null
        remove = null
    }

    private companion object {
        const val KEY = NativeAppPlaybackList.KEY
    }
}
