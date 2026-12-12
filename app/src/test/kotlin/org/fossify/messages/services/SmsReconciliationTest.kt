package org.fossify.messages.services

import org.fossify.messages.models.Message
import org.junit.Assert.*
import org.junit.Test

class SmsReconciliationTest {
    private val real = Message(42L, "note", 1, 0, arrayListOf(), 1000, false,
        2L, false, null, "10010", "", "", 1)
    private val local = real.copy(id = 8_000_000_000_001L, date = 1001)

    @Test fun oneToOneOnlyInBothDirections() {
        assertEquals(real, uniqueSmsPair(local, listOf(local), listOf(real)))
        assertNull(uniqueSmsPair(local, listOf(local, local.copy(id = local.id + 1)), listOf(real)))
        assertNull(uniqueSmsPair(local, listOf(local), listOf(real, real.copy(id = 43))))
        assertNull(uniqueSmsPair(local, listOf(local.copy(id = local.id + 1)), listOf(real)))
    }

    @Test fun neverDeleteUncertainDrafts() {
        listOf(real.copy(subscriptionId = -1), real.copy(subscriptionId = 2), real.copy(body = "changed"),
            real.copy(senderPhoneNumber = "10011"), real.copy(date = 990), real.copy(isMMS = true),
            real.copy(isScheduled = true), real.copy(type = 2)).forEach {
            assertNull(uniqueSmsPair(local, listOf(local), listOf(it)))
        }
    }
}
