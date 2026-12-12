package org.fossify.messages.ui.compose.theme

import org.junit.Assert.assertEquals
import org.junit.Test

class DashboardLayoutTest {
    @Test fun oldOrUnknownPreferencesUseAutomaticLayout() {
        assertEquals(DashboardLayout.AUTO, DashboardLayout.fromPreference(null))
        assertEquals(DashboardLayout.AUTO, DashboardLayout.fromPreference("future"))
        DashboardLayout.entries.forEach { assertEquals(it, DashboardLayout.fromPreference(it.name)) }
    }

    @Test fun narrowWindowsAndLargeTextReduceColumnCount() {
        assertEquals(4, DashboardLayout.AUTO.columns(340f, 1f, 3))
        assertEquals(2, DashboardLayout.AUTO.columns(270f, 1f, 3))
        assertEquals(1, DashboardLayout.AUTO.columns(270f, 2f, 3))
        assertEquals(2, DashboardLayout.GRID.columns(800f, 1f, 3))
    }

    @Test fun longerCountsGetMoreSpace() {
        assertEquals(2, DashboardLayout.AUTO.columns(360f, 1f, 6))
        assertEquals(4, DashboardLayout.COMPACT.columns(360f, 1f, 6))
    }
}
