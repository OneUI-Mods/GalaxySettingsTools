package net.ryuya_dev.galaxysettingstools

import android.app.Application
import android.database.ContentObserver
import android.net.Uri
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
import java.util.concurrent.atomic.AtomicLong

class HookEntry : XposedModule() {
    private val main = Handler(Looper.getMainLooper())
    private val startGeneration = AtomicLong(0L)
    private var startHook: ModernHook.Handle? = null
    private var unlockHandle: CancelHandle? = null
    private val pendingOldHooks = PendingOldHooks { log("OLD_HOOK_UNHOOK ${it.javaClass.simpleName}") }
    private var host: Application? = null
    private var preparingLoader: ClassLoader? = null
    private var blockedLoader: ClassLoader? = null
    private var blockedResetEpoch: Long = 0L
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
                startHostWhenUnlocked(app, loader, process)
            }
        })
    }

    private fun startHostWhenUnlocked(app: Application, loader: ClassLoader, process: String) {
        // ロック解除待ちも準備中として扱い、リロード時に次の世代へローダーを引き継ぐ。
        preparingLoader = loader
        unlockHandle?.cancel()
        unlockHandle = UnlockGate.whenUnlocked(app) {
            unlockHandle = null
            prepareAndStartHost(app, loader, process)
        }
    }

    /**
     * ガード判定および DexKit キャッシュ一括プリフェッチ／探索をバックグラウンドワーカーで完了させ、
     * メインスレッドを同期 IPC・同期 DexKit スキャンでブロックせずにフックを導入する。
     */
    private fun prepareAndStartHost(app: Application, loader: ClassLoader, process: String) {
        val generation = startGeneration.incrementAndGet()
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            runCatching {
                val resetEpoch = ConfigProvider.guardResetEpoch(app)
                val guard = CrashGuard.enter(app, resetEpoch)
                if (!guard.blocked()) {
                    prepareHostDexFeatures(app)
                }
                main.post {
                    if (startGeneration.get() != generation || host !== app) return@post
                    preparingLoader = null
                    runCatching {
                        if (guard.blocked()) {
                            enterBlockedState(app, loader, process, resetEpoch)
                        } else {
                            clearBlockedState(app)
                            installHost(app, loader, guard, emptyArray<Any>(), HEALTH_DELAY_MS)
                        }
                    }.onFailure { log("HOST_START process=$process ${it.javaClass.simpleName}: ${it.message}") }
                }
            }.onFailure {
                main.post {
                    if (startGeneration.get() == generation) preparingLoader = null
                }
                log("HOST_START process=$process ${it.javaClass.simpleName}: ${it.message}")
            }
        }, "SettingsToolsPrepare").start()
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

    private fun installHost(
        app: Application, loader: ClassLoader, guard: CrashGuard?, previous: Array<*>, healthDelay: Long,
    ) {
        when (app.packageName) {
            SETTINGS -> installSettings(app, loader, guard, previous, healthDelay)
            SYSTEM_UI, LAUNCHER -> installAuxiliary(app, loader, guard, healthDelay)
            else -> error("Unsupported host")
        }
    }

    private fun installAuxiliary(app: Application, loader: ClassLoader, guard: CrashGuard?, healthDelay: Long) {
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
        val healthAt = if (guard == null) 0 else SystemClock.uptimeMillis() + healthDelay
        auxiliary = AuxiliaryRuntime(loader, healthAt)
        host = app
        if (guard != null) main.postDelayed(guard::healthy, healthDelay)
        main.post {
            Thread({
                Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
                ConfigProvider.reportHostReady(app, app.packageName)
            }, "SettingsToolsAuxReady").start()
        }
        val ready = if (isLauncher) "LAUNCHER_HOOKS_READY" else "NAVIGATION_SYSTEMUI_READY"
        log("$ready version=${BuildConfig.VERSION_CODE} pid=${Process.myPid()}")
    }

    private fun installSettings(app: Application, loader: ClassLoader, guard: CrashGuard?, previous: Array<*>, healthDelay: Long) {
        check(app.packageName == SETTINGS && UnlockGate.isUnlocked(app))
        val scope = SystemUiHookScope { log("SETTINGS_RETIRE ${it.javaClass.simpleName}") }
        val editor = DeveloperAnimationHooks()
        val filter = StockAppsFilterHooks()
        val batteryHealth = BatteryHealthInfoHooks()
        val runningServices = RunningServicesHooks()
        val nightMode = StockNightModeHooks()
        val extended = if (Build.VERSION.SDK_INT >= 37) ExtendedSettingsHooks() else null
        scope.onRetire(editor::close)
        scope.onRetire(batteryHealth::close)
        scope.onRetire(runningServices::close)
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
                extended?.startup?.install(app, loader, app.packageManager.getPackageInfo(app.packageName, 0).longVersionCode)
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
            editor.reattachControllers(previous)
            extended?.sound?.reattach(previous)
            filter.reattach(previous)
        } catch (failure: Throwable) {
            ModernHook.retireDeoptSession()
            scope.close()
            throw failure
        }
        val healthAt = if (guard == null) 0 else SystemClock.uptimeMillis() + healthDelay
        runtime = Runtime(loader, editor, filter, nightMode, extended, healthAt)
        host = app
        if (guard != null) main.postDelayed(guard::healthy, healthDelay)
        // 設定アプリの初回描画中に管理アプリのプロバイダーを起動しないよう、状態通知を遅らせる。
        main.post {
            Thread({
                Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
                ConfigProvider.reportSettingsReady(app)
            }, "SettingsToolsReady").start()
        }
        log("SETTINGS_HOOKS_READY version=${BuildConfig.VERSION_CODE} pid=${Process.myPid()}")
    }

    override fun onHotReloading(param: HotReloadingParam): Boolean = MainThreadReload.run(main) {
        val settings = runtime
        val other = auxiliary
        val app = host ?: return@run false
        val loader = settings?.loader ?: other?.loader ?: blockedLoader ?: preparingLoader ?: return@run false
        val wasBlocked = settings == null && other == null && blockedLoader != null
        val wasPreparing = settings == null && other == null && blockedLoader == null && preparingLoader != null
        val healthAt = if (wasBlocked || wasPreparing) -1L else settings?.healthAt ?: other?.healthAt ?: 0L
        if (settings != null && (!settings.editor.readyForHotReload() || !settings.filter.readyForHotReload() ||
                !settings.nightMode.readyForHotReload() || settings.extended?.readyForHotReload() == false)
        ) return@run false
        if (!wasBlocked && !wasPreparing && !SystemUiHookScopes.tryRetire {
                val views = settings?.let {
                    (it.editor.liveControllers().asList() + it.extended?.sound?.liveState().orEmpty() + it.filter.liveState()).toTypedArray()
                } ?: emptyArray<Any>()
                param.setSavedInstanceState(arrayOf(app, loader, views, healthAt))
            }) return@run false
        if (wasBlocked || wasPreparing) {
            param.setSavedInstanceState(arrayOf(app, loader, emptyArray<Any>(), healthAt))
        }
        unlockHandle?.cancel()
        unlockHandle = null
        ModernHook.retireDeoptSession()
        startGeneration.incrementAndGet()
        preparingLoader = null
        runtime = null
        auxiliary = null
        clearBlockedState(app)
        host = null
        main.removeCallbacksAndMessages(null)
        true
    }

    override fun onHotReloaded(param: HotReloadedParam) {
        onModuleLoaded(param)
        if (!canAttach(param.processName)) return
        pendingOldHooks.track(param.oldHookHandles)
        val previous = param.savedInstanceState as Array<*>
        val app = previous[0] as Application
        val loader = previous[1] as ClassLoader
        val views = previous[2] as Array<*>
        val healthAt = previous[3] as Long
        check(MainThreadReload.run(main) {
            host = app
            pendingOldHooks.unhookAll()
            if (healthAt < 0L) {
                // ブロック中・準備中のホストはロック解除を確認してから再判定する。
                startHostWhenUnlocked(app, loader, param.processName)
            } else if (isHostDexPrepared(app)) {
                val guard = if (healthAt > 0) CrashGuard.resume(app) else null
                installHost(app, loader, guard, views, (healthAt - SystemClock.uptimeMillis()).coerceAtLeast(0))
            } else {
                // バージョン更新直後でキャッシュ未準備の場合はバックグラウンド準備後に再接続する。
                val generation = startGeneration.incrementAndGet()
                preparingLoader = loader
                Thread({
                    Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
                    runCatching {
                        val guard = if (healthAt > 0) CrashGuard.resume(app) else null
                        prepareHostDexFeatures(app)
                        main.post {
                            if (startGeneration.get() != generation || host !== app) return@post
                            preparingLoader = null
                            runCatching {
                                installHost(
                                    app,
                                    loader,
                                    guard,
                                    views,
                                    (healthAt - SystemClock.uptimeMillis()).coerceAtLeast(0),
                                )
                            }.onFailure {
                                log("HOT_RELOAD_INSTALL_ERROR process=${param.processName} ${it.javaClass.simpleName}: ${it.message}")
                            }
                        }
                    }.onFailure {
                        main.post {
                            if (startGeneration.get() == generation) preparingLoader = null
                        }
                        log("HOT_RELOAD_PREPARE_ERROR process=${param.processName} ${it.javaClass.simpleName}: ${it.message}")
                    }
                }, "SettingsToolsHotReload").start()
            }
            log("ONEUI_MODS_HOT_RELOAD package=${BuildConfig.APPLICATION_ID} version=${BuildConfig.VERSION_CODE} pid=${Process.myPid()}")
            true
        })
    }

    /**
     * クラッシュ保護でブロックされた状態へ移行し、GUI からの解除操作を監視して
     * ホスト再起動なしで即座に再接続できるようにする。
     */
    private fun enterBlockedState(app: Application, loader: ClassLoader, process: String, resetEpoch: Long) {
        blockedLoader = loader
        blockedResetEpoch = resetEpoch
        log("HOST_CRASH_GUARD process=$process")
        main.post {
            Thread({
                Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
                ConfigProvider.reportGuardBlocked(app, process)
            }, "SettingsToolsGuardReport").start()
        }
        if (guardResetObserver != null) return
        val observer = object : ContentObserver(main) {
            override fun onChange(selfChange: Boolean, uri: Uri?) {
                val currentHost = host ?: return
                val currentLoader = blockedLoader ?: return
                if (runtime != null || auxiliary != null) {
                    clearBlockedState(currentHost)
                    return
                }
                val generation = startGeneration.get()
                Thread({
                    Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
                    val latestEpoch = ConfigProvider.guardResetEpoch(currentHost)
                    if (!StartupPolicy.shouldResetBlockForEpoch(blockedResetEpoch, latestEpoch)) return@Thread
                    val guard = runCatching { CrashGuard.enter(currentHost, latestEpoch) }.getOrNull() ?: return@Thread
                    if (!guard.blocked()) {
                        runCatching { prepareHostDexFeatures(currentHost) }
                    }
                    main.post {
                        if (startGeneration.get() != generation ||
                            host !== currentHost || blockedLoader !== currentLoader ||
                            runtime != null || auxiliary != null) return@post
                        runCatching {
                            if (!guard.blocked()) {
                                clearBlockedState(currentHost)
                                installHost(currentHost, currentLoader, guard, emptyArray<Any>(), HEALTH_DELAY_MS)
                            }
                        }.onFailure {
                            log("GUARD_LIVE_RESET_ERROR process=$process ${it.javaClass.simpleName}: ${it.message}")
                        }
                    }
                }, "SettingsToolsGuardReset").start()
            }
        }
        guardResetObserver = observer
        runCatching {
            app.contentResolver.registerContentObserver(ConfigProvider.URI, false, observer)
        }.onFailure {
            guardResetObserver = null
        }
    }

    private fun clearBlockedState(app: Application) {
        blockedLoader = null
        blockedResetEpoch = 0L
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
