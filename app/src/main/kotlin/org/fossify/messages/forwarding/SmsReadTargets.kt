package org.fossify.messages.forwarding

import java.security.MessageDigest

/** A clause is a set of alternative successes. All clauses are mandatory. */
internal class SmsReadTargets {
    val clauses = mutableListOf<List<String>>()
    val direct = mutableSetOf<String>()
    private var invalid = false
    val usable: Boolean get() = !invalid && clauses.isNotEmpty() && clauses.all { it.isNotEmpty() }

    fun reject() { invalid = true }

    fun add(record: String, isSmsDirect: Boolean) {
        clauses += listOf(record)
        if (isSmsDirect) direct += record
    }

    fun addSequence(records: List<Pair<String, Boolean>>, stopOnSuccess: Boolean) {
        if (records.isEmpty()) return reject()
        if (stopOnSuccess) {
            clauses += records.map { it.first }
            records.filter { it.second }.forEach { direct += it.first }
        } else {
            records.forEach { (record, isSmsDirect) -> add(record, isSmsDirect) }
        }
    }

    fun complete(succeeded: (String, Boolean) -> Boolean): Boolean =
        usable && clauses.all { alternatives -> alternatives.any { succeeded(it, it in direct) } }

    companion object {
        private val provider = Regex("^sms-([1-9][0-9]*)(?:-|$)")

        fun providerId(work: String, syntheticBase: Long): Long? =
            provider.find(work)?.groupValues?.get(1)?.toLongOrNull()?.takeIf { it < syntheticBase }

        fun fingerprint(sender: String, body: String): String =
            MessageDigest.getInstance("SHA-256").digest("$sender\u0000$body".toByteArray())
                .joinToString("") { "%02x".format(it.toInt() and 255) }
    }
}
