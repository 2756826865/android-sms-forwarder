package org.fossify.messages.remote
// Host-only replacement for the Android SMS dependency. No network or telephony operations.
data class RemoteSmsCommand(val targetNumber: String, val content: String) {
    companion object {
        fun stripLeadingMentionBeforePrefix(text:String, customPrefix:String) = text.trim().replaceFirst(Regex("^@[^ ]+ +"), "")
        fun parse(content: String, customPrefix: String = ""): RemoteSmsCommand? {
            val prefix = customPrefix.ifBlank { "/发信" }
            if (!content.startsWith("$prefix ")) return null
            val parts = content.removePrefix(prefix).trim().split(" ", limit = 2)
            return if (parts.size == 2) RemoteSmsCommand(parts[0], parts[1]) else null
        }
    }
}

// Query dispatch is outside the whitelist routing fixture.
object RemoteQueryExecutor { fun parseQuery(text:String, prefix:String): String? = null }
