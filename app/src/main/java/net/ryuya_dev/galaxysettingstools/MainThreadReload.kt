package net.ryuya_dev.galaxysettingstools

import android.os.Handler
import android.os.Looper
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** メインスレッドで世代を終了する。処理開始前のタイムアウト時のみ中止する。 */
internal object MainThreadReload {
    fun run(main: Handler, retire: () -> Boolean): Boolean {
        if (Looper.myLooper() === main.looper) return retire()
        return runPosted({ main.post(it) }, 750L, retire)
    }

    internal fun runPosted(post: (() -> Unit) -> Boolean, timeoutMs: Long, retire: () -> Boolean): Boolean {
        val state = AtomicInteger(WAITING)
        val complete = CountDownLatch(1)
        var result = false
        var failure: Throwable? = null
        if (!post {
                if (!state.compareAndSet(WAITING, RUNNING)) return@post
                try {
                    result = retire()
                } catch (error: Throwable) {
                    failure = error
                } finally {
                    complete.countDown()
                }
            }) return false
        var interrupted = false
        try {
            val completed = try {
                complete.await(timeoutMs, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                interrupted = true
                false
            }
            if (!completed) {
                if (state.compareAndSet(WAITING, CANCELLED)) return false
                // 終了処理開始後は旧世代を無効化したまま中止しないよう、完了を待つ。
                while (complete.count != 0L) {
                    try {
                        complete.await()
                    } catch (_: InterruptedException) {
                        interrupted = true
                    }
                }
            }
            failure?.let { throw it }
            return result
        } finally {
            if (interrupted) Thread.currentThread().interrupt()
        }
    }

    /** 旧世代の終了後は待機期限を過ぎても、有効な世代の再接続を一度だけ予約する。 */
    fun reconnect(
        runNow: (() -> Boolean) -> Boolean,
        post: (() -> Unit) -> Boolean,
        isCurrent: () -> Boolean,
        connect: () -> Unit,
    ): Boolean {
        if (runNow {
                if (isCurrent()) connect()
                true
            }) return true
        return isCurrent() && post { if (isCurrent()) connect() }
    }

    private const val WAITING = 0
    private const val RUNNING = 1
    private const val CANCELLED = 2
}

/** 世代間ではホスト由来の配列と基本型だけを渡す。負の期限はまだ正常確認を予約していない状態。 */
internal class ReloadState(
    val views: Array<*> = emptyArray<Any>(),
    val healthAt: Long = -1L,
    val attemptRecorded: Boolean = healthAt >= 0L,
) {
    fun save(host: Any, loader: ClassLoader): Array<Any> =
        arrayOf(host, loader, views, healthAt, attemptRecorded)

    companion object {
        fun restore(saved: Array<*>): ReloadState {
            val deadline = saved[3] as Long
            return ReloadState(saved[2] as Array<*>, deadline, saved.getOrNull(4) as? Boolean ?: (deadline >= 0L))
        }
    }
}
