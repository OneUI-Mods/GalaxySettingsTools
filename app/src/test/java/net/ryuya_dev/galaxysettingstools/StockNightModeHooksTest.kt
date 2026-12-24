package net.ryuya_dev.galaxysettingstools

import android.app.UiModeManager
import android.view.View
import androidx.lifecycle.MutableLiveData
import com.samsung.android.settings.display.controller.SecDarkModePreferenceController
import com.samsung.android.settings.display.controller.`SecDarkModePreferenceController$1` as NightModeCallback
import com.samsung.android.settings.widget.SecHorizontalRadioPreference
import com.samsung.android.settings.widget.`SecHorizontalRadioPreference$$ExternalSyntheticLambda2` as ClickListener
import net.ryuya_dev.galaxysettingstools.compat.SettingsDexResolvers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Method

class StockNightModeHooksTest {
    private class RadioWithoutListener {
        @JvmField val mCurrentValue: MutableLiveData<String>? = null
    }

    private class RadioWithDifferentValue {
        @JvmField val mCurrentValue: String? = null
    }

    private class CallbackWithoutManager : Runnable {
        @JvmField val `val$value`: Int = 0
        override fun run() = Unit
    }

    private class RenamedCallback : Runnable {
        @JvmField val manager: UiModeManager? = null
        @JvmField val mode: Int = 0
        override fun run() = Unit
    }

    /** 機種ごとに異なるクラスだけを差し替え、フィールドの型には実際の完全修飾名を使う。 */
    private fun firmware(vararg overrides: Pair<String, Class<*>?>): ClassLoader {
        val replacements = overrides.toMap()
        return object : ClassLoader(StockNightModeHooksTest::class.java.classLoader) {
            override fun loadClass(name: String): Class<*> {
                if (name !in replacements) return super.loadClass(name)
                return replacements[name] ?: throw ClassNotFoundException(name)
            }
        }
    }

    private val run = NightModeCallback::class.java.getDeclaredMethod("run")
    private val setNightMode = UiModeManager::class.java.getDeclaredMethod("setNightMode", Int::class.javaPrimitiveType)
    private val onClick = ClickListener::class.java.getDeclaredMethod("onClick", View::class.java)
    private val coreHooks = listOf(run to "run", setNightMode to "setNightMode")
    private val hooks = mutableListOf<Pair<Method, String>>()
    private val deoptimized = mutableListOf<Method>()
    private val warnings = mutableListOf<Throwable>()

    private fun install(
        loader: ClassLoader = firmware(),
        dex: SettingsDexResolvers.StockNightModeCoreBindings? = null,
        beforeHook: (Method) -> Unit = {},
        beforeDeoptimize: (Method) -> Unit = {},
    ) {
        val core = StockNightModeHooks.resolveCoreBindings(loader, dex)
        assertEquals(UiModeManager::class.java, core.managerField.type)
        assertEquals(Int::class.javaPrimitiveType, core.modeField.type)
        StockNightModeHooks.installHooks(
            core = core,
            resolveRapidClick = { StockNightModeHooks.resolveRapidClickBindings(loader) },
            runHook = "run",
            setNightModeHook = "setNightMode",
            clickHook = { "onClick" },
            aroundMethod = { method, hook ->
                beforeHook(method)
                hooks += method to hook
            },
            deoptimize = { method ->
                beforeDeoptimize(method)
                deoptimized += method
            },
            onRapidClickSkipped = { warnings += it },
        )
    }

    private fun assertOnlyCoreInstalled(): Throwable {
        assertEquals(coreHooks, hooks)
        assertEquals(listOf(run), deoptimized)
        return warnings.single()
    }

    @Test
    fun listenerPresentInstallsCoreAndRapidClick() {
        val loader = firmware()
        val rapid = StockNightModeHooks.resolveRapidClickBindings(loader)
        assertEquals("mViewBoundListener", rapid.viewBinding.name)
        assertEquals(SecDarkModePreferenceController::class.java, rapid.boundController.type)
        assertEquals(SecHorizontalRadioPreference::class.java, rapid.clickedPreference.type)
        assertEquals("getValue", rapid.readValue.name)

        install(loader)

        assertEquals(coreHooks + (onClick to "onClick"), hooks)
        assertEquals(listOf(run, onClick), deoptimized)
        assertTrue(warnings.isEmpty())
    }

    @Test
    fun missingViewBoundListenerSkipsOnlyRapidClick() {
        install(firmware(SecHorizontalRadioPreference::class.java.name to RadioWithoutListener::class.java))

        val warning = assertOnlyCoreInstalled()
        assertTrue(warning is NoSuchFieldException)
        assertTrue(warning.message.orEmpty().contains("mViewBoundListener"))
    }

    @Test
    fun missingRadioStillUsesCallbackResolvedByDexKit() {
        val loader = firmware(SecHorizontalRadioPreference::class.java.name to null)
        val callback = RenamedCallback::class.java
        val dex = SettingsDexResolvers.StockNightModeCoreBindings(callback.name, "manager", "mode")

        install(loader, dex)

        val renamedRun = callback.getDeclaredMethod("run")
        assertEquals(listOf(renamedRun to "run", setNightMode to "setNightMode"), hooks)
        assertEquals(listOf(renamedRun), deoptimized)
        assertTrue(warnings.single() is ClassNotFoundException)
    }

    @Test
    fun missingManagerFailsCoreContractBeforeRegistration() {
        val loader = firmware(NightModeCallback::class.java.name to CallbackWithoutManager::class.java)
        val failure = assertThrows(IllegalStateException::class.java) { install(loader) }

        assertTrue(failure.message.orEmpty().contains("val\$uiModeManager:Landroid/app/UiModeManager;"))
        assertTrue(hooks.isEmpty())
        assertTrue(deoptimized.isEmpty())
        assertTrue(warnings.isEmpty())
    }

    @Test
    fun differentCurrentValueTypeDoesNotBlockCore() {
        install(firmware(SecHorizontalRadioPreference::class.java.name to RadioWithDifferentValue::class.java))

        val warning = assertOnlyCoreInstalled()
        assertTrue(warning is IllegalStateException)
        assertTrue(warning.message.orEmpty().contains("mCurrentValue:Landroidx/lifecycle/MutableLiveData;"))
    }

    @Test
    fun missingClickLambdaDoesNotBlockCore() {
        install(firmware(ClickListener::class.java.name to null))

        assertTrue(assertOnlyCoreInstalled() is ClassNotFoundException)
    }

    @Test
    fun clickRegistrationFailureDoesNotBlockCore() {
        val failure = IllegalStateException()
        install(beforeHook = { if (it == onClick) throw failure })

        assertSame(failure, assertOnlyCoreInstalled())
    }

    @Test
    fun clickDeoptimizationFailureDoesNotBlockCore() {
        val failure = IllegalStateException()
        install(beforeDeoptimize = { if (it == onClick) throw failure })

        assertEquals(coreHooks + (onClick to "onClick"), hooks)
        assertEquals(listOf(run), deoptimized)
        assertSame(failure, warnings.single())
    }

    @Test
    fun nightModeLookupIsPreparedWithoutExtendedFeatures() {
        val features = SettingsDexResolvers.featureNames(includeExtended = false)
        assertTrue("stock_night_mode" in features)
        assertTrue("stock_night_mode_rapid_click" in features)
    }
}
