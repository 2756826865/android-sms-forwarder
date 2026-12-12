package org.fossify.messages.ui.compose.theme

import org.junit.Assert.assertEquals
import org.junit.Test

class AppearancePaletteTest {
    @Test fun resetOnlyColorsRetainsLocalAssetsLayoutAndMode() {
        val user = Appearance(
            mode = 2, amoled = true, blur = true, floating = false, coui = true,
            font = "custom", fontRevision = 150, wallpaper = 250, wallpaperOpacity = 45,
            dashboardLayout = DashboardLayout.COMPACT, cardOrder = DashboardCard.entries.reversed(),
            showBadge = false,
        )
        val customized = user.copy(dynamic = true, keyColor = 0xFFFFFFFF.toInt(), accent = 3,
            palette = "Vibrant", spec2025 = false)
        assertEquals(user, customized.resetPalette())
        assertEquals(user, user.resetPalette())
    }

    @Test fun dynamicModeKeepsLastManualSeedAcrossReload() {
        val seed = 0xFF07A050.toInt()
        val loaded = appearanceFromValues(mapOf("dynamic" to true, "key_color" to seed))
        assertEquals(seed, loaded.copy(dynamic = false).keyColor)
    }
}
