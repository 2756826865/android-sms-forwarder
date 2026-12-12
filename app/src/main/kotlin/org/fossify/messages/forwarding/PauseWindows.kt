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
