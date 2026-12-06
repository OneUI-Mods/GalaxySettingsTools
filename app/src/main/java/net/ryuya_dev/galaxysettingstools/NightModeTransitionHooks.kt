package net.ryuya_dev.galaxysettingstools

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.view.SurfaceControl
import android.view.animation.Animation
import android.view.animation.AnimationUtils
import net.ryuya_dev.galaxysettingstools.compat.SystemUiDexResolvers
import java.util.concurrent.atomic.AtomicReference

internal class NightModeTransitionHooks private constructor(
    private val fadeStarted: (Int) -> Unit,
) {
    private data class NightChange(val uiMode: Int, val deadline: Long)

    private class Start(val handler: Any, val change: Any, val night: NightChange) {
        var frame: Any? = null
        var animation: Any? = null
        var fade: NightModeFade? = null
    }

    private val active = AtomicReference<Start?>()
    private val latestCue = AtomicReference<NightModeFadeCue?>()
    private val pending = AtomicReference<NightChange>()

    fun configurationChanged(changes: Int, nightUiMode: Int) {
        if (changes == 0) return
        pending.set(
            if (nightUiMode != 0) NightChange(nightUiMode, SystemClock.uptimeMillis() + 800L) else null
        )
    }

    private fun registerCues(app: Context, loader: ClassLoader, scope: SystemUiHookScope) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val cue = NightModeFadeCue.read(intent) ?: return
                if (latestCue.get()?.requestedAt?.let { it > cue.requestedAt } == true) return
                latestCue.set(cue)
                if (isOrderedBroadcast) resultCode = active.get()?.fade?.timeToReturn(cue) ?: 0
            }
        }
        scope.afterActivation {
            // Keep the reversal cue off the UI thread so a redraw cannot queue it behind the fade.
            val scheduler = runCatching {
                val dependency = loader.loadClass("com.android.systemui.Dependency")
                val owner = dependency.getField("sDependency").get(null)
                val key = dependency.getField("BG_LOOPER").get(null)
                val looper = dependency.getMethod("getDependencyInner", Any::class.java)
                    .invoke(owner, key) as Looper
                Handler(looper)
            }.getOrNull()
            app.registerReceiver(
                receiver, IntentFilter(NightModeFadeCue.ACTION), NightModeFadeCue.SENDER_PERMISSION, scheduler,
                Context.RECEIVER_NOT_EXPORTED,
            )
            scope.onRetire {
                app.unregisterReceiver(receiver)
                latestCue.set(null)
            }
        }
    }

    @SuppressLint("BlockedPrivateApi")
    private fun hook(app: Context, loader: ClassLoader) {
        val dex = SystemUiDexResolvers.resolveNightModeTransition(app)
        val info = loader.loadClass("android.window.TransitionInfo")
        val change = loader.loadClass(info.name + "\$Change")
        val handler = loader.loadClass("com.android.wm.shell.transition.DefaultTransitionHandler")
        val frame = loader.loadClass("com.android.wm.shell.transition.ScreenRotationAnimation")
        val transaction = SurfaceControl.Transaction::class.java
        val start = handler.getDeclaredMethod(
            "startRotationAnimation", transaction, change, info, Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            loader.loadClass(dex?.startCallbackParamType ?: (handler.name + "\$\$ExternalSyntheticLambda4")),
            transaction,
        )
        val build = frame.getDeclaredMethod(
            "buildAnimation",
            loader.loadClass(dex?.buildCallbackParamType ?: (handler.name + "\$\$ExternalSyntheticLambda6")),
            Float::class.javaPrimitiveType, loader.loadClass("com.android.wm.shell.common.ShellExecutor"),
            Int::class.javaPrimitiveType, Int::class.javaPrimitiveType,
        )
        val loadAnimation = AnimationUtils::class.java.getDeclaredMethod(
            "loadAnimation", Context::class.java, Int::class.javaPrimitiveType,
        )
        val snapshotFade = Resources.getSystem().getIdentifier("screen_rotate_0_exit", "anim", "android")
        check(snapshotFade != 0)
        val frameChange = frame.getDeclaredField("mChange").apply { isAccessible = true }
        val animationHint = frame.getDeclaredField("mAnimHint").apply { isAccessible = true }
        val colorOverlay = frame.getDeclaredField("mColorOverlay").apply { isAccessible = true }
        val transitionType = info.getDeclaredMethod("getType")
        val transitionFlags = info.getDeclaredMethod("getFlags")
        val rootCount = info.getDeclaredMethod("getRootCount")
        val transitionChanges = info.getDeclaredMethod("getChanges")
        val flags = change.getDeclaredMethod("getFlags")
        val mode = change.getDeclaredMethod("getMode")
        val configuration = change.getDeclaredMethod("getConfiguration")
        val snapshot = change.getDeclaredMethod("getSnapshot")
        val startDisplay = change.getDeclaredMethod("getStartDisplayId")
        val endDisplay = change.getDeclaredMethod("getEndDisplayId")
        val startRotation = change.getDeclaredMethod("getStartRotation")
        val endRotation = change.getDeclaredMethod("getEndRotation")
        val startBounds = change.getDeclaredMethod("getStartAbsBounds")
        val endBounds = change.getDeclaredMethod("getEndAbsBounds")

        val adapter = loader.loadClass("com.android.wm.shell.transition.DefaultSurfaceAnimator")
        val buildSurface = adapter.getDeclaredMethod(
            "buildSurfaceAnimation", Animation::class.java,
            loader.loadClass("com.android.wm.shell.shared.TransactionPool"),
            loader.loadClass(adapter.name + "\$AnimationAdapter"),
        )
        val finishCallback = loader.loadClass("com.android.wm.shell.transition.Transitions\$TransitionFinishCallback")
        val merge = handler.getDeclaredMethod(
            "mergeAnimation", IBinder::class.java, info, transaction, transaction, IBinder::class.java, finishCallback,
        )
        val finishMerge = finishCallback.getDeclaredMethod(
            "onTransitionFinished", loader.loadClass("android.window.WindowContainerTransaction"),
        )
        val transitionAnimators = handler.getDeclaredField("mTransitionAnimators").apply { isAccessible = true }
        val finishTransaction = frame.getDeclaredField("mFinishTransaction").apply { isAccessible = true }
        val backEffect = frame.getDeclaredField("mBackEffectSurface").apply { isAccessible = true }
        val supportsAtomicFinish = loader.loadClass("com.samsung.android.rune.CoreRune")
            .getField("MW_SHELL_DISPLAY_CHANGE_TRANSITION").getBoolean(null)

        val scopedStart = ThreadLocal<Start>()
        val snapshotFadeInBuild = ThreadLocal<NightModeFade>()

        fun isThemeTransition(transition: Any, displayChange: Any, night: NightChange): Boolean {
            if (transitionType.invoke(transition) != TRANSIT_CHANGE ||
                transitionFlags.invoke(transition) != 0 || rootCount.invoke(transition) != 1 ||
                (flags.invoke(displayChange) as Int and FLAG_IS_DISPLAY) == 0 ||
                startDisplay.invoke(displayChange) != 0 || endDisplay.invoke(displayChange) != 0 ||
                startRotation.invoke(displayChange) != endRotation.invoke(displayChange) ||
                startBounds.invoke(displayChange) != endBounds.invoke(displayChange)
            ) return false

            return (configuration.invoke(displayChange) as? Configuration)?.uiMode == night.uiMode &&
                (transitionChanges.invoke(transition) as List<*>).all { mode.invoke(it) == TRANSIT_CHANGE }
        }

        ModernHook.aroundMethod(loadAnimation) { chain ->
            val fade = snapshotFadeInBuild.get()
            if (fade == null || chain.args[1] != snapshotFade) return@aroundMethod chain.proceed()
            fade
        }

        ModernHook.aroundMethod(buildSurface) { chain ->
            val animator = chain.proceed()
            val fade = chain.args[0] as? NightModeFade ?: return@aroundMethod animator
            val startState = scopedStart.get() ?: return@aroundMethod animator
            val value = animator as ValueAnimator
            var endScheduled = false
            var animationHandler: Handler? = null
            value.addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationStart(animation: Animator) {
                    animationHandler = Handler(checkNotNull(Looper.myLooper()))
                    HookEntry.log("NIGHT_MODE_SNAPSHOT_CROSSFADE")
                    fadeStarted(fade.target)
                }

                override fun onAnimationEnd(animation: Animator) {
                    fade.finished = true
                    active.compareAndSet(startState, null)
                    animationHandler = null
                }
            })
            value.addUpdateListener {
                if (!fade.atEndpoint || endScheduled) return@addUpdateListener
                endScheduled = true
                // End outside the animator's update dispatch, using its existing Shell looper.
                animationHandler?.post {
                    endScheduled = false
                    if (value.isRunning && fade.atEndpoint) value.end()
                }
            }
            animator
        }

        ModernHook.aroundMethod(start) { chain ->
            val night = pending.get() ?: return@aroundMethod chain.proceed()
            if (SystemClock.uptimeMillis() > night.deadline) return@aroundMethod chain.proceed()
            val displayChange = chain.args[1] ?: return@aroundMethod chain.proceed()
            val transition = chain.args[2] ?: return@aroundMethod chain.proceed()
            val owner = chain.thisObject ?: return@aroundMethod chain.proceed()
            if (!isThemeTransition(transition, displayChange, night) ||
                !pending.compareAndSet(night, null)
            ) return@aroundMethod chain.proceed()

            val state = Start(owner, displayChange, night)
            val outer = scopedStart.get()
            scopedStart.set(state)
            try {
                chain.proceed()
            } finally {
                if (outer == null) scopedStart.remove() else scopedStart.set(outer)
            }
        }

        ModernHook.aroundMethod(build) { chain ->
            val state = scopedStart.get() ?: return@aroundMethod chain.proceed()
            val scale = chain.args[1] as Float
            val animation = chain.thisObject ?: return@aroundMethod chain.proceed()
            if (scale <= 0f || frameChange.get(animation) !== state.change ||
                animationHint.getInt(animation) in 1..2 || colorOverlay.get(animation) != null ||
                chain.args[3] != -1 || chain.args[4] != -1
            ) return@aroundMethod chain.proceed()

            val args = chain.args.toTypedArray()
            val effectiveScale = scale.coerceAtMost(1f)
            args[1] = effectiveScale
            val fade = NightModeFade(
                state.night.uiMode, (THEME_FADE_MS * effectiveScale).toLong().coerceAtLeast(1L), latestCue,
            )
            val outer = snapshotFadeInBuild.get()
            snapshotFadeInBuild.set(fade)
            try {
                val visual = chain.proceed(args)
                if (visual != null) {
                    state.frame = animation
                    state.animation = visual
                    state.fade = fade
                    active.set(state)
                }
                visual
            } finally {
                if (outer == null) snapshotFadeInBuild.remove() else snapshotFadeInBuild.set(outer)
            }
        }

        ModernHook.aroundMethod(merge) { chain ->
            val state = active.get() ?: return@aroundMethod chain.proceed()
            val fade = state.fade ?: return@aroundMethod chain.proceed()
            val frameInstance = state.frame ?: return@aroundMethod chain.proceed()
            val night = pending.get() ?: return@aroundMethod chain.proceed()
            val transition = chain.args[1] ?: return@aroundMethod chain.proceed()
            val startT = chain.args[2] as? SurfaceControl.Transaction ?: return@aroundMethod chain.proceed()
            val finishT = chain.args[3] as? SurfaceControl.Transaction ?: return@aroundMethod chain.proceed()
            val display = (transitionChanges.invoke(transition) as List<*>).singleOrNull {
                (flags.invoke(it) as Int and FLAG_IS_DISPLAY) != 0
            } ?: return@aroundMethod chain.proceed()
            if (!supportsAtomicFinish || state.handler !== chain.thisObject ||
                SystemClock.uptimeMillis() > night.deadline ||
                !isThemeTransition(transition, display, night)
            ) return@aroundMethod chain.proceed()

            val playing = (transitionAnimators.get(state.handler) as Map<*, *>)[chain.args[4]] as? List<*>
            if (playing?.any { it === state.animation } != true) return@aroundMethod chain.proceed()
            if (fade.returnReady && !fade.finished) return@aroundMethod null
            if (!fade.canMergeReturn() ||
                night.uiMode and Configuration.UI_MODE_NIGHT_MASK != fade.origin ||
                backEffect.get(frameInstance) != null || finishTransaction.get(frameInstance) != null ||
                !pending.compareAndSet(night, null)
            ) return@aroundMethod chain.proceed()

            // Shell folds this start/finish pair into the first transition's final transaction.
            // Keep the existing snapshot until that transaction can expose the confirmed theme.
            (snapshot.invoke(display) as? SurfaceControl)?.let { startT.setAlpha(it, 0f) }
            finishTransaction.set(frameInstance, finishT)
            finishMerge.invoke(chain.args[5], null)
            fade.returnReady = true
            HookEntry.log("NIGHT_MODE_SNAPSHOT_RETARGET_MERGED")
            null
        }
        ModernHook.deoptimize(build)
        ModernHook.deoptimize(start)
    }

    companion object {
        // Opening a panel refreshes it immediately. The idle fallback gives the visible
        // display a chance to draw before SystemUI builds hidden content on the same thread.
        const val HIDDEN_REFRESH_TIMEOUT_MS = 650L

        // WindowManager.TRANSIT_CHANGE and TransitionInfo.FLAG_IS_DISPLAY on the supported build.
        private const val TRANSIT_CHANGE = 6
        private const val FLAG_IS_DISPLAY = 32
        private const val THEME_FADE_MS = 32L

        fun install(app: Context, loader: ClassLoader, fadeStarted: (Int) -> Unit): NightModeTransitionHooks? = runCatching {
            NightModeTransitionHooks(fadeStarted).apply {
                hook(app, loader)
                registerCues(app, loader, checkNotNull(SystemUiHookScopes.bound()))
            }
        }.onFailure {
            HookEntry.log("NIGHT_MODE_TRANSITION_UNAVAILABLE " + it.javaClass.simpleName + ": " + it.message)
        }.getOrNull()
    }
}
