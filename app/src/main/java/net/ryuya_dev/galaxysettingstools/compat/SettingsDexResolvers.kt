package net.ryuya_dev.galaxysettingstools.compat

import android.content.Context
import org.luckypray.dexkit.query.enums.StringMatchType

/**
 * com.android.settings (SecSettings.apk) 向けの機能別 DexKit リゾルバー群。
 * 各機能が独立したキャッシュキーで難読化・合成シンボル（$N / $$ExternalSyntheticLambda / lambda$）を解決する。
 */
internal object SettingsDexResolvers {

    /** サウンド設定画面のフック対象解決結果。 */
    data class SoundPlaybackSettingsBindings(
        val soundSettingsClass: String,
        val dashboardFragmentClass: String,
        val settingsActivityClass: String,
    )

    /** アプリ別音声再生リスト（ManageApplications）の解決結果。 */
    data class SoundPlaybackListBindings(
        val filterConfirmClass: String,
        val updateOptionsMenuMethod: String,
    )

    /** アプリ一覧フィルター最適化の解決結果。 */
    data class StockAppsFilterBindings(
        val filterConfirmClass: String,
        val compositeFilterClass: String,
    )

    /** 開発者向けアニメーション倍率コントローラーの更新メソッド解決結果。 */
    data class DeveloperAnimationBindings(
        val updateMethods: List<String>,
    )

    /** トップレベル Samsung アカウントの合成メソッド解決結果。 */
    data class StockAccountProfileBindings(
        val profileObserverLambda: String,
        val nestUpdateMethod: String,
    )

    /** ナビゲーションバー切替ラジオボタンリスナーの解決結果。 */
    data class StockNavigationModeBindings(
        val listenerClass: String,
    )

    /** ダークモード切り替えのコールバックとそのフィールド。 */
    data class StockNightModeCoreBindings(
        val callbackClass: String,
        val managerField: String,
        val modeField: String,
    )

    /** 高速連打時の選択を復元するクリックリスナーとそのフィールド。 */
    data class StockNightModeRapidClickBindings(
        val clickLambdaClass: String,
        val clickedPrefField: String,
        val clickedValueField: String,
    )

    /** カメラカットアウト非同期ローダーの解決結果。 */
    data class StockCameraCutoutBindings(
        val taskClass: String,
    )

    /** 端末情報のバッテリー詳細情報フック対象解決結果。 */
    data class BatteryHealthInfoBindings(
        val utilsClass: String,
        val availableMethod: String,
        val healthControllerClass: String,
        val healthValuesMethod: String,
        val fragmentClass: String,
    )

    /** 開発者向けオプション「実行中のサービス」修正フック対象解決結果。 */
    data class RunningServicesBindings(
        val runningServicesClass: String,
        val runningProcessesViewClass: String,
        val refreshUiMethod: String,
        val baseActivityClass: String,
        val disableExtendedAppBarMethod: String,
    )

    private const val FEATURE_SOUND_PLAYBACK_SETTINGS = "sound_playback_settings"
    private const val FEATURE_SOUND_PLAYBACK_LIST = "sound_playback_list"
    private const val FEATURE_STOCK_APPS_FILTER = "stock_apps_filter"
    private const val FEATURE_DEVELOPER_ANIMATION = "developer_animation"
    private const val FEATURE_STOCK_ACCOUNT_PROFILE = "stock_account_profile"
    private const val FEATURE_STOCK_NAVIGATION_MODE = "stock_navigation_mode"
    private const val FEATURE_STOCK_NIGHT_MODE = "stock_night_mode"
    private const val FEATURE_STOCK_NIGHT_MODE_RAPID_CLICK = "stock_night_mode_rapid_click"
    private const val FEATURE_STOCK_CAMERA_CUTOUT = "stock_camera_cutout"
    private const val FEATURE_BATTERY_HEALTH_INFO = "battery_health_info"
    private const val FEATURE_RUNNING_SERVICES_FIX = "running_services_fix"

    private const val DASHBOARD_FRAGMENT_DEFAULT = "com.android.settings.dashboard.DashboardFragment"
    private const val SETTINGS_ACTIVITY_DEFAULT = "com.android.settings.SettingsActivity"
    private const val MANAGE_APPS_CLASS = "com.android.settings.applications.manageapplications.ManageApplications"
    private const val ADAPTER_CLASS = "$MANAGE_APPS_CLASS\$ApplicationsAdapter"
    private const val APPS_STATE_CLASS = "com.android.settingslib.applications.ApplicationsState"
    private const val ACCOUNT_CONTROLLER_CLASS =
        "com.samsung.android.settings.homepage.TopLevelSamsungAccountPreferenceController"
    private const val NAV_PREF_CLASS =
        "com.samsung.android.settings.navigationbar.NavigationBarGesturePreference"
    internal const val DARK_CONTROLLER_CLASS =
        "com.samsung.android.settings.display.controller.SecDarkModePreferenceController"
    internal const val HORIZONTAL_RADIO_CLASS =
        "com.samsung.android.settings.widget.SecHorizontalRadioPreference"
    private const val CAMERA_CUTOUT_CLASS =
        "com.samsung.android.settings.display.CameraCutoutFragment"
    private const val BATTERY_INFO_PACKAGE =
        "com.samsung.android.settings.deviceinfo.batteryinfo"

    /** Settings ホストで事前解決する機能キー一覧を返す。 */
    internal fun featureNames(includeExtended: Boolean): List<String> = buildList {
        add(FEATURE_DEVELOPER_ANIMATION)
        add(FEATURE_BATTERY_HEALTH_INFO)
        add(FEATURE_RUNNING_SERVICES_FIX)
        add(FEATURE_STOCK_APPS_FILTER)
        add(FEATURE_STOCK_NIGHT_MODE)
        add(FEATURE_STOCK_NIGHT_MODE_RAPID_CLICK)
        if (includeExtended) {
            add(FEATURE_SOUND_PLAYBACK_SETTINGS)
            add(FEATURE_SOUND_PLAYBACK_LIST)
            add(FEATURE_STOCK_ACCOUNT_PROFILE)
            add(FEATURE_STOCK_NAVIGATION_MODE)
            add(FEATURE_STOCK_CAMERA_CUTOUT)
        }
    }

    /** 対象機能すべてのキャッシュがインメモリに揃っているかを返す。 */
    fun isPrepared(context: Context, includeExtended: Boolean): Boolean =
        DexFeatureCache.hasAllInMemory(context, context.applicationInfo.sourceDir, featureNames(includeExtended))

    /**
     * Settings 向け全機能を 1 回のバッチ IPC でプリフェッチし、
     * キャッシュミスした機能がある場合のみ単一の DexKitBridge でバックグラウンド解析・保存する。
     */
    fun prepareAll(context: Context, includeExtended: Boolean, controllerSimpleNames: List<String>) {
        val apkPath = context.applicationInfo.sourceDir
        val missing = DexFeatureCache.prefetch(context, apkPath, featureNames(includeExtended))
        if (missing.isEmpty()) return
        DexFeatureCache.withLazyBridge(apkPath) {
            if (FEATURE_DEVELOPER_ANIMATION in missing) resolveDeveloperAnimation(context, controllerSimpleNames)
            if (FEATURE_BATTERY_HEALTH_INFO in missing) resolveBatteryHealthInfo(context)
            if (FEATURE_RUNNING_SERVICES_FIX in missing) resolveRunningServices(context)
            if (FEATURE_STOCK_APPS_FILTER in missing) resolveStockAppsFilter(context)
            if (FEATURE_STOCK_NIGHT_MODE in missing) resolveStockNightModeCore(context)
            if (FEATURE_STOCK_NIGHT_MODE_RAPID_CLICK in missing) resolveStockNightModeRapidClick(context)
            if (includeExtended) {
                if (FEATURE_SOUND_PLAYBACK_SETTINGS in missing) resolveSoundPlaybackSettings(context)
                if (FEATURE_SOUND_PLAYBACK_LIST in missing) resolveSoundPlaybackList(context)
                if (FEATURE_STOCK_ACCOUNT_PROFILE in missing) resolveStockAccountProfile(context)
                if (FEATURE_STOCK_NAVIGATION_MODE in missing) resolveStockNavigationMode(context)
                if (FEATURE_STOCK_CAMERA_CUTOUT in missing) resolveStockCameraCutout(context)
            }
        }
    }

    /** 機能: sound_playback_settings */
    fun resolveSoundPlaybackSettings(context: Context): SoundPlaybackSettingsBindings? {
        val raw = DexFeatureCache.resolve(context, context.applicationInfo.sourceDir, FEATURE_SOUND_PLAYBACK_SETTINGS) { bridge ->
            val soundClass = bridge.findClass {
                searchPackages("com.samsung.android.settings.asbase.audio")
                matcher {
                    superClass = DASHBOARD_FRAGMENT_DEFAULT
                    usingStrings("top_level_sounds", "SoundSettings")
                }
            }.singleOrNull()?.name ?: return@resolve null

            val dashboardClass = bridge.findClass {
                searchPackages("com.android.settings.dashboard")
                matcher {
                    className = DASHBOARD_FRAGMENT_DEFAULT
                    methods {
                        add {
                            name = "refreshAllPreferences"
                            paramTypes("java.lang.String")
                            returnType = "void"
                        }
                    }
                }
            }.singleOrNull()?.name ?: return@resolve null

            val settingsActivity = bridge.findClass {
                searchPackages("com.android.settings")
                matcher { className = SETTINGS_ACTIVITY_DEFAULT }
            }.singleOrNull()?.name ?: return@resolve null

            mapOf(
                "sound" to soundClass,
                "dashboard" to dashboardClass,
                "activity" to settingsActivity,
            )
        } ?: return null

        return buildSoundPlaybackSettingsBindings(raw)
    }

    /** 未一致・欠損キーを既定値で補完せず検証して SoundPlaybackSettingsBindings を構築する。 */
    internal fun buildSoundPlaybackSettingsBindings(raw: Map<String, String>): SoundPlaybackSettingsBindings? {
        val sound = raw["sound"]?.takeIf { it.isNotEmpty() } ?: return null
        val dashboard = raw["dashboard"]?.takeIf { it.isNotEmpty() } ?: return null
        val activity = raw["activity"]?.takeIf { it.isNotEmpty() } ?: return null
        return SoundPlaybackSettingsBindings(sound, dashboard, activity)
    }

    /** 機能: sound_playback_list */
    fun resolveSoundPlaybackList(context: Context): SoundPlaybackListBindings? {
        val raw = DexFeatureCache.resolve(context, context.applicationInfo.sourceDir, "sound_playback_list") { bridge ->
            val filterConfirm = findAppsFilterConfirmClass(bridge) ?: return@resolve null
            val updateMenu = bridge.findMethod {
                searchPackages("com.android.settings.applications.manageapplications")
                matcher {
                    declaredClass = MANAGE_APPS_CLASS
                    name("updateOptionsMenu", StringMatchType.StartsWith)
                    returnType = "void"
                    paramCount = 0
                }
            }.singleOrNull()?.name ?: return@resolve null

            mapOf(
                "filterConfirm" to filterConfirm,
                "updateMenu" to updateMenu,
            )
        } ?: return null

        val filterConfirm = raw["filterConfirm"] ?: return null
        val updateMenu = raw["updateMenu"] ?: return null
        return SoundPlaybackListBindings(filterConfirm, updateMenu)
    }

    /** 機能: stock_apps_filter */
    fun resolveStockAppsFilter(context: Context): StockAppsFilterBindings? {
        val raw = DexFeatureCache.resolve(context, context.applicationInfo.sourceDir, "stock_apps_filter") { bridge ->
            val filterConfirm = findAppsFilterConfirmClass(bridge) ?: return@resolve null
            val composite = bridge.findClass {
                searchPackages("com.android.settingslib.applications")
                matcher {
                    className("$APPS_STATE_CLASS\$", StringMatchType.StartsWith)
                    interfaces { add("$APPS_STATE_CLASS\$AppFilter") }
                    fields {
                        add {
                            name = "\$r8\$classId"
                            type = "int"
                        }
                        add {
                            name = "mUnknownSourcePackageInfos"
                            type = "java.lang.Object"
                        }
                        add {
                            name = "mUnknownSourcePackageNames"
                            type = "java.lang.Object"
                        }
                    }
                    methods {
                        add {
                            name = "filterApp"
                            paramTypes("$APPS_STATE_CLASS\$AppEntry")
                            returnType = "boolean"
                        }
                    }
                }
            }.singleOrNull()?.name

            buildMap {
                put("filterConfirm", filterConfirm)
                if (composite != null) put("composite", composite)
            }
        } ?: return null

        val filterConfirm = raw["filterConfirm"] ?: return null
        return StockAppsFilterBindings(
            filterConfirmClass = filterConfirm,
            compositeFilterClass = raw["composite"].orEmpty(),
        )
    }

    /** 機能: developer_animation */
    fun resolveDeveloperAnimation(context: Context, controllerSimpleNames: List<String>): DeveloperAnimationBindings? {
        val raw = DexFeatureCache.resolve(context, context.applicationInfo.sourceDir, "developer_animation") { bridge ->
            val resolved = LinkedHashMap<String, String>()
            for (shortName in controllerSimpleNames) {
                val fqcn = "com.android.settings.development.$shortName"
                val method = bridge.findMethod {
                    searchPackages("com.android.settings.development")
                    matcher {
                        declaredClass = fqcn
                        name("updateAnimationScaleValue", StringMatchType.StartsWith)
                        returnType = "void"
                        paramCount = 0
                    }
                }.singleOrNull()?.name ?: return@resolve null
                resolved[shortName] = method
            }
            resolved
        } ?: return null

        val methods = controllerSimpleNames.map { raw[it] ?: return null }
        return DeveloperAnimationBindings(methods)
    }

    /** 機能: stock_account_profile */
    fun resolveStockAccountProfile(context: Context): StockAccountProfileBindings? {
        val raw = DexFeatureCache.resolve(context, context.applicationInfo.sourceDir, "stock_account_profile") { bridge ->
            val observerLambda = bridge.findMethod {
                searchPackages("com.samsung.android.settings.homepage")
                matcher {
                    declaredClass = ACCOUNT_CONTROLLER_CLASS
                    name("lambda\$getProfileDataObserver\$", StringMatchType.StartsWith)
                    returnType = "void"
                    paramCount = 0
                }
            }.singleOrNull()?.name ?: return@resolve null

            val nestUpdate = bridge.findMethod {
                searchPackages("com.samsung.android.settings.homepage")
                matcher {
                    declaredClass = ACCOUNT_CONTROLLER_CLASS
                    name("updatePreference", StringMatchType.Contains)
                    paramTypes(ACCOUNT_CONTROLLER_CLASS)
                    returnType = "void"
                }
            }.singleOrNull()?.name ?: return@resolve null

            mapOf(
                "observerLambda" to observerLambda,
                "nestUpdate" to nestUpdate,
            )
        } ?: return null

        val observer = raw["observerLambda"] ?: return null
        val nest = raw["nestUpdate"] ?: return null
        return StockAccountProfileBindings(observer, nest)
    }

    /** 機能: stock_navigation_mode */
    fun resolveStockNavigationMode(context: Context): StockNavigationModeBindings? {
        val raw = DexFeatureCache.resolve(context, context.applicationInfo.sourceDir, "stock_navigation_mode") { bridge ->
            val listener = bridge.findClass {
                searchPackages("com.samsung.android.settings.navigationbar")
                matcher {
                    className("$NAV_PREF_CLASS\$", StringMatchType.StartsWith)
                    interfaces { add("android.widget.CompoundButton\$OnCheckedChangeListener") }
                    fields {
                        add {
                            name = "this\$0"
                            type = NAV_PREF_CLASS
                        }
                    }
                    methods {
                        add {
                            name = "onCheckedChanged"
                            paramTypes("android.widget.CompoundButton", "boolean")
                            returnType = "void"
                        }
                    }
                }
            }.singleOrNull()?.name ?: return@resolve null

            mapOf("listener" to listener)
        } ?: return null

        val listener = raw["listener"] ?: return null
        return StockNavigationModeBindings(listener)
    }

    /** クリックリスナーが一致しない機種でも本体の解決結果を保持する。 */
    fun resolveStockNightModeCore(context: Context): StockNightModeCoreBindings? {
        val raw = DexFeatureCache.resolve(
            context, context.applicationInfo.sourceDir, FEATURE_STOCK_NIGHT_MODE,
        ) { bridge ->
            val callback = bridge.findClass {
                searchPackages("com.samsung.android.settings.display.controller")
                matcher {
                    className("$DARK_CONTROLLER_CLASS\$", StringMatchType.StartsWith)
                    interfaces { add("java.lang.Runnable") }
                    fields {
                        add { type = "android.app.UiModeManager" }
                        add { type = "int" }
                    }
                    methods {
                        add {
                            name = "run"
                            paramCount = 0
                            returnType = "void"
                        }
                    }
                }
            }.singleOrNull() ?: return@resolve null

            val managerField = callback.fields.singleOrNull {
                it.typeName == "android.app.UiModeManager"
            }?.name ?: return@resolve null
            val modeField = callback.fields.singleOrNull {
                it.typeName == "int" && !it.name.startsWith("\$r8\$")
            }?.name ?: return@resolve null

            mapOf(
                "callback" to callback.name,
                "managerField" to managerField,
                "modeField" to modeField,
            )
        } ?: return null

        return StockNightModeCoreBindings(
            callbackClass = raw["callback"] ?: return null,
            managerField = raw["managerField"] ?: return null,
            modeField = raw["modeField"] ?: return null,
        )
    }

    /** 高速連打の補助フック用の合成クラスを本体と別に解決する。 */
    fun resolveStockNightModeRapidClick(context: Context): StockNightModeRapidClickBindings? {
        val raw = DexFeatureCache.resolve(
            context, context.applicationInfo.sourceDir, FEATURE_STOCK_NIGHT_MODE_RAPID_CLICK,
        ) { bridge ->
            val clickLambda = bridge.findClass {
                searchPackages("com.samsung.android.settings.widget")
                matcher {
                    className("$HORIZONTAL_RADIO_CLASS\$", StringMatchType.StartsWith)
                    interfaces { add("android.view.View\$OnClickListener") }
                    fields {
                        add { type = HORIZONTAL_RADIO_CLASS }
                        add { type = "java.lang.String" }
                    }
                    methods {
                        add {
                            name = "onClick"
                            paramTypes("android.view.View")
                            returnType = "void"
                        }
                    }
                }
            }.singleOrNull() ?: return@resolve null

            val clickedPrefField = clickLambda.fields.singleOrNull {
                it.typeName == HORIZONTAL_RADIO_CLASS
            }?.name ?: return@resolve null
            val clickedValueField = clickLambda.fields.singleOrNull {
                it.typeName == "java.lang.String"
            }?.name ?: return@resolve null

            mapOf(
                "clickLambda" to clickLambda.name,
                "clickedPrefField" to clickedPrefField,
                "clickedValueField" to clickedValueField,
            )
        } ?: return null

        return StockNightModeRapidClickBindings(
            clickLambdaClass = raw["clickLambda"] ?: return null,
            clickedPrefField = raw["clickedPrefField"] ?: return null,
            clickedValueField = raw["clickedValueField"] ?: return null,
        )
    }

    /** 機能: stock_camera_cutout */
    fun resolveStockCameraCutout(context: Context): StockCameraCutoutBindings? {
        val raw = DexFeatureCache.resolve(context, context.applicationInfo.sourceDir, "stock_camera_cutout") { bridge ->
            val task = bridge.findClass {
                searchPackages("com.samsung.android.settings.display")
                matcher {
                    className("$CAMERA_CUTOUT_CLASS\$", StringMatchType.StartsWith)
                    superClass = "android.os.AsyncTask"
                    fields {
                        add {
                            name = "this\$0"
                            type = CAMERA_CUTOUT_CLASS
                        }
                    }
                    methods {
                        add {
                            name = "loadAppsList"
                            paramCount = 0
                        }
                        add {
                            name = "onPostExecute"
                            paramTypes("java.lang.Object")
                            returnType = "void"
                        }
                    }
                }
            }.singleOrNull()?.name ?: return@resolve null

            mapOf("task" to task)
        } ?: return null

        val task = raw["task"] ?: return null
        return StockCameraCutoutBindings(task)
    }

    /** 機能: battery_health_info */
    fun resolveBatteryHealthInfo(context: Context): BatteryHealthInfoBindings? {
        val raw = DexFeatureCache.resolve(context, context.applicationInfo.sourceDir, FEATURE_BATTERY_HEALTH_INFO) { bridge ->
            val available = bridge.findMethod {
                searchPackages(BATTERY_INFO_PACKAGE)
                matcher {
                    name = "isAvailableBatteryRegulatory"
                    paramTypes("android.content.Context")
                    returnType = "boolean"
                }
            }.singleOrNull() ?: return@resolve null

            val healthController = bridge.findClass {
                searchPackages(BATTERY_INFO_PACKAGE)
                matcher {
                    fields { add { name = "mBatteryManager"; type = "android.os.BatteryManager" } }
                    usingStrings("bm.SEM_BATTERY_PROPERTY_BSOH : ")
                    methods {
                        add {
                            name = "getBatteryRegulatoryValues"
                            paramCount = 0
                            returnType = "java.util.List"
                        }
                    }
                }
            }.singleOrNull()?.name ?: return@resolve null

            val fragment = bridge.findClass {
                searchPackages(BATTERY_INFO_PACKAGE)
                matcher {
                    usingStrings("SecBatteryInfoFragment")
                    methods { add { name = "onCreateOptionsMenu" } }
                }
            }.singleOrNull()?.name ?: return@resolve null

            mapOf(
                "utils" to available.declaredClassName,
                "availableMethod" to available.methodName,
                "healthController" to healthController,
                "healthValuesMethod" to "getBatteryRegulatoryValues",
                "fragment" to fragment,
            )
        } ?: return null

        return buildBatteryHealthInfoBindings(raw)
    }

    /** 未一致・欠損キーを既定値で補完せず検証して BatteryHealthInfoBindings を構築する。 */
    internal fun buildBatteryHealthInfoBindings(raw: Map<String, String>): BatteryHealthInfoBindings? {
        val utils = raw["utils"]?.takeIf { it.isNotEmpty() } ?: return null
        val availableMethod = raw["availableMethod"]?.takeIf { it.isNotEmpty() } ?: return null
        val healthController = raw["healthController"]?.takeIf { it.isNotEmpty() } ?: return null
        val healthValuesMethod = raw["healthValuesMethod"]?.takeIf { it.isNotEmpty() } ?: return null
        val fragment = raw["fragment"]?.takeIf { it.isNotEmpty() } ?: return null
        return BatteryHealthInfoBindings(utils, availableMethod, healthController, healthValuesMethod, fragment)
    }

    /** 機能: running_services_fix */
    fun resolveRunningServices(context: Context): RunningServicesBindings? {
        val raw = DexFeatureCache.resolve(context, context.applicationInfo.sourceDir, FEATURE_RUNNING_SERVICES_FIX) { bridge ->
            val processesView = bridge.findClass {
                searchPackages("com.android.settings.applications")
                matcher {
                    superClass = "android.widget.FrameLayout"
                    fields {
                        add { type = "com.android.internal.util.MemInfoReader" }
                        add { type = "android.widget.ListView" }
                    }
                    methods {
                        add {
                            name = "refreshUi"
                            paramTypes("boolean")
                            returnType = "void"
                        }
                    }
                }
            }.singleOrNull()?.name ?: return@resolve null

            val runningServices = bridge.findClass {
                searchPackages("com.android.settings.applications")
                matcher {
                    fields { add { type = processesView } }
                    methods {
                        add { name = "onCreateView" }
                        add { name = "onResume" }
                    }
                }
            }.singleOrNull()?.name ?: return@resolve null

            val disableAppBar = bridge.findMethod {
                searchPackages("com.samsung.android.settings.core")
                matcher {
                    name = "disableExtendedAppBar"
                    paramTypes("boolean")
                    returnType = "void"
                }
            }.singleOrNull() ?: return@resolve null

            mapOf(
                "runningServices" to runningServices,
                "processesView" to processesView,
                "refreshUiMethod" to "refreshUi",
                "baseActivity" to disableAppBar.declaredClassName,
                "disableAppBarMethod" to disableAppBar.methodName,
            )
        } ?: return null

        return buildRunningServicesBindings(raw)
    }

    /** 未一致・欠損キーを既定値で補完せず検証して RunningServicesBindings を構築する。 */
    internal fun buildRunningServicesBindings(raw: Map<String, String>): RunningServicesBindings? {
        val runningServices = raw["runningServices"]?.takeIf { it.isNotEmpty() } ?: return null
        val processesView = raw["processesView"]?.takeIf { it.isNotEmpty() } ?: return null
        val refreshUiMethod = raw["refreshUiMethod"]?.takeIf { it.isNotEmpty() } ?: return null
        val baseActivity = raw["baseActivity"]?.takeIf { it.isNotEmpty() } ?: return null
        val disableAppBarMethod = raw["disableAppBarMethod"]?.takeIf { it.isNotEmpty() } ?: return null
        return RunningServicesBindings(
            runningServicesClass = runningServices,
            runningProcessesViewClass = processesView,
            refreshUiMethod = refreshUiMethod,
            baseActivityClass = baseActivity,
            disableExtendedAppBarMethod = disableAppBarMethod,
        )
    }

    /** ManageApplications$ApplicationsAdapter 内のフィルター確定 DialogInterface.OnClickListener を構造一致で特定する。 */
    private fun findAppsFilterConfirmClass(bridge: org.luckypray.dexkit.DexKitBridge): String? =
        bridge.findClass {
            searchPackages("com.android.settings.applications.manageapplications")
            matcher {
                className("$ADAPTER_CLASS\$", StringMatchType.StartsWith)
                interfaces { add("android.content.DialogInterface\$OnClickListener") }
                fields {
                    add {
                        name = "this\$0"
                        type = ADAPTER_CLASS
                    }
                    add { type = "androidx.appcompat.widget.SwitchCompat" }
                }
                methods {
                    add {
                        name = "onClick"
                        paramTypes("android.content.DialogInterface", "int")
                        returnType = "void"
                    }
                }
            }
        }.singleOrNull()?.name
}
