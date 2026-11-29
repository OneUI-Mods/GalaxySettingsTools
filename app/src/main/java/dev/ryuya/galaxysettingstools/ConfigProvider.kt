package dev.ryuya.galaxysettingstools

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Process

/** No host API accepts package names, AppOps values, or other privileged requests. */
class ConfigProvider : ContentProvider() {
    override fun onCreate() = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val host = Binder.getCallingUid() == Process.SYSTEM_UID && callingPackage == HookEntry.SETTINGS
        if (!host && Binder.getCallingUid() != Process.myUid()) throw SecurityException("Settings only")
        val prefs = requireNotNull(context).getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return when (method) {
            "read" -> Bundle().apply {
                putBoolean("enabled", prefs.getBoolean(ANIMATION, true))
                putBoolean("configured", prefs.contains(ANIMATION))
            }
            "migrate" -> {
                if (host && !prefs.contains(ANIMATION)) {
                    prefs.edit().putBoolean(ANIMATION, extras?.getBoolean("enabled", true) ?: true).apply()
                }
                Bundle.EMPTY
            }
            "ready" -> {
                if (host) prefs.edit().putInt("active_version", BuildConfig.VERSION_CODE)
                    .putInt("boot", android.provider.Settings.Global.getInt(
                        requireNotNull(context).contentResolver, android.provider.Settings.Global.BOOT_COUNT, -1,
                    )).apply()
                Bundle.EMPTY
            }
            else -> null
        }
    }

    override fun query(uri: Uri, p: Array<String>?, s: String?, a: Array<String>?, sort: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri = throw SecurityException("Read only")
    override fun update(uri: Uri, values: ContentValues?, s: String?, a: Array<String>?): Int = throw SecurityException("Read only")
    override fun delete(uri: Uri, s: String?, a: Array<String>?): Int = throw SecurityException("Read only")

    companion object {
        val URI: Uri = Uri.parse("content://dev.ryuya.galaxysettingstools.config/settings")
        const val PREFS = "settings_tools"
        const val ANIMATION = "animation_editor"
        private val OLD = Uri.parse("content://dev.ryuya.oneuihometweaks.config/modes")

        fun animationEnabled(context: Context): Boolean {
            val resolver = context.contentResolver
            val reply = requireNotNull(resolver.call(URI, "read", null, null))
            if (reply.getBoolean("configured")) return reply.getBoolean("enabled")
            val migrated = runCatching {
                resolver.query(OLD, null, null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getInt(cursor.getColumnIndexOrThrow("enabled")) != 0 &&
                        cursor.getInt(cursor.getColumnIndexOrThrow("settings_enabled")) != 0 else null
                }
            }.getOrNull() ?: return reply.getBoolean("enabled", true)
            resolver.call(URI, "migrate", null, Bundle().apply { putBoolean("enabled", migrated) })
            return migrated
        }
    }
}

internal object HostStatus {
    fun report(context: Context?, state: String?, detail: String?) {
        if (context != null) HookEntry.log("ANIMATION_EDITOR $state ${detail.orEmpty()}")
    }
}
