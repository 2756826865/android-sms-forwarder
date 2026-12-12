package org.fossify.messages.ui.compose.theme

internal const val DEFAULT_AESTHETIC_KEY_COLOR: Int = 0xFF2B5CE6.toInt()

internal data class AestheticThemePreset(
    val name: String,
    val subtitle: String,
    val colorInt: Int,
)

internal val AESTHETIC_THEME_PRESETS = listOf(
    AestheticThemePreset("星际钴蓝", "清透科技 · 默认", 0xFF2B5CE6.toInt()),
    AestheticThemePreset("松石翡翠", "温润青松 · 雅致", 0xFF0F8A5F.toInt()),
    AestheticThemePreset("苍穹青黛", "东方青黛 · 极客", 0xFF0E7490.toInt()),
    AestheticThemePreset("暮光鸢尾", "现代紫蓝 · 柔和", 0xFF5B5BD6.toInt()),
    AestheticThemePreset("森系鼠尾草", "莫兰迪绿 · 护眼", 0xFF4A7C59.toInt()),
    AestheticThemePreset("琥珀暖金", "秋日暖棕 · 质感", 0xFFD97706.toInt()),
    AestheticThemePreset("绯樱珊瑚", "灵动胭脂 · 醒目", 0xFFE11D48.toInt()),
    AestheticThemePreset("曜石岩灰", "无印极简 · 沉稳", 0xFF334155.toInt()),
)

internal fun resolveAppearanceSummary(settings: Appearance): String {
    val modeName = when (settings.mode) {
        1 -> "浅色模式"
        2 -> "深色模式"
        else -> "跟随系统"
    }
    val colorName = if (settings.dynamic) {
        "壁纸动态取色"
    } else {
        AESTHETIC_THEME_PRESETS.firstOrNull { it.colorInt == settings.keyColor }?.name
            ?: if (settings.keyColor != 0) "#%06X".format(settings.keyColor and 0xFFFFFF) else "星际钴蓝"
    }
    val uiStyle = when {
        settings.coui -> "COUI 风格"
        settings.material -> "现代卡片"
        else -> "圆润分组"
    }
    return "$colorName · $modeName · $uiStyle"
}

internal fun appearanceFromValues(values: Map<String, *>): Appearance {
    val material = values["material"] == true
    return Appearance(
        mode = values["mode"] as? Int ?: 0,
        dynamic = values["dynamic"] == true,
        accent = values["accent"] as? Int ?: 0,
        amoled = values["amoled"] == true,
        blur = values["blur"] == true,
        keyColor = values["key_color"] as? Int ?: DEFAULT_AESTHETIC_KEY_COLOR,
        palette = values["palette"] as? String ?: "TonalSpot",
        spec2025 = values["spec2025"] != false,
        floating = values["floating"] != false,
        material = material,
        coui = !material && values["coui"] == true,
        dashboardLayout = DashboardLayout.fromPreference(values["dashboard_layout"] as? String),
        cardOrder = DashboardCard.order(values["card_order"] as? String),
        showBadge = values["show_badge"] != false,
        wallpaper = values["wallpaper_revision"] as? Long ?: 0L,
        wallpaperOpacity = (values["wallpaper_opacity"] as? Int ?: 22).coerceIn(5, 60),
        font = values["font"] as? String ?: "system",
        fontRevision = values["font_revision"] as? Long ?: 0L,
    )
}

internal data class Appearance(
    val mode: Int = 0,
    val dynamic: Boolean = false,
    val accent: Int = 0,
    val amoled: Boolean = false,
    val blur: Boolean = false,
    val keyColor: Int = DEFAULT_AESTHETIC_KEY_COLOR,
    val palette: String = "TonalSpot",
    val spec2025: Boolean = true,
    val floating: Boolean = true,
    val material: Boolean = false,
    val coui: Boolean = false,
    val cardOrder: List<DashboardCard> = DashboardCard.entries,
    val showBadge: Boolean = true,
    val wallpaper: Long = 0L,
    val wallpaperOpacity: Int = 22,
    val font: String = "system",
    val fontRevision: Long = 0L,
    val dashboardLayout: DashboardLayout = DashboardLayout.AUTO,
) {
    // This action belongs to the color section. Never clear imported assets or layout preferences.
    fun resetPalette(): Appearance = copy(
        dynamic = false,
        accent = 0,
        keyColor = DEFAULT_AESTHETIC_KEY_COLOR,
        palette = "TonalSpot",
        spec2025 = true,
    )
}
