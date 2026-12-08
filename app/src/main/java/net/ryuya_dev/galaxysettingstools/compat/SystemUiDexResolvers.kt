package net.ryuya_dev.galaxysettingstools.compat

import android.content.Context
import org.luckypray.dexkit.query.enums.StringMatchType

/**
 * com.android.systemui 向けの機能別 DexKit リゾルバー群。
 * R8 で番号が変動する合成クラス・ラムダ・無名リスナーを機能単位で構造解決する。
 */
internal object SystemUiDexResolvers {

    /** ナビゲーション切替時の Fragment 再読込抑止用コールバック解決結果。 */
    data class NavigationFragmentReloadBindings(
        val callbackClass: String,
        val hostField: String,
        val configField: String,
    )

    /** ダークモード遷移の回転スナップショットクロスフェード用シグネチャ解決結果。 */
    data class NightModeTransitionBindings(
        val startCallbackParamType: String,
        val buildCallbackParamType: String,
    )

    /** 折りたたみ通知シェードの UI モード変更リスナー解決結果。 */
    data class NightModeShadeBindings(
        val listenerClass: String,
    )

    private const val FEATURE_NAVIGATION_FRAGMENT_RELOAD = "navigation_fragment_reload"
    private const val FEATURE_NIGHT_MODE_TRANSITION = "night_mode_transition"
    private const val FEATURE_NIGHT_MODE_SHADE = "night_mode_shade"
    internal val FEATURE_NAMES: List<String> = listOf(
        FEATURE_NAVIGATION_FRAGMENT_RELOAD,
        FEATURE_NIGHT_MODE_TRANSITION,
        FEATURE_NIGHT_MODE_SHADE,
    )

    private const val HOST_STATE_CLASS = "com.android.systemui.fragments.FragmentService\$FragmentHostState"
    private const val DEFAULT_TRANSITION_HANDLER = "com.android.wm.shell.transition.DefaultTransitionHandler"
    private const val SCREEN_ROTATION_ANIMATION = "com.android.wm.shell.transition.ScreenRotationAnimation"
    private const val STACK_CONTROLLER_CLASS =
        "com.android.systemui.statusbar.notification.stack.NotificationStackScrollLayoutController"

    /** SystemUI 向け 3 機能のキャッシュがすべてインメモリに揃っているかを返す。 */
    fun isPrepared(context: Context): Boolean =
        DexFeatureCache.hasAllInMemory(context, context.applicationInfo.sourceDir, FEATURE_NAMES)

    /**
     * SystemUI 向け 3 機能を 1 回のバッチ IPC でプリフェッチし、
     * キャッシュミスした機能がある場合のみ単一の DexKitBridge でバックグラウンド解析・保存する。
     */
    fun prepareAll(context: Context) {
        val apkPath = context.applicationInfo.sourceDir
        val missing = DexFeatureCache.prefetch(context, apkPath, FEATURE_NAMES)
        if (missing.isEmpty()) return
        DexFeatureCache.withLazyBridge(apkPath) {
            if (FEATURE_NAVIGATION_FRAGMENT_RELOAD in missing) resolveNavigationFragmentReload(context)
            if (FEATURE_NIGHT_MODE_TRANSITION in missing) resolveNightModeTransition(context)
            if (FEATURE_NIGHT_MODE_SHADE in missing) resolveNightModeShade(context)
        }
    }

    /** 機能: navigation_fragment_reload */
    fun resolveNavigationFragmentReload(context: Context): NavigationFragmentReloadBindings? {
        val raw = DexFeatureCache.resolve(context, context.applicationInfo.sourceDir, FEATURE_NAVIGATION_FRAGMENT_RELOAD) { bridge ->
            val callback = bridge.findClass {
                searchPackages("com.android.systemui.fragments")
                matcher {
                    className("$HOST_STATE_CLASS\$", StringMatchType.StartsWith)
                    interfaces { add("java.lang.Runnable") }
                    fields {
                        add { type = HOST_STATE_CLASS }
                        add { type = "android.content.res.Configuration" }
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

            val hostField = callback.fields.singleOrNull { it.typeName == HOST_STATE_CLASS }?.name ?: return@resolve null
            val configField = callback.fields.singleOrNull { it.typeName == "android.content.res.Configuration" }?.name
                ?: return@resolve null

            mapOf(
                "callback" to callback.name,
                "hostField" to hostField,
                "configField" to configField,
            )
        } ?: return null

        return NavigationFragmentReloadBindings(
            callbackClass = raw["callback"] ?: return null,
            hostField = raw["hostField"] ?: return null,
            configField = raw["configField"] ?: return null,
        )
    }

    /** 機能: night_mode_transition */
    fun resolveNightModeTransition(context: Context): NightModeTransitionBindings? {
        val raw = DexFeatureCache.resolve(context, context.applicationInfo.sourceDir, FEATURE_NIGHT_MODE_TRANSITION) { bridge ->
            val startMethod = bridge.findMethod {
                searchPackages("com.android.wm.shell.transition")
                matcher {
                    declaredClass = DEFAULT_TRANSITION_HANDLER
                    name = "startRotationAnimation"
                    paramCount = 7
                }
            }.singleOrNull() ?: return@resolve null

            val buildMethod = bridge.findMethod {
                searchPackages("com.android.wm.shell.transition")
                matcher {
                    declaredClass = SCREEN_ROTATION_ANIMATION
                    name = "buildAnimation"
                    paramCount = 5
                }
            }.singleOrNull() ?: return@resolve null

            val startCallback = startMethod.paramTypeNames.getOrNull(5) ?: return@resolve null
            val buildCallback = buildMethod.paramTypeNames.getOrNull(0) ?: return@resolve null
            mapOf(
                "startCallback" to startCallback,
                "buildCallback" to buildCallback,
            )
        } ?: return null

        return NightModeTransitionBindings(
            startCallbackParamType = raw["startCallback"] ?: return null,
            buildCallbackParamType = raw["buildCallback"] ?: return null,
        )
    }

    /** 機能: night_mode_shade */
    fun resolveNightModeShade(context: Context): NightModeShadeBindings? {
        val raw = DexFeatureCache.resolve(context, context.applicationInfo.sourceDir, FEATURE_NIGHT_MODE_SHADE) { bridge ->
            val listener = bridge.findClass {
                searchPackages("com.android.systemui.statusbar.notification.stack")
                matcher {
                    className("$STACK_CONTROLLER_CLASS\$", StringMatchType.StartsWith)
                    fields {
                        add {
                            name = "this\$0"
                            type = STACK_CONTROLLER_CLASS
                        }
                    }
                    methods {
                        add {
                            name = "onUiModeChanged"
                            paramCount = 0
                            returnType = "void"
                        }
                    }
                }
            }.singleOrNull()?.name ?: return@resolve null

            mapOf("listener" to listener)
        } ?: return null

        return NightModeShadeBindings(raw["listener"] ?: return null)
    }
}
