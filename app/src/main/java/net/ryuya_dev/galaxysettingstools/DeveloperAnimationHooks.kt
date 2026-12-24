package net.ryuya_dev.galaxysettingstools

import android.app.Activity
import android.app.Application
import android.app.Application.ActivityLifecycleCallbacks
import android.content.Context
import android.database.ContentObserver
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import dev.ryuya.xposedkit.snapshotValues
import net.ryuya_dev.galaxysettingstools.compat.DexSymbols
import net.ryuya_dev.galaxysettingstools.compat.SettingsDexResolvers
import net.ryuya_dev.galaxysettingstools.compat.compatibleDeclaredField
import net.ryuya_dev.galaxysettingstools.compat.compatibleDeclaredMethod
import net.ryuya_dev.galaxysettingstools.compat.compatibleMethod
import net.ryuya_dev.galaxysettingstools.compat.compatibleName
import java.lang.Boolean as JavaBoolean
import java.lang.ref.WeakReference
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.ArrayList
import java.util.WeakHashMap
import kotlin.jvm.JvmField
import kotlin.jvm.JvmStatic
import kotlin.math.abs

/** 設定アプリの標準コントローラーを通じてアニメーション倍率を細かく調整する。 */
class DeveloperAnimationHooks {
    private val bindings: MutableMap<Any?, DeveloperAnimationHooks.Binding?> =
        WeakHashMap<Any?, DeveloperAnimationHooks.Binding?>()
    private val hooks: MutableList<ModernHook.Handle?> = ArrayList<ModernHook.Handle?>()
    private val main: Handler = Handler(Looper.getMainLooper())
    private var context: Context? = null
    private var enabled: Boolean = false
    private var waitingForConfig = false
    private var failed: Boolean = false
    private var dialog: AnimationScaleDialog? = null
    private var configObserver: ContentObserver? = null
    private var activityCallbacks: ActivityLifecycleCallbacks? = null
    private var resolvedUpdateMethods: List<String> = UPDATE?.filterNotNull().orEmpty()

    fun readyForHotReload(): Boolean = dialog?.showing() != true

    fun liveControllers(): Array<WeakReference<Any?>> =
        bindings.snapshotValues().mapNotNull { it?.controller }.filter { it.get() != null }.toTypedArray()

    fun reattachControllers(controllers: Array<*>) {
        for (reference in controllers) {
            val controller = (reference as? WeakReference<*>)?.get() ?: continue
            val index = CONTROLLERS!!.indexOf(controller.javaClass.compatibleName().substringAfterLast('.'))
            if (index >= 0) {
                val update = controller.javaClass.compatibleDeclaredMethod(resolvedUpdateMethods[index])
                update.isAccessible = true
                update.invoke(controller)
            }
        }
    }

    fun close() {
        failed = true
        enabled = false
        waitingForConfig = false
        closeDialog()
        releaseListeners()
        hooks.toList().also { hooks.clear() }.forEach { hook -> runCatching { hook?.unhook() } }
        context = null
    }

    private fun releaseListeners() {
        main.removeCallbacksAndMessages(null)
        configObserver?.let { observer ->
            configObserver = null
            runCatching { context?.contentResolver?.unregisterContentObserver(observer) }
                .onFailure { HookEntry.log("ANIMATION_EDITOR_RETIRE $it") }
        }
        activityCallbacks?.let { callbacks ->
            activityCallbacks = null
            runCatching { (context as? Application)?.unregisterActivityLifecycleCallbacks(callbacks) }
                .onFailure { HookEntry.log("ANIMATION_EDITOR_RETIRE $it") }
        }
        bindings.clear()
    }

    fun install(context: Application, loader: ClassLoader?): Boolean {
        this.context = context
        try {
            if (!HookEntry.supportsPlatform()) {
                throw UnsupportedOperationException("Unreviewed Settings contract")
            }
            val preference = DexSymbols.findClass("androidx.preference.Preference", false, loader)
            val access = PreferenceAccess(preference)
            val dialogPreference =
                DexSymbols.findClass("androidx.preference.DialogPreference", false, loader)
            val click = dialogPreference.compatibleDeclaredMethod("onClick")
            check(click.returnType == Void.TYPE)
            val controllerNames = DeveloperAnimationHooks.CONTROLLERS!!.filterNotNull()
            resolvedUpdateMethods = SettingsDexResolvers.resolveDeveloperAnimation(context, controllerNames)
                ?.updateMethods
                ?: DeveloperAnimationHooks.UPDATE!!.filterNotNull()
            for (i in controllerNames.indices) {
                val index: Int = i
                val owner =
                    DexSymbols.findClass(
                        "com.android.settings.development." + controllerNames[i],
                        false,
                        loader,
                    )
                val update = owner.compatibleDeclaredMethod(resolvedUpdateMethods[i])
                val changed =
                    owner.compatibleDeclaredMethod(
                        "onPreferenceChange",
                        preference,
                        Any::class.java,
                    )
                val selected = requireNotNull(DeveloperAnimationHooks.field(owner, "mPreference"))
                val manager = requireNotNull(DeveloperAnimationHooks.field(owner, "mWindowManager"))
                check(manager.type.name == "android.view.IWindowManager")
                val read =
                    manager
                        .getType()
                        .compatibleMethod("getAnimationScale", Int::class.javaPrimitiveType)
                check(update.returnType == Void.TYPE && changed.returnType == Boolean::class.javaPrimitiveType)
                check(preference.isAssignableFrom(selected.type) && read.returnType == Float::class.javaPrimitiveType)
                hooks.add(
                    ModernHook.hookMethod(
                        update,
                        object : ModernHook.Callback() {
                            override fun afterHookedMethod(call: ModernHook.Param) {
                                if (failed || call.hasThrowable()) return
                                try {
                                    val owner = call.thisObject ?: return
                                    val item = selected.get(owner) ?: return
                                    if (DeveloperAnimationHooks.KEYS!![index] != access.key.invoke(item)) return
                                    if (configObserver == null) startConfig(context)
                                    if (failed) return
                                    val binding = bindings[item]?.takeIf { it.controller.get() === owner }
                                        ?: Binding(item, owner, index, manager, read, changed, update, access)
                                            .also { bindings[item] = it }
                                    if (enabled) binding.summary()
                                } catch (error: Exception) {
                                    fail(error)
                                }
                            }
                        },
                    )
                )
                ModernHook.deoptimize(update)
            }
            hooks.add(
                ModernHook.hookMethod(
                    click,
                    object : ModernHook.Callback() {
                        override fun beforeHookedMethod(call: ModernHook.Param) {
                            if (!enabled || failed) return
                            val binding = bindings[call.thisObject] ?: return
                            try {
                                if (dialog != null && dialog!!.showing()) {
                                    call.setResult(null)
                                    return
                                }
                                val host = access.context.invoke(call.thisObject) as Context
                                val title = access.title.invoke(call.thisObject) as? CharSequence
                                dialog =
                                    AnimationScaleDialog(
                                        host,
                                        title,
                                        binding.value(),
                                        AnimationScaleDialog.Save { value: String? ->
                                            binding.save(value)
                                        },
                                    )
                                dialog!!.show()
                                call.setResult(null)
                            } catch (error: Exception) {
                                fail(error)
                            }
                        }
                    },
                )
            )
            HookEntry.log("ANIMATION_EDITOR_READY sdk=${Build.VERSION.SDK_INT}")
            return !failed
        } catch (error: Exception) {
            fail(error)
            return false
        }
    }

    private fun startConfig(context: Application) {
        val callbacks = object : ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityResumed(activity: Activity) {
                if (waitingForConfig) readConfig()
            }
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = closeDialog()
            override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        }
        context.registerActivityLifecycleCallbacks(callbacks)
        activityCallbacks = callbacks
        val observer = object : ContentObserver(main) {
            override fun onChange(self: Boolean) = readConfig()
        }
        context.contentResolver.registerContentObserver(ConfigProvider.URI, false, observer)
        configObserver = observer
        readConfig()
    }

    private fun closeDialog() {
        val current = dialog ?: return
        dialog = null
        runCatching { current.dismiss() }.onFailure { HookEntry.log("ANIMATION_EDITOR_RETIRE $it") }
    }

    private fun readConfig() {
        if (failed) return
        val host = context ?: return
        val selected = try {
            ConfigProvider.animationEnabled(host)
        } catch (error: Exception) {
            // APK 更新中にプロバイダーが一時的に消えた場合はフックを維持し、設定変更通知か画面復帰時に再試行する。
            enabled = false
            waitingForConfig = true
            closeDialog()
            HostStatus.report(host, "WAITING", "Animation editor configuration: ${error.message ?: error.javaClass.simpleName}")
            HookEntry.log("ANIMATION_EDITOR_CONFIG_UNAVAILABLE $error")
            return
        }
        val changed = enabled != selected
        val recovering = waitingForConfig
        waitingForConfig = false
        try {
            enabled = selected
            if (!enabled) closeDialog()
            if (changed || recovering) {
                bindings.snapshotValues().forEach { binding ->
                    if (enabled) binding?.summary() else binding?.refresh()
                }
                HostStatus.report(host, if (enabled) "ACTIVE" else "OFF", "Developer animation scale editor")
            }
        } catch (error: Exception) {
            fail(error)
        }
    }

    private fun fail(error: Exception) {
        failed = true
        enabled = false
        waitingForConfig = false
        closeDialog()
        releaseListeners()
        hooks.toList().also { hooks.clear() }.forEach { hook -> runCatching { hook?.unhook() } }
        val cause = error.cause ?: error
        HostStatus.report(
            context,
            if (error is UnsupportedOperationException) "UNSUPPORTED" else "ERROR",
            "Animation editor: ${cause.javaClass.simpleName}" +
                (cause.message?.let { ": $it" } ?: ""),
        )
        HookEntry.log("ANIMATION_EDITOR_DISABLED " + error)
    }

    private class PreferenceAccess(type: Class<*>) {
        val key = type.compatibleMethod("getKey")
        val context = type.compatibleMethod("getContext")
        val title = type.compatibleMethod("getTitle")
        val setSummary = type.compatibleMethod("setSummary", CharSequence::class.java)
        val isEnabled = type.compatibleMethod("isEnabled")
    }

    private class Binding(
        preference: Any?,
        controller: Any?,
        index: Int,
        manager: Field,
        read: Method,
        changed: Method,
        update: Method,
        private val access: PreferenceAccess,
    ) {
        @JvmField val preference: WeakReference<Any?>
        @JvmField val controller: WeakReference<Any?>
        @JvmField val index: Int
        @JvmField val manager: Field
        @JvmField val read: Method
        @JvmField val changed: Method
        @JvmField val update: Method

        init {
            this.preference = WeakReference<Any?>(preference)
            this.controller = WeakReference<Any?>(controller)
            this.index = index
            this.manager = manager
            this.read = read
            this.changed = changed
            this.update = update
        }

        @Throws(Exception::class)
        fun value(): Float {
            val owner = controller.get()
            checkNotNull(owner) { "Settings closed" }
            return read.invoke(manager.get(owner), index) as Float
        }

        @Throws(Exception::class)
        fun summary() {
            val item = preference.get()
            if (item == null) return
            val context = access.context.invoke(item) as Context
            val summary: String =
                (AnimationScaleValue.format(
                    AnimationScaleValue.ticks(value()),
                    context.resources.configuration.locales[0],
                ) + "×")
            access.setSummary.invoke(item, summary)
        }

        @Throws(Exception::class)
        fun refresh() {
            val owner = controller.get()
            if (owner != null) update.invoke(owner)
        }

        @Throws(Exception::class)
        fun save(value: String?) {
            val owner = controller.get()
            val item = preference.get()
            check(!(owner == null || item == null)) { "Settings closed" }
            check(JavaBoolean.TRUE == access.isEnabled.invoke(item)) {
                "Preference disabled"
            }
            check(JavaBoolean.TRUE == changed.invoke(owner, item, value)) {
                "Native change rejected"
            }
            check(!(abs(value() - value!!.toFloat()) > 0.0001f)) { "Native value not applied" }
        }
    }

    companion object {
        internal fun controllerNames(): List<String> = CONTROLLERS?.filterNotNull().orEmpty()

        private val CONTROLLERS: Array<String?>? =
            arrayOf<String?>(
                "WindowAnimationScalePreferenceController",
                "TransitionAnimationScalePreferenceController",
                "AnimatorDurationScalePreferenceController",
            )
        private val KEYS: Array<String?>? =
            arrayOf<String?>(
                "window_animation_scale",
                "transition_animation_scale",
                "animator_duration_scale_pref_key",
            )
        private val UPDATE: Array<String?>? =
            arrayOf<String?>(
                "updateAnimationScaleValue$2",
                "updateAnimationScaleValue$1",
                "updateAnimationScaleValue",
            )

        @JvmStatic
        @Throws(NoSuchFieldException::class)
        private fun field(owner: Class<*>?, name: String?): Field? {
            var type: Class<*>? = owner
            while (type != null) {
                try {
                    val value = type.compatibleDeclaredField(name)
                    value.setAccessible(true)
                    return value
                } catch (ignored: NoSuchFieldException) {}
                type = type.getSuperclass()
            }
            throw NoSuchFieldException(name)
        }
    }
}
