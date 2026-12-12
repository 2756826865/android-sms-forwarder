package org.fossify.messages.ui.compose.theme

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AccentContrastTest {
    @Test fun foregroundAndPrimaryStayReadableForExtremeSeedsAndPresets() {
        val seeds = listOf(Color.Black, Color.White, Color(0xFFFEFEFE), Color.Yellow) +
            AESTHETIC_THEME_PRESETS.map { Color(it.colorInt) }
        for (surface in listOf(Color.Black, Color.White, Color(0xFF181C22), Color(0xFFF0F1F3))) {
            for (seed in seeds) {
                val primary = readableAccent(seed, surface)
                assertTrue(contrastRatio(primary, surface) >= 4.5f)
                assertTrue(contrastRatio(contrastForeground(primary), primary) >= 4.5f)
            }
        }
    }

    @Test fun doesNotRecolorAnAlreadyReadableAccent() {
        val blue = Color(DEFAULT_AESTHETIC_KEY_COLOR)
        assertEquals(blue, readableAccent(blue, Color.White))
    }
}
