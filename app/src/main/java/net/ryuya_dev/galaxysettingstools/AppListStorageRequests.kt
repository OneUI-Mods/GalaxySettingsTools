package net.ryuya_dev.galaxysettingstools

import android.os.Handler
import java.lang.reflect.Field

/** Access the native ApplicationsState session flag without starting a second scan. */
internal class AppListStorageRequests(loader: ClassLoader, adapter: Class<*>) {
    private val session = adapter.field("mSession")
    val sessionType: Class<*> = session.type
    private val flags = sessionType.field("mFlags")
    private val inventory = adapter.field("mState")
    private val state = loader.loadClass("com.android.settingslib.applications.ApplicationsState")
    private val entries = state.field("mEntriesMap")
    private val backgroundHandler = state.field("mBackgroundHandler")

    /** Return the previous request, if the native adapter still has an inventory session. */
    fun setRequested(adapter: Any, requested: Boolean): Boolean? {
        val current = session.get(adapter) ?: return null
        val apps = inventory.get(adapter) ?: return null
        val lock = entries.get(apps) ?: return null
        return synchronized(lock) {
            val old = flags.getInt(current)
            val updated = if (requested) old or REQUEST_STORAGE_SIZES else old and REQUEST_STORAGE_SIZES.inv()
            if (old != updated) flags.setInt(current, updated)
            old and REQUEST_STORAGE_SIZES != 0
        }
    }

    fun requestScan(adapter: Any) {
        val apps = inventory.get(adapter) ?: return
        val handler = backgroundHandler.get(apps) as? Handler ?: return
        // ApplicationsState uses the same code when continuing its existing per-package scan.
        if (!handler.hasMessages(LOAD_SIZES)) handler.sendEmptyMessage(LOAD_SIZES)
    }

    private fun Class<*>.field(name: String): Field = getDeclaredField(name).apply { isAccessible = true }

    private companion object {
        const val REQUEST_STORAGE_SIZES = 4
        const val LOAD_SIZES = 7
    }
}
