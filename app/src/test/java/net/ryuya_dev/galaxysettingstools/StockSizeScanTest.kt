package net.ryuya_dev.galaxysettingstools

import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StockSizeScanTest {
    private val executor = object : ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, LinkedBlockingQueue()) {
        var submissions = 0
        var reject = false

        override fun execute(command: Runnable) {
            submissions++
            if (reject) throw RejectedExecutionException()
            super.execute(command)
        }
    }

    @After
    fun stopExecutor() {
        executor.shutdownNow()
    }

    @Test
    fun submitsTaskToRunningExecutor() {
        val completed = CountDownLatch(1)
        assertTrue(StockSizeScan.executeSafely(executor, { false }) { completed.countDown() })
        assertTrue(completed.await(5, TimeUnit.SECONDS))
        assertEquals(1, executor.submissions)
    }

    @Test
    fun skipsSubmissionWhenScanIsClosed() {
        assertFalse(StockSizeScan.executeSafely(executor, { true }) {})
        assertEquals(0, executor.submissions)
    }

    @Test
    fun skipsSubmissionAfterShutdownNow() {
        executor.shutdownNow()
        assertFalse(StockSizeScan.executeSafely(executor, { false }) {})
        assertEquals(0, executor.submissions)
    }

    @Test
    fun handlesRejectionAfterShutdownCheck() {
        executor.reject = true
        assertFalse(executor.isShutdown)
        assertFalse(StockSizeScan.executeSafely(executor, { false }) {})
        assertEquals(1, executor.submissions)
    }
}
