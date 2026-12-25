package net.ryuya_dev.galaxysettingstools

import android.content.SharedPreferences
import android.os.Process
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** ConfigProvider の呼び出し元 UID 検証とホスト別クラッシュ保護ブロック分離を検証するテスト。 */
class ConfigProviderPolicyTest {
    @Test
    fun callerVerificationAllowsNonSystemUidLauncherViaPackagesForUid() {
        // 非 SYSTEM_UID の One UI Home (Launcher) は getPackagesForUid ベースで許可される。
        assertTrue(
            ConfigProvider.isAllowedCallerPackages(
                callingUid = 10250,
                callerPackage = HookEntry.LAUNCHER,
                uidPackages = arrayOf(HookEntry.LAUNCHER),
            ),
        )
        // SYSTEM_UID の Settings / SystemUI も許可される。
        assertTrue(
            ConfigProvider.isAllowedCallerPackages(
                callingUid = Process.SYSTEM_UID,
                callerPackage = HookEntry.SYSTEM_UI,
                uidPackages = arrayOf("android", HookEntry.SETTINGS, HookEntry.SYSTEM_UI),
            ),
        )
        // 呼び出し元パッケージ名詐称は拒否される。
        assertFalse(
            ConfigProvider.isAllowedCallerPackages(
                callingUid = 10300,
                callerPackage = HookEntry.LAUNCHER,
                uidPackages = arrayOf("com.example.untrusted"),
            ),
        )
        // 未許可アプリは拒否される。
        assertFalse(
            ConfigProvider.isAllowedCallerPackages(
                callingUid = 10301,
                callerPackage = "com.example.other",
                uidPackages = arrayOf("com.example.other"),
            ),
        )
    }

    @Test
    fun hostBlockedStatesAreIsolatedBetweenSettingsSystemUiAndLauncher() {
        val prefs = InMemorySharedPreferences()
        val boot = 12

        // SystemUI と Launcher がブロックされ、Settings は正常起動 (blocked=false) した状況を再現。
        prefs.edit()
            .putBoolean(ConfigProvider.guardBlockedKey(HookEntry.SYSTEM_UI), true)
            .putInt(ConfigProvider.guardBlockedBootKey(HookEntry.SYSTEM_UI), boot)
            .putBoolean(ConfigProvider.guardBlockedKey(HookEntry.LAUNCHER), true)
            .putInt(ConfigProvider.guardBlockedBootKey(HookEntry.LAUNCHER), boot)
            .putBoolean(ConfigProvider.guardBlockedKey(HookEntry.SETTINGS), false)
            .remove(ConfigProvider.guardBlockedBootKey(HookEntry.SETTINGS))
            .commit()

        val blocked = ConfigProvider.blockedHosts(prefs, boot)
        assertEquals(setOf(HookEntry.SYSTEM_UI, HookEntry.LAUNCHER), blocked)

        // 別ブートの古いブロック記録は含まれない。
        assertTrue(ConfigProvider.blockedHosts(prefs, boot + 1).isEmpty())
    }

    @Test
    fun failedCommitRestoresEpochAndBlockedHosts() {
        val prefs = InMemorySharedPreferences()
        prefs.edit().putLong(ConfigProvider.GUARD_RESET_EPOCH, 17L)
            .putBoolean(ConfigProvider.guardBlockedKey(HookEntry.SETTINGS), true)
            .putInt(ConfigProvider.guardBlockedBootKey(HookEntry.SETTINGS), 7).apply()
        val previous = prefs.all
        prefs.commitSucceeds = false
        assertFalse(ConfigProvider.saveGuardReset(prefs, 41L))
        assertEquals(previous, prefs.all)
        prefs.commitSucceeds = true
        assertTrue(ConfigProvider.saveGuardReset(prefs, 11L))
        assertEquals(18L, prefs.getLong(ConfigProvider.GUARD_RESET_EPOCH, 0L))
        assertTrue(ConfigProvider.blockedHosts(prefs, 7).isEmpty())
    }

    /** 純粋 JVM テスト用の最小インメモリ SharedPreferences 実装。 */
    private class InMemorySharedPreferences : SharedPreferences {
        var commitSucceeds = true
        private val values = linkedMapOf<String, Any?>()

        override fun getAll(): MutableMap<String, *> = HashMap(values)
        override fun getString(key: String?, defValue: String?): String? = values[key] as? String ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getInt(key: String?, defValue: Int): Int = values[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = values[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = values[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = values[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = values.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val updates = linkedMapOf<String, Any?>()
            private val removals = linkedSetOf<String>()
            private var clearAll = false

            override fun putString(key: String?, value: String?) = apply { if (key != null) updates[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = this
            override fun putInt(key: String?, value: Int) = apply { if (key != null) updates[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) updates[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) updates[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) updates[key] = value }
            override fun remove(key: String?) = apply { if (key != null) removals += key }
            override fun clear() = apply { clearAll = true }
            override fun commit(): Boolean {
                apply()
                return commitSucceeds
            }
            override fun apply() {
                if (clearAll) values.clear()
                removals.forEach(values::remove)
                values.putAll(updates)
            }
        }
    }
}
