package org.fossify.messages.forwarding

import org.junit.Assert.*
import org.junit.Test

class SmsReadTargetsTest {
    @Test fun noReceiptForLocalOrAmbiguousKeys() {
        val base = 8_000_000_000_000L
        listOf("sms-notify-1", "sms-minimal-123", "sms-0", "sms-4x", "sms-$base", "mms-12",
            "manual-retry-10", "sms-9999999999999999999999").forEach {
            assertNull(it, SmsReadTargets.providerId(it, base))
        }
        assertEquals(123L, SmsReadTargets.providerId("sms-123", base))
        assertEquals(123L, SmsReadTargets.providerId("sms-123-action-step-1", base))
    }

    @Test fun firstSuccessCannotClearParallelSiblings() {
        val plan = SmsReadTargets()
        assertFalse(plan.complete { _, _ -> true })
        plan.add("first", false)
        plan.add("second", false)
        assertFalse(plan.complete { id, _ -> id == "first" })
        assertTrue(plan.complete { _, _ -> true })
        plan.reject()
        assertFalse(plan.complete { _, _ -> true })
    }

    @Test fun aSuccessfulAlternativeStillNeedsAllOtherChannels() {
        val plan = SmsReadTargets()
        plan.add("independent", false)
        plan.addSequence(listOf("a" to false, "b" to false), stopOnSuccess = true)
        assertFalse(plan.complete { id, _ -> id == "b" })
        assertFalse(plan.complete { id, _ -> id == "independent" })
        assertTrue(plan.complete { id, _ -> id != "a" })
    }

    @Test fun stopOnFailureNeedsEveryMemberAndCarrierAcknowledgement() {
        val plan = SmsReadTargets()
        plan.addSequence(listOf("a" to false, "b" to true), stopOnSuccess = false)
        assertFalse(plan.complete { id, _ -> id == "a" })
        assertFalse(plan.complete { _, direct -> !direct })
        assertTrue(plan.complete { _, _ -> true })
    }

    @Test fun contentAndSenderBothBelongToIdentity() {
        val original = SmsReadTargets.fingerprint("Shop", "order")
        assertNotEquals(original, SmsReadTargets.fingerprint("Other", "order"))
        assertNotEquals(original, SmsReadTargets.fingerprint("Shop", "new order"))
    }
}
