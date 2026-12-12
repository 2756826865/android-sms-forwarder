package org.fossify.messages.services

private val mobile = Regex("""[+]861[0-9]{10}""")

internal fun senderKey(raw: String): String {
    val value = raw.trim()
    if (!value.all { it.isDigit() || it in "+ ()-" }) return value
    val number = value.filter { it.isDigit() || it == '+' }
    return if (mobile.matches(number)) number.drop(3) else number
}

internal fun sameSmsSource(sender: String, sim: Int, other: String, otherSim: Int): Boolean =
    sim == otherSim && senderKey(sender).let { it.isNotBlank() && it == senderKey(other) }

internal fun <T> Iterable<T>.uniqueNearest(time: Long, timestamp: (T) -> Long): T? {
    var best: T? = null
    var distance = Long.MAX_VALUE
    for (item in this) {
        val delta = kotlin.math.abs(timestamp(item) - time)
        if (delta < distance) best = item else if (delta == distance) best = null
        distance = minOf(delta, distance)
    }
    return best
}

internal data class SmsNotice(val sender: String, val body: String, val timestamp: Long, val outgoing: Boolean)

// Only the incoming tail of the active conversation can represent a new batch.
// Older entries on a freshly reposted conversation are context, not new arrivals.
internal fun freshSmsBatch(items: List<SmsNotice>, posted: Long, now: Long, maxAge: Long): List<SmsNotice> {
    if (posted <= 0 || now - posted > maxAge) return emptyList()
    val tail = items.takeLastWhile { !it.outgoing }
    // Only a recent incoming tip can anchor a batch. Stop at gaps in the conversation.
    val latest = tail.lastOrNull() ?: return emptyList()
    if (posted - latest.timestamp !in -5000L..45000L) return emptyList()
    var next = latest.timestamp
    return tail.takeLastWhile {
        val contiguous = next - it.timestamp in 0L..20000L
        next = it.timestamp
        contiguous
    }.filter {
        it.timestamp > 0 && now - it.timestamp in -5000L..maxAge &&
            posted - it.timestamp in -5000L..maxAge && it.body.isNotBlank() && it.sender.isNotBlank()
    }.distinct()
}

enum class LocalWrite { EXISTING, INSERTED, FAILED }

// Refresh publication may throw after Room has already committed.
internal inline fun localWriteOutcome(
    existing: Boolean,
    verifyCommit: () -> Boolean,
    write: () -> Unit,
): LocalWrite {
    if (existing) return LocalWrite.EXISTING
    return if (runCatching(write).isSuccess || runCatching(verifyCommit).getOrDefault(false)) {
        LocalWrite.INSERTED
    } else LocalWrite.FAILED
}

internal class NoticeWindow(private val limit: Int = 512) {
    private val expiry = linkedMapOf<String, Long>()

    @Synchronized fun claim(digest: String, now: Long, ttl: Long): Boolean {
        expiry.entries.removeIf { it.value <= now }
        if (digest in expiry) return false
        if (expiry.size >= limit) expiry.remove(expiry.keys.first())
        expiry[digest] = now + ttl
        return true
    }
}
