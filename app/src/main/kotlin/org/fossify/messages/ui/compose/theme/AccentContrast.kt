package org.fossify.messages.ui.compose.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance

internal fun contrastRatio(a: Color, b: Color): Float {
    val x = a.luminance()
    val y = b.luminance()
    return (maxOf(x, y) + 0.05f) / (minOf(x, y) + 0.05f)
}

internal fun contrastForeground(background: Color): Color =
    if (contrastRatio(background, Color.Black) >= contrastRatio(background, Color.White)) Color.Black else Color.White

/** Primary is also used as text on the page. Keep the seed intact in preferences. */
internal fun readableAccent(seed: Color, surface: Color): Color {
    if (contrastRatio(seed, surface) >= 4.5f) return seed
    val target = contrastForeground(surface)
    var low = 0f
    var high = 1f
    repeat(10) {
        val mid = (low + high) / 2f
        if (contrastRatio(lerp(seed, target, mid), surface) >= 4.5f) high = mid else low = mid
    }
    return lerp(seed, target, high)
}
