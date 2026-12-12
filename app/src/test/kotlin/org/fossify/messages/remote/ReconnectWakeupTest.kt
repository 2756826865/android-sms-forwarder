package org.fossify.messages.remote

import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import org.junit.Assert.assertTrue
import org.junit.Test

class ReconnectWakeupTest {
    @Test
    fun signalBeforeWaitingIsNotLost() {
        val wakeup = ReconnectWakeup()
        wakeup.signal()
        val executor = Executors.newSingleThreadExecutor()
        try {
            assertTrue(
                executor
                    .submit<Boolean> {
                        wakeup.await(30000)
                        true
                    }
                    .get(2, TimeUnit.SECONDS)
            )
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun offlineWaitIgnoresShortRetryAndWakesOnRecovery() {
        val entered = java.util.concurrent.CountDownLatch(1)
        val wakeup = ReconnectWakeup {
            entered.countDown()
            true
        }
        val executor = Executors.newSingleThreadExecutor()
        try {
            val retry = executor.submit<Boolean> {
                wakeup.await(1)
                true
            }
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            try {
                retry.get(100, TimeUnit.MILLISECONDS)
                error("offline retry used the normal delay")
            } catch (_: TimeoutException) {}
            wakeup.signal()
            assertTrue(retry.get(2, TimeUnit.SECONDS))
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun networkChangeWakesOneExistingLoop() {
        val wakeup = ReconnectWakeup()
        val executor = Executors.newSingleThreadExecutor()
        try {
            val waiting =
                executor.submit<Boolean> {
                    wakeup.await(30000)
                    true
                }
            try {
                waiting.get(30, TimeUnit.MILLISECONDS)
                error("backoff unexpectedly finished")
            } catch (_: TimeoutException) {}
            wakeup.signal()
            assertTrue(waiting.get(2, TimeUnit.SECONDS))
        } finally {
            executor.shutdownNow()
        }
    }
}
