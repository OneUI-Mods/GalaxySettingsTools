package net.ryuya_dev.galaxysettingstools

import android.app.Application
import android.os.Looper
import android.os.SystemClock
import net.ryuya_dev.galaxysettingstools.compat.SettingsDexResolvers

internal object StockCameraCutoutHooks {
    fun install(app: Application, loader: ClassLoader) = runCatching {
        val dex = SettingsDexResolvers.resolveStockCameraCutout(app)
        val taskName = SettingsFeatureContracts.cameraCutout(loader, dex?.taskClass)
        val fragment = loader.loadClass("com.samsung.android.settings.display.CameraCutoutFragment")
        val task = loader.loadClass(taskName)
        val temporaryRows = fragment.getDeclaredField("mPackageListTemp").apply { isAccessible = true }
        val owner = task.getDeclaredField("this\$0").apply { isAccessible = true }
        val load = task.getDeclaredMethod("loadAppsList")
        val publish = task.getDeclaredMethod("onPostExecute", Any::class.java)
        val row = loader.loadClass("androidx.picker.model.AppInfoData")
        val builder = loader.loadClass("androidx.picker.model.AppData\$ListAppDataBuilder")
        val copyRow = builder.getConstructor(row)
        val buildRow = builder.declaredMethods.single {
            it.name == "build" && it.parameterCount == 0 && it.returnType == row
        }
        check(java.util.List::class.java.isAssignableFrom(load.returnType))

        // Only the main-thread publication of a completed initial scan can reuse its result.
        // A fold-state refresh uses mPackageList and continues through Samsung's original path.
        var publishingTask: Any? = null
        var publishingRows: List<*>? = null
        ModernHook.aroundMethod(load) reload@{ chain ->
            if (Looper.myLooper() != Looper.getMainLooper() || publishingTask !== chain.thisObject) {
                return@reload chain.proceed()
            }
            val rows = publishingRows ?: return@reload chain.proceed()
            val start = SystemClock.uptimeMillis()
            // Keep the adapter's mutable rows separate from the rows kept for fold-state refresh.
            // Reuse the bitmaps and labels already loaded for this profile.
            runCatching {
                rows.map { buildRow.invoke(copyRow.newInstance(it)) }
            }.fold(onSuccess = { copies ->
                @Suppress("UNCHECKED_CAST")
                val target = rows as MutableList<Any?>
                target.clear()
                target.addAll(copies)
                HookEntry.log("CUTOUT_LIST_REUSE rows=${copies.size} copyMs=${SystemClock.uptimeMillis() - start}")
                rows
            }, onFailure = { chain.proceed() })
        }
        ModernHook.aroundMethod(publish) deliver@{ chain ->
            if (Looper.myLooper() != Looper.getMainLooper()) return@deliver chain.proceed()
            val rows = chain.args[0] as? ArrayList<*> ?: return@deliver chain.proceed()
            val host = owner.get(chain.thisObject) ?: return@deliver chain.proceed()
            if (temporaryRows.get(host) !== rows) return@deliver chain.proceed()
            val prevTask = publishingTask
            val prevRows = publishingRows
            publishingTask = chain.thisObject
            publishingRows = rows
            try {
                chain.proceed()
            } finally {
                publishingRows = prevRows
                publishingTask = prevTask
            }
        }
        ModernHook.deoptimize(publish)
    }.onFailure { HookEntry.log("CUTOUT_LIST_HOOK ${it.javaClass.simpleName}: ${it.message}") }
}
