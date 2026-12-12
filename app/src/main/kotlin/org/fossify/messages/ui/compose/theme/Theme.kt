package org.fossify.messages.ui.compose.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import org.fossify.messages.extensions.config

// 经典品牌极简绿调 (MIUI / 微信绿体系)
val ClassicGreen = Color(0xFF159447)
val ClassicFabGreen = Color(0xFF1DCE38)
val ClassicBadgeGreen = Color(0xFF20C45A)

val LocalGatewayDark = androidx.compose.runtime.staticCompositionLocalOf { false }

// Modern High-Fidelity Design Tokens
val BrandGreen
    @Composable get() = MaterialTheme.colorScheme.primary
val BrandGreenDark
    @Composable get() = MaterialTheme.colorScheme.primary
val BrandGreenSoft
    @Composable get() = MaterialTheme.colorScheme.primaryContainer
val AppBackground
    @Composable get() = MaterialTheme.colorScheme.background
val SurfaceCard
    @Composable get() = MaterialTheme.colorScheme.surface
val TextPrimary
    @Composable get() = MaterialTheme.colorScheme.onSurface
val TextSecondary
    @Composable get() = MaterialTheme.colorScheme.onSurfaceVariant
val TextTertiary
    @Composable get() = MaterialTheme.colorScheme.onSurfaceVariant
val OutlineSoft
    @Composable get() = MaterialTheme.colorScheme.outlineVariant
val RefreshIconBlue = Color(0xFF3A7698)

// Gateway Industrial Colors
val GatewayGreen = Color(0xFF159447)
val GatewayBlue = Color(0xFF1565C0)
val GatewayOrange = Color(0xFFEF6C00)
val GatewayRed = Color(0xFFC62828)
val GatewayPurple = Color(0xFF6A1B9A)

// Dark Palette (还原原有深色体系)
val DarkPrimary = Color(0xFF81C784)
val DarkOnPrimary = Color(0xFF003915)
val DarkPrimaryContainer = Color(0xFF1B4D2E)
val DarkOnPrimaryContainer = Color(0xFFC8E6C9)
val DarkSecondary = Color(0xFF80CBC4)
val DarkBackground = Color(0xFF121417)
val DarkSurface = Color(0xFF1A1D21)
val DarkSurfaceVariant = Color(0xFF262A30)
val DarkOutline = Color(0xFF3F444D)

// Light Palette (底色与卡片完全还原回原有层次体系，主品牌色保留经典翡翠绿)
val LightPrimary = Color(0xFF159447)
val LightOnPrimary = Color(0xFFFFFFFF)
val LightPrimaryContainer = Color(0xFFE8F5E9)
val LightOnPrimaryContainer = Color(0xFF0A4F24)
val LightSecondary = Color(0xFF00796B)
val LightBackground = Color(0xFFF8F9FC)
val LightSurface = Color(0xFFFFFFFF)
val LightSurfaceVariant = Color(0xFFEDEFF3)
val LightOutline = Color(0xFFD0D4DC)

private val DarkColorScheme = darkColorScheme(
    primary = DarkPrimary,
    onPrimary = DarkOnPrimary,
    primaryContainer = DarkPrimaryContainer,
    onPrimaryContainer = DarkOnPrimaryContainer,
    secondary = DarkSecondary,
    background = DarkBackground,
    surface = DarkSurface,
    surfaceVariant = DarkSurfaceVariant,
    outline = DarkOutline
)

private val LightColorScheme = lightColorScheme(
    primary = LightPrimary,
    onPrimary = LightOnPrimary,
    primaryContainer = LightPrimaryContainer,
    onPrimaryContainer = LightOnPrimaryContainer,
    secondary = LightSecondary,
    background = LightBackground,
    surface = LightSurface,
    surfaceVariant = LightSurfaceVariant,
    outline = LightOutline
)

@Composable
fun GatewayTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val prefs = androidx.compose.runtime.remember(context) { context.getSharedPreferences("gateway_appearance", 0) }
    val state = androidx.compose.runtime.remember(prefs) {
        val migratedV2 = prefs.getBoolean("aesthetic_v2_migrated", false)
        val rawKeyColor = prefs.getInt("key_color", DEFAULT_AESTHETIC_KEY_COLOR)
        if (!migratedV2 && (rawKeyColor == 0 || rawKeyColor == 0xFF009688.toInt())) {
            prefs.edit()
                .putInt("key_color", DEFAULT_AESTHETIC_KEY_COLOR)
                .putInt("accent", 0)
                .putBoolean("aesthetic_v2_migrated", true)
                .apply()
        } else if (!migratedV2) {
            prefs.edit().putBoolean("aesthetic_v2_migrated", true).apply()
        }
        androidx.compose.runtime.mutableStateOf(
            loadAppearanceFromPrefs(context)
        )
    }
    val settings = state.value
    val dark = when (settings.mode) { 1 -> false; 2 -> true; else -> darkTheme }
    // Keep the saved Monet configuration, but do not apply it while its switch is off.
    val fallbackAccent = when (settings.accent) {
        1 -> Color(0xFF0F8A5F)
        2 -> Color(0xFF5B5BD6)
        3 -> Color(0xFFD97706)
        else -> Color(DEFAULT_AESTHETIC_KEY_COLOR)
    }
    val accent = if (settings.keyColor != 0) Color(settings.keyColor) else fallbackAccent
    val base = if (settings.dynamic && Build.VERSION.SDK_INT >= 31) {
        if (dark) androidx.compose.material3.dynamicDarkColorScheme(context) else androidx.compose.material3.dynamicLightColorScheme(context)
    } else {
        val activePrimary = if (dark) androidx.compose.ui.graphics.lerp(accent, Color.White, 0.36f) else accent
        val activeContainer = androidx.compose.ui.graphics.lerp(accent, if (dark) Color(0xFF0F1216) else Color.White, if (dark) 0.78f else 0.88f)
        val onActiveContainer = if (dark) androidx.compose.ui.graphics.lerp(accent, Color.White, 0.72f) else accent
        (if (dark) DarkColorScheme else LightColorScheme).copy(
            primary = activePrimary,
            primaryContainer = activeContainer,
            onPrimaryContainer = onActiveContainer,
            secondary = activePrimary,
            secondaryContainer = activeContainer,
            onSecondaryContainer = onActiveContainer,
        )
    }
    val colorScheme = if (dark && settings.amoled) base.copy(background = Color.Black, surface = Color(0xFF0D0F12)) else base

    androidx.compose.runtime.CompositionLocalProvider(
        LocalAppearance provides settings,
        LocalGatewayDark provides dark,
        LocalSetAppearance provides { next ->
            val previous = state.value
            state.value = next
            prefs.edit().putInt("mode", next.mode).putBoolean("dynamic", next.dynamic)
                .putInt("accent", next.accent).putBoolean("amoled", next.amoled).putBoolean("blur", next.blur).putInt("key_color", next.keyColor)
                .putString("palette", next.palette).putBoolean("spec2025", next.spec2025).putBoolean("floating", next.floating)
                .putBoolean("coui", next.coui).putBoolean("show_badge", next.showBadge)
                .putString("card_order", next.cardOrder.joinToString(",") { it.name })
                .putLong("wallpaper_revision", next.wallpaper).putInt("wallpaper_opacity", next.wallpaperOpacity)
                .putString("font", next.font).putLong("font_revision", next.fontRevision)
                .putString("dashboard_layout", next.dashboardLayout.name)
                .putBoolean("material", next.material).putBoolean("aesthetic_v2_migrated", true).apply()
            if (previous.wallpaper != 0L && next.wallpaper == 0L) GatewayAsset.WALLPAPER.file(context).delete()
            if (previous.fontRevision != 0L && next.fontRevision == 0L) GatewayAsset.FONT.file(context).delete()
        }
    ) {
        top.yukonga.miuix.kmp.theme.MiuixTheme(
            controller = top.yukonga.miuix.kmp.theme.ThemeController(
                if (dark) top.yukonga.miuix.kmp.theme.ColorSchemeMode.MonetDark else top.yukonga.miuix.kmp.theme.ColorSchemeMode.MonetLight,
                keyColor = if (settings.dynamic && settings.keyColor == 0) colorScheme.primary else accent,
                isDark = dark,
                paletteStyle = runCatching { top.yukonga.miuix.kmp.theme.ThemePaletteStyle.valueOf(settings.palette) }
                    .getOrDefault(top.yukonga.miuix.kmp.theme.ThemePaletteStyle.TonalSpot),
                colorSpec = if (settings.spec2025) top.yukonga.miuix.kmp.theme.ThemeColorSpec.Spec2025
                    else top.yukonga.miuix.kmp.theme.ThemeColorSpec.Spec2021
            )
        ) {
            val generated = top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme
            val neutralPage = if (dark) {
                if (settings.amoled) Color.Black else Color(0xFF0F1216)
            } else {
                if (settings.coui) Color(0xFFF0F1F3) else Color(0xFFF4F6FA)
            }
            val neutralCard = if (dark) {
                if (settings.amoled) Color(0xFF12151A) else Color(0xFF181C22)
            } else {
                Color.White
            }
            val neutralText = if (dark) Color(0xFFECF0F5) else Color(0xFF181C23)
            val resolvedPrimary = if (settings.dynamic && Build.VERSION.SDK_INT >= 31) {
                colorScheme.primary
            } else if (dark) {
                androidx.compose.ui.graphics.lerp(accent, Color.White, 0.36f)
            } else {
                accent
            }
            val resolvedContainer = androidx.compose.ui.graphics.lerp(
                accent,
                if (dark) Color(0xFF0F1216) else Color.White,
                if (dark) 0.78f else 0.88f
            )
            val miuix = generated.copy(
                primary = resolvedPrimary,
                surface = neutralPage,
                background = neutralPage,
                surfaceContainer = neutralCard,
                surfaceVariant = neutralCard,
                onBackground = neutralText,
                onSurface = neutralText,
                onSurfaceContainer = neutralText
            )
            top.yukonga.miuix.kmp.theme.MiuixTheme(colors = miuix) {
            MaterialTheme(typography = gatewayTypography(settings), colorScheme = colorScheme.copy(
                primary = resolvedPrimary,
                primaryContainer = resolvedContainer,
                secondary = resolvedPrimary,
                secondaryContainer = resolvedContainer,
                background = neutralPage,
                surface = neutralCard,
                surfaceBright = neutralCard,
                surfaceContainer = neutralPage,
                outlineVariant = if (dark) Color(0xFF2A313D) else Color(0xFFE4E8F0),
                onBackground = neutralText,
                onSurface = neutralText,
                onSurfaceVariant = if (dark) Color(0xFF9AA3B2) else Color(0xFF5A6270)
            )) {
                androidx.compose.runtime.CompositionLocalProvider(
                    androidx.compose.material3.LocalContentColor provides neutralText,
                    top.yukonga.miuix.kmp.theme.LocalContentColor provides neutralText,
                    content = content
                )
            }
            }
        }
    }
}
