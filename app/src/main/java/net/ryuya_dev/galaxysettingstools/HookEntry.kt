package net.ryuya_dev.galaxysettingstools

import android.app.Application
import android.database.ContentObserver
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.os.UserHandle
import dev.ryuya.xposedkit.CancelHandle
import dev.ryuya.xposedkit.PendingOldHooks
import dev.ryuya.xposedkit.ProcessGuards
import dev.ryuya.xposedkit.UnlockGate
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.HotReloadedParam
import io.github.libxposed.api.XposedModuleInterface.HotReloadingParam
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam
import net.ryuya_dev.galaxysettingstools.compat.DexFeatureCache
import net.ryuya_dev.galaxysettingstools.compat.SettingsDexResolvers
import net.ryuya_dev.galaxysettingstools.compat.SystemUiDexResolvers
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

class HookEntry : XposedModule() {
    private val main = Handler(Looper.getMainLooper())
    private val startGeneration = AtomicLong(0L)
    private var startHook: ModernHook.Handle? = null
    private var unlockHandle: CancelHandle? = null
    private val pendingOldHooks = PendingOldHooks { log("OLD_HOOK_UNHOOK ${it.javaClass.simpleName}") }
    private var host: Application? = null
    private val attemptLock = ReentrantLock()
    private val worker = ThreadPoolExecutor(
        1, 1, 2L, TimeUnit.SECONDS, LinkedBlockingQueue(),
    ) { task ->
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            task.run()
        }, "SettingsToolsHost")
    }.apply { allowCoreThreadTimeOut(true) }
    @Volatile private var preparing: Preparation? = null

    private class Preparation(
        val loader: ClassLoader,
        val generation: Long,
        val reloading: Boolean,
        var state: ReloadState,
    )

    private var guardResetObserver: ContentObserver? = null
    private var runtime: Runtime? = null
    private var auxiliary: AuxiliaryRuntime? = null

    override fun onModuleLoaded(param: ModuleLoadedParam) {
        if (!canAttach(param.processName)) {
            detach()
            return
        }
        ModernHook.attach(this)
        DexFeatureCache.configureModule(moduleApplicationInfo)
    }

    override fun onPackageReady(param: PackageReadyParam) {
        val process = Application.getProcessName()
        val eligible = ProcessGuards.isEligibleAppProcess(
            packageName = param.packageName,
            processName = process,
            isFirstPackage = param.isFirstPackage,
            requireMainProcess = true,
        )
        if (!eligible || !canAttach(process) || startHook != null || host != null) return
        val appClass = applicationClass(process) ?: return
        val loader = param.classLoader
        val create = runCatching {
            loader.loadClass(appClass).getDeclaredMethod("onCreate").also {
                check(it.returnType == Void.TYPE)
            }
        }.onFailure { log("HOST_CONTRACT_MISSING process=$process ${it.javaClass.simpleName}") }
            .getOrNull() ?: return
        startHook = ModernHook.hookMethod(create, object : ModernHook.Callback() {
            override fun afterHookedMethod(call: ModernHook.Param) {
                val app = call.thisObject as? Application ?: return
                if (call.hasThrowable() || host != null) return
                startHook?.unhook()
                startHook = null
                host = app
                startHostWhenUnlocked(app, Preparation(loader, startGeneration.get(), false, ReloadState()))
            }
        })
    }

    private fun startHostWhenUnlocked(app: Application, pending: Preparation) {
        preparing = pending
        unlockHandle?.cancel()
        unlockHandle = UnlockGate.whenUnlocked(app) {
            if (!current(pending)) return@whenUnlocked
            unlockHandle = null
            worker.execute {
                runCatching {
                    if (!current(pending)) return@execute
                    val state = pending.state
                    val guard = if (state.attemptRecorded) {
                        if (state.healthAt == 0L) null else CrashGuard.resume(app)
                    } else {
                        val epoch = ConfigProvider.guardResetEpoch(app)
                        recordAttempt(app, pending, epoch) ?: return@execute
                    }
                    if (guard?.blocked() == true) {
                        main.post { if (current(pending)) enterBlockedState(app, pending, guard.resetEpoch) }
                    } else {
                        prepareAndInstall(app, pending, guard)
                    }
                }.onFailure { log("HOST_START process=${app.packageName} ${it.javaClass.simpleName}: ${it.message}") }
            }
        }
    }

    private fun current(pending: Preparation) =
        startGeneration.get() == pending.generation && preparing === pending

    // 記録の確定と引き継ぎ用フラグの更新を不可分にする。メイン側は待たずに更新を見送れる。
    private fun recordAttempt(app: Application, pending: Preparation, epoch: Long): CrashGuard? =
        attemptLock.withLock {
            if (!current(pending) || pending.state.attemptRecorded) return null
            val guard = CrashGuard.enter(app, epoch)
            if (!guard.blocked()) {
                pending.state = ReloadState(pending.state.views, pending.state.healthAt, attemptRecorded = true)
            }
            guard
        }

    /** ワーカーで解析と初期設定の取得を済ませ、同一世代だけが画面に再接続する。 */
    private fun prepareAndInstall(app: Application, pending: Preparation, guard: CrashGuard?) {
        if (!current(pending)) return
        runCatching {
            if (!isHostDexPrepared(app)) prepareHostDexFeatures(app)
        }.onFailure { log("HOST_DEX_PREPARE ${it.javaClass.simpleName}") }
        if (!current(pending)) return
        val config = if (app.packageName == SETTINGS) ConfigProvider.readSettings(app) else null
        main.post {
            if (!current(pending) || host !== app) return@post
            val state = pending.state
            val healthAt = when {
                guard == null -> 0L
                state.healthAt > 0L -> state.healthAt
                else -> SystemClock.uptimeMillis() + HEALTH_DELAY_MS
            }
            runCatching {
                clearBlockedState(app)
                when (app.packageName) {
                    SETTINGS -> installSettings(app, pending.loader, state.views, healthAt, config)
                    SYSTEM_UI, LAUNCHER -> installAuxiliary(app, pending.loader, healthAt)
                }
                preparing = null
                if (guard != null) scheduleHealth(guard, healthAt, pending.generation)
                main.post ready@{
                    if (startGeneration.get() != pending.generation) return@ready
                    worker.execute {
                        if (startGeneration.get() == pending.generation) {
                            if (app.packageName == SETTINGS) ConfigProvider.reportSettingsReady(app)
                            else ConfigProvider.reportHostReady(app, app.packageName)
                        }
                    }
                }
                if (pending.reloading) {
                    log("ONEUI_MODS_HOT_RELOAD package=${BuildConfig.APPLICATION_ID} version=${BuildConfig.VERSION_CODE} pid=${Process.myPid()}")
                }
            }.onFailure { log("HOST_INSTALL process=${app.packageName} ${it.javaClass.simpleName}: ${it.message}") }
        }
    }

    private fun scheduleHealth(guard: CrashGuard, healthAt: Long, generation: Long) {
        main.postAtTime({
            if (startGeneration.get() == generation) {
                worker.execute {
                    attemptLock.withLock {
                        if (startGeneration.get() == generation) {
                            runCatching { guard.healthy() }
                                .onFailure { log("GUARD_HEALTH_ERROR ${it.javaClass.simpleName}") }
                        }
                    }
                }
            }
        }, healthAt)
    }

    /** ホスト種別ごとの DexKit キャッシュがすべてインメモリに揃っているか確認する。 */
    private fun isHostDexPrepared(app: Application): Boolean = when (app.packageName) {
        SETTINGS -> SettingsDexResolvers.isPrepared(app, includeExtended = Build.VERSION.SDK_INT >= 37)
        SYSTEM_UI -> SystemUiDexResolvers.isPrepared(app)
        else -> true
    }

    /** ホスト種別ごとの DexKit キャッシュをバッチ IPC プリフェッチし、ミス分のみ単一ブリッジで解析する。 */
    private fun prepareHostDexFeatures(app: Application) {
        when (app.packageName) {
            SETTINGS -> SettingsDexResolvers.prepareAll(
                context = app,
                includeExtended = Build.VERSION.SDK_INT >= 37,
                controllerSimpleNames = DeveloperAnimationHooks.controllerNames(),
            )
            SYSTEM_UI -> SystemUiDexResolvers.prepareAll(app)
        }
    }

    private fun installAuxiliary(app: Application, loader: ClassLoader, healthAt: Long) {
        check(UnlockGate.isUnlocked(app))
        val isLauncher = app.packageName == LAUNCHER
        val scope = SystemUiHookScope { log("AUXILIARY_RETIRE ${it.javaClass.simpleName}") }
        try {
            val feature = if (isLauncher) "launcher" else "systemui"
            val deoptSession = ModernHook.beginDeoptSession(loader, feature)
            scope.onRetire { deoptSession.retire() }
            check(SystemUiHookScopes.bind(scope) {
                if (isLauncher) EdgePanelNightModeHooks.install(app, loader)
                else NavigationOverlayNotifications.install(app, loader)
            })
            check(SystemUiHookScopes.trySwitch(scope) { it?.close() })
            deoptSession.scheduleCallGraph(app)
        } catch (failure: Throwable) {
            ModernHook.retireDeoptSession()
            scope.close()
            throw failure
        }
        auxiliary = AuxiliaryRuntime(loader, healthAt)
        val ready = if (isLauncher) "LAUNCHER_HOOKS_READY" else "NAVIGATION_SYSTEMUI_READY"
        log("$ready version=${BuildConfig.VERSION_CODE} pid=${Process.myPid()}")
    }

    private fun installSettings(
        app: Application, loader: ClassLoader, previous: Array<*>, healthAt: Long, config: HostSettings?,
    ) {
        check(app.packageName == SETTINGS && UnlockGate.isUnlocked(app))
        val scope = SystemUiHookScope { log("SETTINGS_RETIRE ${it.javaClass.simpleName}") }
        val editor = DeveloperAnimationHooks()
        val filter = StockAppsFilterHooks()
        val batteryHealth = BatteryHealthInfoHooks(worker)
        val runningServices = RunningServicesHooks(worker)
        val nightMode = StockNightModeHooks()
        val extended = if (Build.VERSION.SDK_INT >= 37) ExtendedSettingsHooks() else null
        scope.onRetire(editor::close)
        scope.onRetire(batteryHealth::close)
        scope.onRetire(runningServices::close)
        val observer = SettingsObserver(app, editor, batteryHealth, runningServices)
        scope.onRetire(observer::close)
        extended?.let {
            scope.onRetire(it.startup::close)
            scope.onRetire(it.sound::close)
        }
        scope.onRetire(filter::close)
        extended?.let { scope.onRetire(it.navigation::close) }
        scope.onRetire(nightMode::close)
        try {
            val deoptSession = ModernHook.beginDeoptSession(loader, "settings")
            scope.onRetire { deoptSession.retire() }
            // フック先は準備済みのキャッシュから解決し、呼び出し元の解析は世代切り替え後に開始する。
            SystemUiHookScopes.bind(scope) {
                editor.install(app, loader)
                batteryHealth.install(app, loader)
                runningServices.install(app, loader)
                extended?.startup?.install(app, loader, DexFeatureCache.hostVersion(app))
                extended?.sound?.install(app, loader)
                filter.install(app, loader, optimizeStorage = extended != null)
                if (extended != null) {
                    StockCameraCutoutHooks.install(app, loader)
                    extended.navigation.install(app, loader, nightMode)
                }
                nightMode.install(app, loader)
            }
            check(SystemUiHookScopes.trySwitch(scope) { it?.close() })
            deoptSession.scheduleCallGraph(app)
            observer.start(config)
            editor.reattachControllers(previous)
            extended?.sound?.reattach(previous)
            filter.reattach(previous)
        } catch (failure: Throwable) {
            ModernHook.retireDeoptSession()
            scope.close()
            throw failure
        }
        runtime = Runtime(loader, editor, filter, nightMode, extended, healthAt)
        log("SETTINGS_HOOKS_READY version=${BuildConfig.VERSION_CODE} pid=${Process.myPid()}")
    }

    /** 三つの機能で設定の読み取りと再試行を共有する。 */
    private inner class SettingsObserver(
        val app: Application,
        val editor: DeveloperAnimationHooks,
        val battery: BatteryHealthInfoHooks,
        val services: RunningServicesHooks,
    ) : ContentObserver(main) {
        @Volatile private var closed = false
        private var revision = 0L

        fun start(initial: HostSettings?) {
            editor.observeConfigRetry(::refresh)
            deliver(initial)
            runCatching { app.contentResolver.registerContentObserver(ConfigProvider.URI, false, this) }
                .onFailure { log("SETTINGS_OBSERVER ${it.javaClass.simpleName}") }
            // 初期取得から登録までに通知済みの変更も拾う。
            refresh()
        }

        override fun onChange(selfChange: Boolean) = refresh()

        private fun refresh() {
            if (closed) return
            val request = ++revision
            worker.execute {
                if (closed) return@execute
                val latest = ConfigProvider.readSettings(app)
                main.post { if (!closed && revision == request) deliver(latest) }
            }
        }

        private fun deliver(settings: HostSettings?) {
            editor.applyConfig(settings?.animation)
            if (settings != null) {
                battery.setEnabled(settings.battery)
                services.setEnabled(settings.services)
            }
        }

        fun close() {
            closed = true
            runCatching { app.contentResolver.unregisterContentObserver(this) }
        }
    }

    override fun onHotReloading(param: HotReloadingParam): Boolean = MainThreadReload.run(main) {
        if (!attemptLock.tryLock()) return@run false
        try {
            val settings = runtime
            val other = auxiliary
            val pending = preparing
            val app = host ?: return@run false
            if (pending != null) {
                param.setSavedInstanceState(pending.state.save(app, pending.loader))
            } else {
                val loader = settings?.loader ?: other?.loader ?: return@run false
                if (settings != null && (!settings.editor.readyForHotReload() || !settings.filter.readyForHotReload() ||
                        !settings.nightMode.readyForHotReload() || settings.extended?.readyForHotReload() == false)
                ) return@run false
                if (!SystemUiHookScopes.tryRetire {
                        val views = settings?.let {
                            (it.editor.liveControllers().asList() + it.extended?.sound?.liveState().orEmpty() +
                                it.filter.liveState()).toTypedArray()
                        } ?: emptyArray<Any>()
                        val state = ReloadState(views, settings?.healthAt ?: other?.healthAt ?: 0L)
                        param.setSavedInstanceState(state.save(app, loader))
                    }) return@run false
            }
            startGeneration.incrementAndGet()
            preparing = null
            unlockHandle?.cancel()
            unlockHandle = null
            ModernHook.retireDeoptSession()
            runtime = null
            auxiliary = null
            clearBlockedState(app)
            host = null
            main.removeCallbacksAndMessages(null)
            worker.shutdownNow()
            true
        } finally {
            attemptLock.unlock()
        }
    }

    override fun onHotReloaded(param: HotReloadedParam) {
        onModuleLoaded(param)
        if (!canAttach(param.processName)) return
        pendingOldHooks.track(param.oldHookHandles)
        val previous = param.savedInstanceState as Array<*>
        val app = previous[0] as Application
        val generation = startGeneration.incrementAndGet()
        val pending = Preparation(previous[1] as ClassLoader, generation, true, ReloadState.restore(previous))
        val scheduled = MainThreadReload.reconnect(
            runNow = { MainThreadReload.run(main, it) },
            post = { main.post(it) },
            isCurrent = { startGeneration.get() == generation },
        ) {
            runCatching {
                host = app
                pendingOldHooks.unhookAll()
                startHostWhenUnlocked(app, pending)
            }.onFailure { log("HOT_RELOAD_START_ERROR ${it.javaClass.simpleName}: ${it.message}") }
        }
        if (!scheduled) log("HOT_RELOAD_CANCELLED generation=$generation")
    }

    private fun enterBlockedState(app: Application, pending: Preparation, epoch: Long) {
        log("HOST_CRASH_GUARD process=${app.packageName}")
        val reset = GuardReset(epoch)
        val observer = object : ContentObserver(main) {
            override fun onChange(selfChange: Boolean) {
                if (guardResetObserver !== this || !current(pending)) return
                worker.execute {
                    if (!current(pending) || pending.state.attemptRecorded) return@execute
                    runCatching {
                        val latest = ConfigProvider.guardResetEpoch(app)
                        val guard = reset.applyOnce(latest) {
                            recordAttempt(app, pending, latest)?.takeUnless { it.blocked() }
                        } ?: return@execute
                        prepareAndInstall(app, pending, guard)
                    }.onFailure { log("GUARD_LIVE_RESET_ERROR ${it.javaClass.simpleName}: ${it.message}") }
                }
            }
        }
        worker.execute {
            if (current(pending)) ConfigProvider.reportGuardBlocked(app, app.packageName, epoch)
        }
        guardResetObserver = observer
        runCatching {
            app.contentResolver.registerContentObserver(ConfigProvider.URI, false, observer)
            // 登録前に発行された解除も、通常の通知と同じ直列経路で再確認する。
            observer.onChange(false)
        }.onFailure {
            clearBlockedState(app)
            log("GUARD_OBSERVER_ERROR ${it.javaClass.simpleName}")
        }
    }

    private fun clearBlockedState(app: Application) {
        val observer = guardResetObserver ?: return
        guardResetObserver = null
        runCatching { app.contentResolver.unregisterContentObserver(observer) }
    }

    private data class Runtime(
        val loader: ClassLoader,
        val editor: DeveloperAnimationHooks,
        val filter: StockAppsFilterHooks,
        val nightMode: StockNightModeHooks,
        val extended: ExtendedSettingsHooks?,
        val healthAt: Long,
    )

    private class ExtendedSettingsHooks {
        val startup = StockSettingsStartupHooks()
        val sound = SoundPlaybackSettingsHook()
        val navigation = StockNavigationModeHooks()

        fun readyForHotReload(): Boolean = startup.readyForHotReload() && sound.readyForHotReload() &&
            navigation.readyForHotReload()
    }

    private data class AuxiliaryRuntime(val loader: ClassLoader, val healthAt: Long)

    private fun canAttach(process: String): Boolean =
        !ProcessGuards.isIsolatedProcess() && !ProcessGuards.isSystemProcess(process) &&
            supportsPlatform() && (process == SETTINGS || Build.VERSION.SDK_INT >= 37) &&
            applicationClass(process) != null

    private fun applicationClass(process: String): String? = when (process) {
        SETTINGS -> "com.android.settings.SettingsApplication"
        LAUNCHER -> "com.sec.android.app.launcher.LauncherApplication"
        SYSTEM_UI -> if (Process.myUserHandle() == UserHandle.getUserHandleForUid(0)) {
            "com.android.systemui.application.impl.SystemUIApplicationImpl"
        } else null
        else -> null
    }

    companion object {
        private const val HEALTH_DELAY_MS = 15_000L
        const val LAUNCHER = "com.sec.android.app.launcher"
        const val SYSTEM_UI = "com.android.systemui"
        const val SETTINGS = "com.android.settings"

        /** メーカー名縛りは設けず、対応 SDK と対象パッケージ・クラス契約の一致で判定する。 */
        fun supportsPlatform(sdk: Int = Build.VERSION.SDK_INT): Boolean = StartupPolicy.supportsPlatform(sdk)
        fun log(message: String) = ModernHook.log(message)
    }
}
