package org.fossify.messages.forwarding

/**
 * Half-open [start, end) windows. The switch is a current-state flag; scans need event time too.
 * Keep only timestamps. If the compact history fills, fail closed before its oldest safe boundary.
 */
internal class PauseWindows(encoded: String?) {
    private val ranges = mutableListOf<Pair<Long, Long>>()
    private var floor = 0L

    init {
        if (!encoded.isNullOrBlank()) {
            runCatching {
                floor = encoded.substringBefore('|').toLong()
                encoded.substringAfter('|').split(',').filter(String::isNotBlank).forEach { item ->
                    val start = item.substringBefore(':').toLong()
                    val end = item.substringAfter(':').toLong()
                    require(start >= 0 && start < end)
                    ranges += start to end
                }
            }.onFailure {
                // Never release uncertain historical receipts after a damaged preference.
                ranges.clear()
                floor = System.currentTimeMillis()
            }
        }
    }

    fun contains(time: Long): Boolean = time < floor || ranges.any { (start, end) -> time in start until end }

    fun close(now: Long) {
        val last = ranges.lastOrNull() ?: return
        if (now in last.first until last.second) {
            ranges.removeAt(ranges.lastIndex)
            if (now > last.first) ranges += last.first to now
        }
    }

    fun open(start: Long, end: Long) {
        close(start)
        val previous = ranges.lastOrNull()
        if (previous != null && previous.second == start) {
            ranges[ranges.lastIndex] = previous.first to end
        } else {
            ranges += start to end
        }
        if (ranges.size > 256) floor = maxOf(floor, ranges.removeAt(0).second)
    }

    fun encode(): String = "$floor|" + ranges.joinToString(",") { (start, end) -> "$start:$end" }
}

/** Never claim a delivery attempt while waiting for a user pause to expire. */
internal object SmsDispatchGate {
    enum class Action { PROCEED, WAIT, SKIP }

    fun automaticWork(work: String, billingSource: String, manual: Boolean, test: Boolean): String? {
        if (test || manual || work.startsWith("manual-retry-")) return null
        if (work.startsWith("sms-")) return work
        // A one-hop backup has its own fallback-* work ID, but preserves the original source.
        return billingSource.takeIf { it.startsWith("worker:sms-") }
            ?.removePrefix("worker:")?.substringBefore(':')
    }

    fun decide(window: PauseWindows, receivedAt: Long, pausedNow: Boolean): Action = when {
        window.contains(receivedAt) -> Action.SKIP
        pausedNow -> Action.WAIT
        else -> Action.PROCEED
    }

    // A provider key may include a second discriminator when a numeric ID is reused.
    // Never strip action/instance suffixes by startsWith("sms-1"), which also matches sms-10.
    fun ownerCandidates(work: String): List<String> = buildList {
        for (index in 5 until work.length) {
            if (work[index] == '-') add(work.substring(0, index))
            if (size == 8) break // all ingress owner formats fit before the route members
        }
        add(work)
    }
}
