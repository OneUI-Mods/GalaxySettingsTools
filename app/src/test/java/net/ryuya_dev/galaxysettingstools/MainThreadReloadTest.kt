package net.ryuya_dev.galaxysettingstools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class MainThreadReloadTest {
    @Test
    fun repeatedReloadPreservesViewsDeadlineAndAttemptDuringPreparation() {
        val views = arrayOf(Any())
        val loader = javaClass.classLoader!!
        for (deadline in listOf(-1L, 0L, 15_500L)) {
            var state = ReloadState(views, deadline, true)
            repeat(3) { state = ReloadState.restore(state.save(this, loader)) }
            assertSame(views, state.views)
            assertEquals(deadline, state.healthAt)
            assertTrue(state.attemptRecorded)
        }
        assertFalse(ReloadState.restore(arrayOf(this, loader, views, -1L)).attemptRecorded)
        assertTrue(ReloadState.restore(arrayOf(this, loader, views, 400L)).attemptRecorded)
    }

    @Test
    fun timeoutCancelsOriginalPostAndRetriesOnceOnlyInCurrentGeneration() {
        for (retired in listOf(false, true)) {
            val queue = ArrayList<() -> Unit>()
            var current = true
            var installs = 0
            assertTrue(MainThreadReload.reconnect(
                runNow = { MainThreadReload.runPosted(queue::add, 0L, it) },
                post = queue::add,
                isCurrent = { current },
            ) { installs++ })
            assertEquals(2, queue.size)
            queue[0].invoke()
            assertEquals(0, installs)
            current = !retired
            queue[1].invoke()
            assertEquals(if (retired) 0 else 1, installs)
        }
    }

    @Test
    fun immediateSuccessAndStaleTimeoutDoNotPostAgain() {
        var installs = 0
        assertTrue(MainThreadReload.reconnect({ it() }, { error("重複予約") }, { true }) { installs++ })
        assertFalse(MainThreadReload.reconnect({ false }, { error("旧世代の予約") }, { false }) { installs++ })
        assertEquals(1, installs)
    }
}
