package net.ryuya_dev.galaxysettingstools

import android.util.Log
import dev.ryuya.xposedkit.AutoDeoptSession
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import net.ryuya_dev.galaxysettingstools.compat.DexSymbols
import net.ryuya_dev.galaxysettingstools.compat.compatibleDeclaredMethod
import java.lang.reflect.Executable
import java.lang.reflect.Method
import java.util.concurrent.ConcurrentHashMap

/** API 102 のフックチェーンをモジュール内の呼び出し形式に変換する。 */
object ModernHook {
    @Volatile private var module: XposedModule? = null
    @Volatile private var deoptSession: AutoDeoptSession? = null
    private fun registrationScope() = SystemUiHookScopes.bound()
    private val systemUiDeoptimized = ConcurrentHashMap.newKeySet<Executable>()

    @JvmStatic
    fun attach(value: XposedModule) {
        check(value.apiVersion >= XposedInterface.API_102) { "Xposed API 102 is required" }
        module = value
    }

    internal fun beginDeoptSession(loader: ClassLoader, feature: String): AutoDeoptSession {
        retireDeoptSession()
        val currentModule = requireModule()
        return AutoDeoptSession(
            module = currentModule,
            loader = loader,
            moduleInfo = currentModule.moduleApplicationInfo,
            moduleVersion = BuildConfig.VERSION_CODE,
            feature = feature,
            logTag = "GalaxySettingsTools",
            onDiagnostic = { _, message -> log("AUTO_DEOPT $message") },
            onError = { message, error -> log("AUTO_DEOPT_ERR $message: ${error.javaClass.simpleName}") },
        ).also { deoptSession = it }
    }

    internal fun retireDeoptSession() {
        deoptSession?.retire()
        deoptSession = null
    }

    @JvmStatic fun apiVersion(): Int = requireModule().apiVersion

    @JvmStatic
    fun frameworkDescription(): String =
        requireModule().let {
            "${it.frameworkName} ${it.frameworkVersion}"
        }

    @JvmStatic
    @Throws(ClassNotFoundException::class)
    fun findClass(name: String, loader: ClassLoader?): Class<*> =
        DexSymbols.findClass(name, false, loader)

    @JvmStatic
    fun findAndHookMethod(owner: Class<*>, name: String, vararg signature: Any?): Handle {
        val callback =
            signature.lastOrNull() as? Callback
                ?: throw IllegalArgumentException("Last argument must be a callback")
        val parameters = Array(signature.size - 1) { signature[it] as Class<*> }
        try {
            val method = owner.compatibleDeclaredMethod(name, *parameters)
            method.isAccessible = true
            return hookMethod(method, callback)
        } catch (error: NoSuchMethodException) {
            throw IllegalStateException("${owner.name}#$name signature changed", error)
        }
    }

    @JvmStatic
    fun hookMethod(executable: Executable, callback: Callback): Handle {
        return aroundMethod(executable) { chain ->
            val param = Param(chain)
            callback.before(param)
            param.proceed(chain)
            callback.after(param)
            param.resultOrThrow()
        }
    }

    fun interface Around {
        @Throws(Throwable::class) fun run(chain: XposedInterface.Chain): Any?
    }

    @JvmStatic
    fun aroundMethod(executable: Executable, around: Around): Handle {
        return aroundMethod(executable, XposedInterface.PRIORITY_DEFAULT, around = around)
    }

    internal fun aroundMethod(
        executable: Executable,
        priority: Int,
        exceptionMode: XposedInterface.ExceptionMode = XposedInterface.ExceptionMode.PROTECTIVE,
        around: Around,
    ): Handle {
        val scope = registrationScope()
        val handle = requireModule()
            .hook(executable)
            .setPriority(priority)
            .setExceptionMode(exceptionMode)
            .intercept { chain ->
                if (scope == null) around.run(chain)
                else SystemUiHookScopes.dispatch(scope, { chain.proceed() }) { around.run(chain) }
            }
        if (executable is Method) deoptSession?.record(executable)
        val registered = Handle { handle.unhook() }
        return scope?.track(registered) ?: registered
    }

    internal fun afterGenerationActivation(action: () -> Unit) {
        val scope = registrationScope()
        if (scope == null) action() else scope.afterActivation(action)
    }

    internal fun onGenerationRetired(action: () -> Unit) {
        registrationScope()?.onRetire(action)
    }

    @JvmStatic
    fun hookAllConstructors(owner: Class<*>, callback: Callback): List<Handle> {
        val installed = mutableListOf<Handle>()
        try {
            for (constructor in owner.declaredConstructors) {
                constructor.isAccessible = true
                installed += hookMethod(constructor, callback)
            }
            return installed
        } catch (error: Throwable) {
            installed.forEach { it.unhook() }
            when (error) {
                is RuntimeException -> throw error
                is Error -> throw error
                else -> throw IllegalStateException(error)
            }
        }
    }

    @JvmStatic
    fun deoptimize(executable: Executable): Boolean {
        val session = deoptSession
        if (session == null && registrationScope() == null) return requireModule().deoptimize(executable)
        if (executable in systemUiDeoptimized) return true
        val success = if (session != null) {
            session.deoptimizeSync(listOf(executable)) > 0
        } else {
            requireModule().deoptimize(executable)
        }
        if (success) systemUiDeoptimized.add(executable)
        return success
    }

    @JvmStatic
    fun log(message: String) {
        module?.log(Log.INFO, "GalaxySettingsTools", message)
    }

    fun interface Handle {
        fun unhook()
    }

    abstract class Callback {
        @Throws(Throwable::class) protected open fun beforeHookedMethod(param: Param) {}

        @Throws(Throwable::class) protected open fun afterHookedMethod(param: Param) {}

        internal fun before(param: Param) = beforeHookedMethod(param)

        internal fun after(param: Param) = afterHookedMethod(param)
    }

    class Param(chain: XposedInterface.Chain) {
        @JvmField val thisObject: Any? = chain.thisObject
        @JvmField val args: Array<Any?> = chain.args.toTypedArray()
        private var result: Any? = null
        private var throwable: Throwable? = null
        private var returnEarly = false
        private val extras = mutableMapOf<String, Any?>()

        fun hasThrowable(): Boolean = throwable != null

        fun getResult(): Any? = result

        fun setResult(value: Any?) {
            result = value
            throwable = null
            returnEarly = true
        }

        fun setObjectExtra(key: String, value: Any?) {
            extras[key] = value
        }

        fun getObjectExtra(key: String): Any? = extras[key]

        internal fun proceed(chain: XposedInterface.Chain) {
            if (returnEarly) return
            try {
                result = chain.proceed(args)
            } catch (error: Throwable) {
                throwable = error
            }
        }

        internal fun resultOrThrow(): Any? {
            throwable?.let { throw it }
            return result
        }
    }

    @JvmStatic
    private fun requireModule(): XposedModule =
        checkNotNull(module) { "Modern Xposed module is not attached" }
}
