package org.fossify.messages.ui.compose.theme

internal enum class DashboardLayout {
    AUTO, GRID, COMPACT;

    fun columns(widthDp: Float, fontScale: Float, longestValue: Int): Int {
        val digitWidth = if (this == COMPACT) 12 else 15
        val minCell = maxOf(74, longestValue * digitWidth + 12) * fontScale.coerceAtLeast(1f)
        return when {
            this != GRID && widthDp >= 4 * minCell + 18 -> 4
            widthDp >= 2 * minCell + 6 -> 2
            else -> 1
        }
    }

    companion object {
        fun fromPreference(value: String?): DashboardLayout = entries.firstOrNull { it.name == value } ?: AUTO
    }
}

internal enum class DashboardCard {
    HEALTH, METRICS, HISTORY;

    companion object {
        fun order(saved: String?): List<DashboardCard> {
            if (saved == null) return entries
            val keys = saved.split(',')
            if (keys.size != entries.size) return entries
            val ordered = keys.mapNotNull { key -> entries.find { it.name == key } }
            return if (ordered.size == entries.size && ordered.toSet().size == entries.size) ordered else entries
        }
    }
}
