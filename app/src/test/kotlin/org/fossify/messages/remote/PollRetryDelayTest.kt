package org.fossify.messages.remote

import org.junit.Assert.assertEquals
import org.junit.Test

class PollRetryDelayTest {
    @Test fun failuresBackOffUntilSuccess() {
        val policy = PollRetryDelay()
        assertEquals(
            listOf(5000L, 10000L, 20000L, 40000L, 60000L, 60000L),
            List(6) { policy.afterPoll(0) },
        )
        assertEquals(0L, policy.afterPoll(null))
        assertEquals(5000L, policy.afterPoll(0))
    }

    @Test fun serverLimitCanExceedLocalCap() {
        val policy = PollRetryDelay()
        assertEquals(120000L, policy.afterPoll(120))
        assertEquals(10000L, policy.afterPoll(1))
        assertEquals(20000L, policy.afterPoll(-1))
    }
}
