package org.fossify.messages.ui.compose.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeExchangeTest {
    @Test fun themeRoundTripKeepsLayoutAndOmitsDeviceAssets() {
        val order = listOf(DashboardCard.HISTORY, DashboardCard.METRICS, DashboardCard.HEALTH)
        val theme = Appearance(coui = true, dashboardLayout = DashboardLayout.COMPACT, cardOrder = order,
            showBadge = false, font = "custom", fontRevision = 123, wallpaper = 456)
        val text = ThemeExchange.export(theme)
        assertFalse(text.contains("wallpaper_revision"))
        assertFalse(text.contains("font_revision"))
        assertEquals(theme.copy(font = "system", fontRevision = 0, wallpaper = 0),
            ThemeExchange.read(text.byteInputStream()))
    }

    @Test fun rejectsInvalidOrOversizedImports() {
        val json = ThemeExchange.export(Appearance())
        listOf(json.replace("HEALTH,METRICS,HISTORY", "HEALTH,HEALTH,HISTORY"),
            json.replace("key_color", "unknown"), json + " ".repeat(33000)).forEach {
            assertTrue(runCatching { ThemeExchange.read(it.byteInputStream()) }.isFailure)
        }
    }

    @Test fun onlyHttpsRawThemeFilesCanBeDownloaded() {
        val url = "https://raw.githubusercontent.com/example/themes/main/blue.json"
        assertEquals(url, ThemeExchange.githubUrl(url).toString())
        listOf(url.replace("https:", "http:"), url.replace(".com/", ".com.invalid/"),
            url.replace(".json", ".zip")).forEach {
            assertTrue(runCatching { ThemeExchange.githubUrl(it) }.isFailure)
        }
    }

    @Test fun storedCardOrderCannotDropOrRepeatACard() {
        assertEquals(DashboardCard.entries, DashboardCard.order("HEALTH,HEALTH,METRICS"))
        assertEquals(DashboardCard.entries, DashboardCard.order(null))
    }
}
