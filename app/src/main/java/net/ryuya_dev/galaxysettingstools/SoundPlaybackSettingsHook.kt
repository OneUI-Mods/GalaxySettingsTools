package net.ryuya_dev.galaxysettingstools

import android.app.Activity
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.widget.Toast
import dev.ryuya.xposedkit.snapshotKeys
import dev.ryuya.xposedkit.snapshotValues
import net.ryuya_dev.galaxysettingstools.compat.DexSymbols
import net.ryuya_dev.galaxysettingstools.compat.SettingsDexResolvers
import net.ryuya_dev.galaxysettingstools.compat.compatibleDeclaredMethod
import net.ryuya_dev.galaxysettingstools.compat.compatibleMethod
import java.lang.ref.WeakReference
import java.lang.reflect.Proxy
import java.util.WeakHashMap

/**
 * サウンド設定画面へ「アプリ別の音声再生」エントリを安定注入するフック。
 * onResume に加え、DashboardFragment の再生成・非同期タイル更新後も必ず再注入する。
 */
internal class SoundPlaybackSettingsHook {
    private val containers = WeakHashMap<Any, WeakReference<Any>>()
    private var playback: NativeAppPlaybackList? = null
    private var buildPlayback: (() -> NativeAppPlaybackList)? = null
    private var reconnect: ((Any) -> Unit)? = null
    private var remove: ((Any) -> Unit)? = null

    fun install(app: Application, loader: ClassLoader): Boolean = runCatching {
        val resolved = SettingsDexResolvers.resolveSoundPlaybackSettings(app)
        val sound = DexSymbols.findClass(
            resolved?.soundSettingsClass ?: "com.samsung.android.settings.asbase.audio.SoundSettings",
            loader,
        )
        val dashboard = DexSymbols.findClass(
            resolved?.dashboardFragmentClass ?: "com.android.settings.dashboard.DashboardFragment",
            loader,
        )
        val settings = DexSymbols.findClass(
            resolved?.settingsActivityClass ?: "com.android.settings.SettingsActivity",
            loader,
        )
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
        // プロセス再生成後も非公開アクティビティの復元をカバーする。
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
        val addPreference = group.compatibleMethod("addPreference", preference)
        val removePreference = group.compatibleMethod("removePreference", preference)
        val constructor = preference.getConstructor(Context::class.java)
        val setKey = preference.compatibleMethod("setKey", String::class.java)
        val setTitle = preference.compatibleMethod("setTitle", CharSequence::class.java)
        val setSummary = preference.compatibleMethod("setSummary", CharSequence::class.java)
        val getOrder = preference.compatibleMethod("getOrder")
        val setOrder = preference.compatibleMethod("setOrder", Int::class.javaPrimitiveType)
        val setPersistent = preference.compatibleMethod("setPersistent", Boolean::class.javaPrimitiveType)
        val setVisible = runCatching {
            preference.compatibleMethod("setVisible", Boolean::class.javaPrimitiveType)
        }.getOrNull()
        val getParent = runCatching { preference.compatibleMethod("getParent") }.getOrNull()
        val listen = preference.compatibleMethod("setOnPreferenceClickListener", click)

        remove = { container -> find.invoke(container, KEY)?.let { removePreference.invoke(container, it) } }
        reconnect = attach@{ fragment ->
            if (!sound.isInstance(fragment)) return@attach
            val activity = getActivity.invoke(fragment) as? Activity ?: return@attach
            if (activity.isFinishing || activity.isDestroyed) return@attach
            val screen = getScreen.invoke(fragment) ?: return@attach
            val existing = find.invoke(screen, KEY)
            if (existing != null) {
                setVisible?.invoke(existing, true)
                val existingParent = runCatching { getParent?.invoke(existing) }.getOrNull()
                    ?.takeIf { group.isInstance(it) } ?: screen
                containers[fragment] = WeakReference(existingParent)
                return@attach
            }
            val strings = activity.createPackageContext(BuildConfig.APPLICATION_ID, 0)
            val item = constructor.newInstance(activity)
            setKey.invoke(item, KEY)
            setTitle.invoke(item, strings.getText(R.string.app_playback_title))
            setSummary.invoke(item, strings.getText(R.string.app_playback_summary))
            setPersistent.invoke(item, false)
            setVisible?.invoke(item, true)
            val anchor = find.invoke(screen, "multi_sound") ?: find.invoke(screen, "sound_effect")
            val targetGroup = anchor?.let { runCatching { getParent?.invoke(it) }.getOrNull() }
                ?.takeIf { group.isInstance(it) } ?: screen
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
            check(addPreference.invoke(targetGroup, item) == true)
            containers[fragment] = WeakReference(targetGroup)
        }

        // onResume だけでなく DashboardFragment の全画面再構築・非同期タイル更新後も再注入する。
        val attachTargets = buildList {
            this.add(sound.compatibleDeclaredMethod("onResume"))
            runCatching {
                dashboard.compatibleDeclaredMethod("onCreatePreferences", Bundle::class.java, String::class.java)
            }.getOrNull()?.let { this.add(it) }
            runCatching {
                dashboard.compatibleDeclaredMethod("refreshAllPreferences", String::class.java)
            }.getOrNull()?.let { this.add(it) }
            runCatching {
                dashboard.compatibleDeclaredMethod("refreshDashboardTiles", String::class.java)
            }.getOrNull()?.let { this.add(it) }
        }
        val attachCallback = object : ModernHook.Callback() {
            override fun afterHookedMethod(call: ModernHook.Param) {
                if (!call.hasThrowable()) attach(call.thisObject)
            }
        }
        for (target in attachTargets) {
            ModernHook.hookMethod(target, attachCallback)
            ModernHook.deoptimize(target)
        }
        HookEntry.log("APP_PLAYBACK_SETTINGS_READY hooks=${attachTargets.size}")
    }.onFailure { HookEntry.log("APP_PLAYBACK_SETTINGS ${it.javaClass.simpleName}: ${it.message}") }.isSuccess

    fun readyForHotReload(): Boolean = playback?.readyForHotReload() != false

    fun liveState(): List<Any> = containers.snapshotKeys().map(::WeakReference) + playback?.liveState().orEmpty()

    fun reattach(state: Array<*>) {
        for (entry in state) when (entry) {
            is WeakReference<*> -> {
                val live = entry.get()
                attach(live)
                if (live?.javaClass?.name == NativeAppPlaybackList.ADAPTER) ensurePlayback()?.reattach(live)
            }
            // 旧バージョンで保持していたアクティビティ参照からの移行処理。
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
            .onFailure { HookEntry.log("APP_PLAYBACK_ATTACH ${it.javaClass.simpleName}: ${it.message}") }
    }

    fun close() {
        playback?.close()
        playback = null
        buildPlayback = null
        for (ref in containers.snapshotValues()) {
            runCatching { ref.get()?.let { remove?.invoke(it) } }
                .onFailure { HookEntry.log("APP_PLAYBACK_RETIRE ${it.javaClass.simpleName}") }
        }
        containers.clear()
        reconnect = null
        remove = null
    }

    private companion object {
        const val KEY = NativeAppPlaybackList.KEY
    }
}
