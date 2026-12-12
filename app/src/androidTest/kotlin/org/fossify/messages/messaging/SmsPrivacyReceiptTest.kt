package org.fossify.messages.messaging

import android.content.ContentResolver
import android.content.Context
import android.content.ContextWrapper
import java.util.UUID
import org.fossify.messages.forwarding.ForwardingHistoryStore
import org.fossify.messages.forwarding.ForwardingPauseController
import org.fossify.messages.forwarding.MultiForwardConfig
import org.fossify.messages.forwarding.SmsReadBatch
import org.fossify.messages.testing.ForwardingTestContext
import org.junit.Assert.*
import org.junit.Test

class SmsPrivacyReceiptTest {
    @Test fun filterAndExpiredPauseRemainTerminalAfterReopening() {
        val context = ForwardingTestContext.context
        val prefs = context.getSharedPreferences("multi_forward_config", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val filtered = "sms-" + UUID.randomUUID()
        val paused = "sms-" + UUID.randomUUID()
        val proof = SmsForwardingProof(context)
        assertTrue(proof.vetoed(filtered, now, filtered = true))
        ForwardingPauseController.pauseFor(prefs, durationMs = 60_000, nowMs = now - 120_000)
        ForwardingPauseController.resumeNow(prefs)
        assertFalse(ForwardingPauseController.isPaused(context))
        assertTrue(proof.vetoed(paused, now - 90_000))
        val reopened = SmsForwardingProof(context)
        for (key in listOf(filtered, paused)) {
            assertTrue(reopened.hasAny(key))
            assertTrue(reopened.vetoed(key, now))
        }
        assertFalse(reopened.vetoed("sms-" + UUID.randomUUID(), now))
    }

    @Test fun scanWhilePausedPreservesAlreadyAdmittedEarlierWork() {
        val context = ForwardingTestContext.context
        val prefs = context.getSharedPreferences("multi_forward_config", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val owner = "sms-" + UUID.randomUUID()
        val proof = SmsForwardingProof(context)
        proof.record("$owner-target")
        ForwardingPauseController.pauseFor(prefs, durationMs = 60_000, nowMs = now)
        try {
            assertTrue(proof.vetoed(owner, now - 5000))
            assertFalse(proof.hasQueuedVeto("$owner-target"))
        } finally {
            ForwardingPauseController.resumeNow(prefs)
        }
        assertFalse(proof.vetoed(owner, now - 5000))
        assertTrue(proof.vetoed(owner, now - 5000, filtered = true))
        assertTrue(proof.hasQueuedVeto("$owner-target"))
    }

    @Test fun fastFirstWorkerCannotMarkReadAndFinalWorkerConsumesOnlyOnce() {
        var attempts = 0
        val context = object : ContextWrapper(ForwardingTestContext.context) {
            override fun getApplicationContext(): Context = this
            override fun getContentResolver(): ContentResolver {
                attempts++
                throw UnsupportedOperationException("No provider access in this test")
            }
        }
        val config = MultiForwardConfig(context)
        val saved = config.markAsReadAfterForward
        try {
            config.markAsReadAfterForward = true
            val now = System.currentTimeMillis()
            val owner = "sms-1234"
            val batch = checkNotNull(SmsReadBatch.begin(context, owner, "10010", "fiction", now, 2L))
            val history = ForwardingHistoryStore(context)
            fun queue() = history.registerQueued(owner + "-" + UUID.randomUUID(), "webhook",
                "10010", "fiction", now, 1, false).also { batch.targets.add(it, false) }
            val first = queue()
            history.markSuccess(first, "ok")
            SmsReadBatch.afterSuccess(context, history.record(first))
            val second = queue()
            batch.seal()
            assertEquals(0, attempts)
            history.markSuccess(second, "ok")
            SmsReadBatch.afterSuccess(context, history.record(second))
            assertEquals(1, attempts)
            SmsReadBatch.afterSuccess(context, history.record(first))
            assertEquals(1, attempts)
        } finally {
            config.markAsReadAfterForward = saved
        }
    }
}
