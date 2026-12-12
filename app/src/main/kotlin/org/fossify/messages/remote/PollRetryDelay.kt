package org.fossify.messages.remote

import java.util.concurrent.TimeUnit

/** A successful long poll resets the failure streak, even if it returned no updates. */
internal class PollRetryDelay {
    private var nextMs = 5_000L

    fun afterPoll(retryAfterSeconds: Long?): Long {
        if (retryAfterSeconds == null) {
            nextMs = 5_000L
            return 0L
        }
        val delay = maxOf(nextMs, TimeUnit.SECONDS.toMillis(retryAfterSeconds))
        nextMs = (nextMs * 2).coerceAtMost(60_000L)
        return delay
    }
}
