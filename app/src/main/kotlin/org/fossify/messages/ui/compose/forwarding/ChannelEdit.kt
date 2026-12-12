package org.fossify.messages.ui.compose.forwarding

internal const val MAX_GROUP_MEMBERS = 16

internal fun addGroupMember(current: List<String>, id: String): List<String> =
    if (current.size >= MAX_GROUP_MEMBERS || id in current) current else current + id

internal enum class ChannelEditOutcome { SAVED, FAILED, PARTIAL }

/** Linked cleanup must never run for a rejected or failed primary edit. */
internal fun commitChannelEdit(persist: () -> Boolean, afterCommit: () -> Unit): ChannelEditOutcome {
    val committed = try {
        persist()
    } catch (_: Exception) {
        false
    }
    if (!committed) return ChannelEditOutcome.FAILED
    return try {
        afterCommit()
        ChannelEditOutcome.SAVED
    } catch (_: Exception) {
        ChannelEditOutcome.PARTIAL
    }
}
