package dev.ryuya.galaxysettingstools

import android.annotation.SuppressLint
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.SystemClock
import android.view.SurfaceControl
import java.util.concurrent.atomic.AtomicReference

internal class NightModeTransitionHooks private constructor() {
    private data class NightChange(val uiMode: Int, val deadline: Long)

    private val pending = AtomicReference<NightChange>()

    fun configurationChanged(previous: Configuration, current: Configuration) {
        val changes = previous.diff(current)
        if (changes == 0) return
        val switchedNightMode = changes == ActivityInfo.CONFIG_UI_MODE &&
            previous.uiMode xor current.uiMode == Configuration.UI_MODE_NIGHT_MASK
        pending.set(
            if (switchedNightMode) NightChange(current.uiMode, SystemClock.uptimeMillis() + 800L) else null
        )
    }

    @SuppressLint("BlockedPrivateApi")
    private fun hook(loader: ClassLoader) {
        val info = loader.loadClass("android.window.TransitionInfo")
        val change = loader.loadClass(info.name + "\$Change")
        val handler = loader.loadClass("com.android.wm.shell.transition.DefaultTransitionHandler")
        val frame = loader.loadClass("com.android.wm.shell.transition.ScreenRotationAnimation")
        val transaction = SurfaceControl.Transaction::class.java
        val start = handler.getDeclaredMethod(
            "startRotationAnimation", transaction, change, info, Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType, loader.loadClass(handler.name + "\$\$ExternalSyntheticLambda4"), transaction,
        )
        val build = frame.getDeclaredMethod(
            "buildAnimation", loader.loadClass(handler.name + "\$\$ExternalSyntheticLambda6"),
            Float::class.javaPrimitiveType, loader.loadClass("com.android.wm.shell.common.ShellExecutor"),
            Int::class.javaPrimitiveType, Int::class.javaPrimitiveType,
        )
        val frameChange = frame.getDeclaredField("mChange").apply { isAccessible = true }
        val transitionType = info.getDeclaredMethod("getType")
        val transitionFlags = info.getDeclaredMethod("getFlags")
        val rootCount = info.getDeclaredMethod("getRootCount")
        val transitionChanges = info.getDeclaredMethod("getChanges")
        val flags = change.getDeclaredMethod("getFlags")
        val mode = change.getDeclaredMethod("getMode")
        val configuration = change.getDeclaredMethod("getConfiguration")
        val startDisplay = change.getDeclaredMethod("getStartDisplayId")
        val endDisplay = change.getDeclaredMethod("getEndDisplayId")
        val startRotation = change.getDeclaredMethod("getStartRotation")
        val endRotation = change.getDeclaredMethod("getEndRotation")
        val startBounds = change.getDeclaredMethod("getStartAbsBounds")
        val endBounds = change.getDeclaredMethod("getEndAbsBounds")

        val scopedChange = ThreadLocal<Any>()

        ModernHook.aroundMethod(start) { chain ->
            val night = pending.get() ?: return@aroundMethod chain.proceed()
            if (SystemClock.uptimeMillis() > night.deadline) return@aroundMethod chain.proceed()
            val displayChange = chain.args[1] ?: return@aroundMethod chain.proceed()
            val transition = chain.args[2] ?: return@aroundMethod chain.proceed()
            if (transitionType.invoke(transition) != TRANSIT_CHANGE) return@aroundMethod chain.proceed()

            val displayConfig = configuration.invoke(displayChange) as? Configuration
            val participants = transitionChanges.invoke(transition) as List<*>
            val sameGeometry = startRotation.invoke(displayChange) == endRotation.invoke(displayChange) &&
                startBounds.invoke(displayChange) == endBounds.invoke(displayChange)
            val sameDisplay = startDisplay.invoke(displayChange) == 0 && endDisplay.invoke(displayChange) == 0
            val modeMatches = displayConfig?.uiMode == night.uiMode
            val pureChange = transitionFlags.invoke(transition) == 0 && rootCount.invoke(transition) == 1 &&
                (flags.invoke(displayChange) as Int and FLAG_IS_DISPLAY) != 0 &&
                participants.all { mode.invoke(it) == TRANSIT_CHANGE }

            if (!sameGeometry || !sameDisplay || !modeMatches || !pureChange) {
                HookEntry.log("NIGHT_MODE_TRANSITION_STOCK geometry=$sameGeometry display=$sameDisplay " +
                    "uiMode=$modeMatches pure=$pureChange flags=" + transitionFlags.invoke(transition) +
                    " roots=" + rootCount.invoke(transition))
                return@aroundMethod chain.proceed()
            }
            if (!pending.compareAndSet(night, null)) return@aroundMethod chain.proceed()

            val outer = scopedChange.get()
            scopedChange.set(displayChange)
            try {
                chain.proceed()
            } finally {
                if (outer == null) scopedChange.remove() else scopedChange.set(outer)
            }
        }
        ModernHook.aroundMethod(build) { chain ->
            val display = scopedChange.get() ?: return@aroundMethod chain.proceed()
            val scale = chain.args[1] as Float
            if (scale <= MAX_THEME_SCALE || frameChange.get(chain.thisObject) !== display) {
                return@aroundMethod chain.proceed()
            }

            val args = chain.args.toTypedArray()
            args[1] = MAX_THEME_SCALE
            HookEntry.log("NIGHT_MODE_TRANSITION_SHORTENED scale=$scale to $MAX_THEME_SCALE")
            chain.proceed(args)
        }
        ModernHook.deoptimize(start)
    }

    companion object {
        // WindowManager.TRANSIT_CHANGE and TransitionInfo.FLAG_IS_DISPLAY on the supported build.
        private const val TRANSIT_CHANGE = 6
        private const val FLAG_IS_DISPLAY = 32
        private const val MAX_THEME_SCALE = 0.5f

        fun install(loader: ClassLoader): NightModeTransitionHooks? = runCatching {
            NightModeTransitionHooks().apply { hook(loader) }
        }.onFailure {
            HookEntry.log("NIGHT_MODE_TRANSITION_UNAVAILABLE " + it.javaClass.simpleName + ": " + it.message)
        }.getOrNull()
    }
}
