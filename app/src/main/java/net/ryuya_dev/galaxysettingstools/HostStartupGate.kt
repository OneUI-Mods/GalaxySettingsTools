package net.ryuya_dev.galaxysettingstools

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.UserManager

internal object HostStartupGate {
    fun unlocked(context: Context): Boolean =
        context.getSystemService(UserManager::class.java)?.isUserUnlocked == true

    fun whenUnlocked(app: Application, ready: () -> Unit) {
        if (unlocked(app)) {
            ready()
            return
        }
        val receiver = object : BroadcastReceiver() {
            private var delivered = false
            override fun onReceive(context: Context, intent: Intent) = checkUnlocked()
            fun checkUnlocked() {
                if (delivered || !unlocked(app)) return
                delivered = true
                app.unregisterReceiver(this)
                ready()
            }
        }
        app.registerReceiver(receiver, IntentFilter(Intent.ACTION_USER_UNLOCKED), Context.RECEIVER_NOT_EXPORTED)
        receiver.checkUnlocked()
    }
}
