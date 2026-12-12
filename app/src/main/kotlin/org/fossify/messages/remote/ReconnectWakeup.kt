package org.fossify.messages.remote

/** One coalesced network signal interrupts a backoff without creating another connection loop. */
internal class ReconnectWakeup(private val isOffline: () -> Boolean = { false }) {
    private val monitor = Object()
    private var signalled = false

    fun signal() =
        synchronized(monitor) {
            signalled = true
            monitor.notifyAll()
        }

    @Throws(InterruptedException::class)
    fun await(delayMs: Long) =
        synchronized(monitor) {
            if (!signalled) {
                // The default-network callback normally wakes us. Keep a bounded fallback
                // for devices that occasionally lose callbacks while asleep.
                val minimum = if (isOffline()) OFFLINE_RECHECK_MS else 1L
                monitor.wait(delayMs.coerceAtLeast(minimum))
            }
            signalled = false
        }

    private companion object {
        const val OFFLINE_RECHECK_MS = 5 * 60 * 1000L
    }
}
