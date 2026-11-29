package dev.ryuya.galaxysettingstools

import android.app.Application
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.HotReloadedParam
import io.github.libxposed.api.XposedModuleInterface.HotReloadingParam
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam

class HookEntry : XposedModule() {
    private val main = Handler(Looper.getMainLooper())
    private var startHook: ModernHook.Handle? = null
    private var host: Application? = null
    private var runtime: Runtime? = null

    override fun onModuleLoaded(param: ModuleLoadedParam) {
        if (param.processName != SETTINGS || Build.VERSION.SDK_INT != 37 || Build.DISPLAY != SUPPORTED_BUILD) {
            detach()
            return
        }
        ModernHook.attach(this)
    }

    override fun onPackageReady(param: PackageReadyParam) {
        if (param.packageName != SETTINGS || Application.getProcessName() != SETTINGS ||
            Build.DISPLAY != SUPPORTED_BUILD || startHook != null || host != null
        ) return
        val loader = param.classLoader
        val create = loader.loadClass("com.android.settings.SettingsApplication").getDeclaredMethod("onCreate")
        startHook = ModernHook.hookMethod(create, object : ModernHook.Callback() {
            override fun afterHookedMethod(call: ModernHook.Param) {
                val app = call.thisObject as? Application ?: return
                if (call.hasThrowable() || host != null) return
                startHook?.unhook()
                startHook = null
                host = app
                HostStartupGate.whenUnlocked(app) {
                    runCatching {
                        val guard = CrashGuard.enter(app)
                        if (!guard.blocked()) install(app, loader, guard, emptyArray<Any>(), 90_000)
                        else log("SETTINGS_CRASH_GUARD")
                    }.onFailure { log("SETTINGS_START ${it.javaClass.simpleName}: ${it.message}") }
                }
            }
        })
    }

    private fun install(app: Application, loader: ClassLoader, guard: CrashGuard?, previous: Array<*>, healthDelay: Long) {
        check(app.packageName == SETTINGS && HostStartupGate.unlocked(app))
        val info = app.packageManager.getPackageInfo(app.packageName, 0)
        val scope = SystemUiHookScope { log("SETTINGS_RETIRE ${it.javaClass.simpleName}") }
        val editor = DeveloperAnimationHooks()
        val startup = StockSettingsStartupHooks()
        val sound = SoundPlaybackSettingsHook()
        val filter = StockAppsFilterHooks()
        scope.onRetire(editor::close)
        scope.onRetire(startup::close)
        scope.onRetire(sound::close)
        scope.onRetire(filter::close)
        try {
            SystemUiHookScopes.bind(scope) {
                editor.install(app, loader, info.versionName)
                startup.install(loader, info.longVersionCode)
                sound.install(app, loader)
                filter.install(loader)
                StockCameraCutoutHooks.install(loader)
                StockNavigationModeHooks.install(loader)
            }
            check(SystemUiHookScopes.trySwitch(scope) { it?.close() })
            editor.reattachControllers(previous)
            sound.reattach(previous)
            filter.reattach(previous)
        } catch (failure: Throwable) {
            scope.close()
            throw failure
        }
        val healthAt = if (guard == null) 0 else SystemClock.uptimeMillis() + healthDelay
        runtime = Runtime(loader, editor, startup, sound, filter, healthAt)
        host = app
        if (guard != null) main.postDelayed(guard::healthy, healthDelay)
        // The manager's status does not need to start its provider during Settings' first frame.
        main.post {
            Thread({
                Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
                runCatching {
                    app.contentResolver.call(ConfigProvider.URI, "ready", null,
                        Bundle().apply { putInt(ConfigProvider.ACTIVE_VERSION, BuildConfig.VERSION_CODE) })
                }
            }, "SettingsToolsReady").start()
        }
        log("SETTINGS_HOOKS_READY version=${BuildConfig.VERSION_CODE} pid=${Process.myPid()}")
    }

    override fun onHotReloading(param: HotReloadingParam): Boolean = MainThreadReload.run(main) {
        val active = runtime ?: return@run false
        val app = host ?: return@run false
        if (!active.editor.readyForHotReload() || !active.startup.readyForHotReload() ||
            !active.sound.readyForHotReload() || !active.filter.readyForHotReload()) return@run false
        if (!SystemUiHookScopes.tryRetire {
                val views = (active.editor.liveControllers().asList() + active.sound.liveState() + active.filter.liveState()).toTypedArray()
                param.setSavedInstanceState(arrayOf(app, active.loader, views, active.healthAt))
            }) return@run false
        runtime = null
        host = null
        main.removeCallbacksAndMessages(null)
        true
    }

    override fun onHotReloaded(param: HotReloadedParam) {
        onModuleLoaded(param)
        val previous = param.savedInstanceState as Array<*>
        val app = previous[0] as Application
        val loader = previous[1] as ClassLoader
        val views = previous[2] as Array<*>
        val healthAt = previous[3] as Long
        check(MainThreadReload.run(main) {
            val guard = if (healthAt > 0) CrashGuard.resume(app) else null
            install(app, loader, guard, views, (healthAt - SystemClock.uptimeMillis()).coerceAtLeast(0))
            param.oldHookHandles.forEach { it.unhook() }
            log("ONEUI_MODS_HOT_RELOAD package=${BuildConfig.APPLICATION_ID} version=${BuildConfig.VERSION_CODE} pid=${Process.myPid()}")
            true
        })
    }

    private data class Runtime(
        val loader: ClassLoader,
        val editor: DeveloperAnimationHooks,
        val startup: StockSettingsStartupHooks,
        val sound: SoundPlaybackSettingsHook,
        val filter: StockAppsFilterHooks,
        val healthAt: Long,
    )

    companion object {
        const val SETTINGS = "com.android.settings"
        const val SUPPORTED_BUILD = "CP2A.260605.016.S948QOPU1BZI9"
        fun log(message: String) = ModernHook.log(message)
    }
}
