package net.ryuya_dev.galaxysettingstools

import androidx.picker.model.AppData
import com.samsung.android.settings.display.CameraCutoutFragment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class StockCameraCutoutHooksTest {
    private val namedTask = CameraCutoutFragment.CutoutAppListLoader::class.java
    private val legacyName = CameraCutoutFragment::class.java.name + "\$3"
    private val attempts = mutableListOf<String>()

    private class FoldStateListener {
        @JvmField val `this$0`: CameraCutoutFragment? = null
    }

    private class BuilderWithWrongReturnType {
        fun build(): Any? = null
    }

    /** 機種によるクラスの有無と役割の違いを再現し、タスク候補の検証順を記録する。 */
    private fun firmware(vararg overrides: Pair<String, Class<*>?>): ClassLoader {
        val replacements = overrides.toMap()
        return object : ClassLoader(StockCameraCutoutHooksTest::class.java.classLoader) {
            override fun loadClass(name: String): Class<*> {
                if (name.startsWith(CameraCutoutFragment::class.java.name + "\$")) attempts += name
                if (name !in replacements) return super.loadClass(name)
                return replacements[name] ?: throw ClassNotFoundException(name)
            }
        }
    }

    @Test
    fun namedLoaderWorksWithoutLegacyClass() {
        val loader = firmware(legacyName to null)
        assertEquals(namedTask.name, SettingsFeatureContracts.cameraCutout(loader))
    }

    @Test
    fun namedLoaderWorksWhenLegacyClassIsFoldStateListener() {
        val loader = firmware(legacyName to FoldStateListener::class.java)
        assertEquals(namedTask.name, SettingsFeatureContracts.cameraCutout(loader))
        assertEquals(listOf(namedTask.name), attempts)
    }

    @Test
    fun namedLoaderTakesPriorityWhenBothFallbacksMatch() {
        val loader = firmware(legacyName to namedTask)
        assertEquals(namedTask.name, SettingsFeatureContracts.cameraCutout(loader, ""))
        assertEquals(listOf(namedTask.name), attempts)
    }

    @Test
    fun validResolvedTaskTakesPriorityOverBothFallbacks() {
        val resolved = CameraCutoutFragment::class.java.name + "\$RenamedLoader"
        val loader = firmware(resolved to namedTask, legacyName to namedTask)
        assertEquals(resolved, SettingsFeatureContracts.cameraCutout(loader, resolved))
        assertEquals(listOf(resolved), attempts)
    }

    @Test
    fun invalidResolvedTaskFallsBackToNamedLoader() {
        val loader = firmware(legacyName to FoldStateListener::class.java)
        assertEquals(namedTask.name, SettingsFeatureContracts.cameraCutout(loader, legacyName))
        assertEquals(listOf(legacyName, namedTask.name), attempts)
    }

    @Test
    fun duplicateMissingCandidateIsTriedOnceBeforeLegacyFallback() {
        val loader = firmware(namedTask.name to null, legacyName to namedTask)
        assertEquals(legacyName, SettingsFeatureContracts.cameraCutout(loader, namedTask.name))
        assertEquals(listOf(namedTask.name, legacyName), attempts)
    }

    @Test
    fun foldStateListenerCannotReplaceMissingLoader() {
        val loader = firmware(namedTask.name to null, legacyName to FoldStateListener::class.java)
        assertThrows(IllegalStateException::class.java) { SettingsFeatureContracts.cameraCutout(loader) }
    }

    @Test
    fun validResolvedTaskStillRequiresExactBuilderReturnType() {
        val loader = firmware(AppData.ListAppDataBuilder::class.java.name to BuilderWithWrongReturnType::class.java)
        assertThrows(IllegalStateException::class.java) {
            SettingsFeatureContracts.cameraCutout(loader, namedTask.name)
        }
    }
}
