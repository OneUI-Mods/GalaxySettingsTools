package net.ryuya_dev.galaxysettingstools

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Process
import android.os.SystemClock
import android.view.animation.Animation
import android.view.animation.PathInterpolator
import android.view.animation.Transformation
import java.util.concurrent.atomic.AtomicReference

internal data class NightModeFadeCue(val mode: Int, val requestedAt: Long) {
    companion object {
        const val ACTION = "net.ryuya_dev.galaxysettingstools.action.NIGHT_MODE_FADE_CUE"
        const val SENDER_PERMISSION = "android.permission.WRITE_SECURE_SETTINGS"
        private const val MODE = "mode"
        private const val TIME = "requested_at"
        const val MAX_HANDOFF_DELAY = 255L

        // This runs in Samsung Settings' system-UID process.
        @SuppressLint("MissingPermission")
        fun send(context: Context, mode: Int, requestedAt: Long, onReady: (Long) -> Unit) {
            val result = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    onReady(resultCode.toLong().coerceIn(0L, MAX_HANDOFF_DELAY))
                }
            }
            try {
                context.sendOrderedBroadcastAsUser(
                    Intent(ACTION).setPackage("com.android.systemui")
                        .addFlags(Intent.FLAG_RECEIVER_REGISTERED_ONLY or Intent.FLAG_RECEIVER_FOREGROUND)
                        .putExtra(MODE, mode).putExtra(TIME, requestedAt),
                    Process.myUserHandle(), SENDER_PERMISSION, result, null, 0, null, null,
                )
            } catch (error: RuntimeException) {
                HookEntry.log("NIGHT_MODE_FADE_CUE_FAILED " + error.javaClass.simpleName)
                onReady(0L)
            }
        }

        fun read(intent: Intent): NightModeFadeCue? {
            if (intent.action != ACTION) return null
            val mode = intent.getIntExtra(MODE, Configuration.UI_MODE_NIGHT_UNDEFINED)
            val requestedAt = intent.getLongExtra(TIME, 0L)
            if (mode != Configuration.UI_MODE_NIGHT_YES && mode != Configuration.UI_MODE_NIGHT_NO ||
                SystemClock.uptimeMillis() - requestedAt !in 0L..1_200L
            ) return null
            return NightModeFadeCue(mode, requestedAt)
        }
    }
}

/** Runs on Shell's existing animation thread and keeps one snapshot throughout a reversal. */
internal class NightModeFade(
    uiMode: Int,
    private val fadeDuration: Long,
    private val latestCue: AtomicReference<NightModeFadeCue?>,
) : Animation() {
    val target = uiMode and Configuration.UI_MODE_NIGHT_MASK
    val origin = target xor Configuration.UI_MODE_NIGHT_MASK

    private val easing = PathInterpolator(0.24f, 0.13f, 0.26f, 1f)
    @Volatile private var progress = 0f
    private var lastFrame = 0L
    private var startedAt = 0L
    private var consumedCue: NightModeFadeCue? = null
    private var returning = false
    fun timeToReturn(cue: NightModeFadeCue): Int {
        if (finished || returnReady || cue.mode != origin) return 0
        // Leave time for the next Shell frame and its transaction before WM freezes the display.
        return (progress * fadeDuration + 36L).toLong()
            .coerceAtMost(NightModeFadeCue.MAX_HANDOFF_DELAY).toInt()
    }

    @Volatile var returnReady = false
    @Volatile var finished = false
    var atEndpoint = false
        private set

    init {
        // The normal path finishes at the endpoint. The bound also covers a lost config.
        duration = MAX_TRANSITION_MS
    }

    fun canMergeReturn(): Boolean {
        val cue = latestCue.get()
        return !finished && !returnReady && cue?.mode == origin && cue === consumedCueForMerge
    }

    @Volatile private var consumedCueForMerge: NightModeFadeCue? = null

    override fun getTransformation(currentTime: Long, outTransformation: Transformation): Boolean {
        if (startedAt == 0L) startedAt = SystemClock.uptimeMillis()
        if (currentTime >= duration) {
            outTransformation.alpha = if (returnReady) 1f else 0f
            atEndpoint = true
            return false
        }

        val cue = latestCue.get()
        val step = (currentTime - lastFrame).coerceAtLeast(0).toFloat() / fadeDuration
        lastFrame = currentTime
        val newDirection = if (!returnReady && cue != null &&
            cue.requestedAt >= startedAt && cue !== consumedCue
        ) {
            consumedCue = cue
            val reverse = cue.mode == origin
            consumedCueForMerge = if (reverse) cue else null
            reverse
        } else {
            returning
        }
        if (newDirection != returning) {
            returning = newDirection
            if (returning) HookEntry.log("NIGHT_MODE_SNAPSHOT_RETARGET")
        } else {
            progress = (progress + if (returnReady || returning) -step else step).coerceIn(0f, 1f)
        }
        outTransformation.alpha = 1f - easing.getInterpolation(progress)
        atEndpoint = if (returnReady) progress <= 0f else !returning && progress >= 1f
        return !atEndpoint
    }

    private companion object {
        const val MAX_TRANSITION_MS = 1_100L
    }
}
