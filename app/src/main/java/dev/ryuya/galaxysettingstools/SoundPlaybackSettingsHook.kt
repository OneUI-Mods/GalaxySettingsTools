package dev.ryuya.galaxysettingstools

import android.app.Activity
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.ViewGroup
import android.view.WindowManager
import dev.ryuya.galaxysettingstools.compat.DexSymbols
import dev.ryuya.galaxysettingstools.compat.compatibleDeclaredMethod
import dev.ryuya.galaxysettingstools.compat.compatibleMethod
import java.lang.ref.WeakReference
import java.lang.reflect.Proxy
import java.util.WeakHashMap

internal class SoundPlaybackSettingsHook {
    private val screens = WeakHashMap<Any, WeakReference<Any>>()
    private val pages = mutableMapOf<Activity, AppPlaybackPage>()
    private var mount: ((Activity, String, Int, Int) -> Unit)? = null
    private var reconnect: ((Any) -> Unit)? = null
    private var remove: ((Any) -> Unit)? = null

    fun install(app: Application, loader: ClassLoader): Boolean = runCatching {
        check(app.checkSelfPermission("android.permission.MANAGE_APP_OPS_MODES") ==
            PackageManager.PERMISSION_GRANTED)
        val sound = DexSymbols.findClass("com.samsung.android.settings.asbase.audio.SoundSettings", loader)
        val preference = DexSymbols.findClass("androidx.preference.Preference", loader)
        val group = DexSymbols.findClass("androidx.preference.PreferenceGroup", loader)
        val click = DexSymbols.findClass("androidx.preference.Preference\$OnPreferenceClickListener", loader)
        val platform = AppPlaybackOps(app)
        val deepPage = ComponentName(app.packageName, SUB_SETTINGS)
        val details = app.packageManager.getActivityInfo(deepPage, 0)
        check(!details.exported && details.processName == app.packageName)
        val content = app.resources.getIdentifier("main_content", "id", app.packageName)
        check(content != 0)
        val owner = DexSymbols.findClass("com.android.settings.SettingsActivity", loader)
        val create = owner.compatibleDeclaredMethod("onCreate", Bundle::class.java)
        mount = mountPage@{ activity, query, position, offset ->
            if (activity.isFinishing || activity.isDestroyed || activity.componentName != deepPage ||
                !activity.intent.getBooleanExtra(KEY, false) || pages.containsKey(activity)
            ) return@mountPage
            val frame = requireNotNull(activity.findViewById<ViewGroup>(content))
            val strings = activity.createPackageContext(BuildConfig.APPLICATION_ID, 0)
            activity.window.setSoftInputMode(
                WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN or
                    WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE,
            )
            val page = AppPlaybackPage(activity, strings, platform, query, position, offset)
            try {
                frame.addView(page.view, ViewGroup.LayoutParams(-1, -1))
                pages[activity] = page
            } catch (error: Exception) {
                page.close()
                throw error
            }
        }
        ModernHook.hookMethod(create, object : ModernHook.Callback() {
            override fun afterHookedMethod(call: ModernHook.Param) {
                if (call.hasThrowable()) return
                val activity = call.thisObject as? Activity ?: return
                val saved = call.args.firstOrNull() as? Bundle
                attachPage(activity, saved?.getString(QUERY).orEmpty(),
                    saved?.getInt(POSITION) ?: 0, saved?.getInt(OFFSET) ?: 0)
            }
        })
        ModernHook.deoptimize(create)
        val lifecycle = object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityResumed(activity: Activity) { pages[activity]?.resume() }
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) { pages[activity]?.stop() }
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {
                val state = pages[activity]?.state() ?: return
                outState.putString(QUERY, state[0] as String)
                outState.putInt(POSITION, state[1] as Int)
                outState.putInt(OFFSET, state[2] as Int)
            }
            override fun onActivityDestroyed(activity: Activity) { pages.remove(activity)?.close() }
        }
        app.registerActivityLifecycleCallbacks(lifecycle)
        ModernHook.onGenerationRetired { app.unregisterActivityLifecycleCallbacks(lifecycle) }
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
                            // SubSettings is private. Its standard toolbar and back stack own this page.
                            activity.startActivity(Intent().setComponent(deepPage)
                                .putExtra(KEY, true)
                                .putExtra(":settings:show_fragment", "androidx.fragment.app.Fragment")
                                .putExtra(":settings:show_fragment_title", strings.getText(R.string.app_playback_title)))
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

    fun readyForHotReload(): Boolean = pages.values.all(AppPlaybackPage::readyForHotReload)

    fun liveState(): List<Any> = screens.keys.map(::WeakReference) +
        pages.map { (activity, page) -> arrayOf(WeakReference(activity), *page.state()) }

    fun reattach(state: Array<*>) {
        for (entry in state) when (entry) {
            is WeakReference<*> -> attach(entry.get())
            is Array<*> -> {
                val activity = (entry.getOrNull(0) as? WeakReference<*>)?.get() as? Activity ?: continue
                attachPage(activity, (entry.getOrNull(1) as? String).orEmpty(),
                    entry.getOrNull(2) as? Int ?: 0, entry.getOrNull(3) as? Int ?: 0)
            }
        }
    }

    private fun attachPage(activity: Activity, query: String, position: Int, offset: Int) {
        runCatching { mount?.invoke(activity, query, position, offset) }
            .onFailure { HookEntry.log("APP_PLAYBACK_PAGE ${it.javaClass.simpleName}: ${it.message}") }
    }

    private fun attach(fragment: Any?) {
        if (fragment == null) return
        runCatching { reconnect?.invoke(fragment) }
            .onFailure { HookEntry.log("APP_PLAYBACK_ATTACH ${it.javaClass.simpleName}") }
    }

    fun close() {
        pages.values.forEach(AppPlaybackPage::close)
        pages.clear()
        mount = null
        for (ref in screens.values) {
            runCatching { ref.get()?.let { remove?.invoke(it) } }
                .onFailure { HookEntry.log("APP_PLAYBACK_RETIRE ${it.javaClass.simpleName}") }
        }
        screens.clear()
        reconnect = null
        remove = null
    }

    private companion object {
        const val SUB_SETTINGS = "com.android.settings.SubSettings"
        const val KEY = "oneui_mods_app_playback"
        const val QUERY = "$KEY.query"
        const val POSITION = "$KEY.position"
        const val OFFSET = "$KEY.offset"
    }
}
