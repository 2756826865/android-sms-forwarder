package org.fossify.messages.ui.compose.theme

import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Message
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import org.fossify.messages.R
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.fossify.messages.ui.compose.diagnostics.KsuSettingsPage
import org.fossify.messages.ui.compose.navigation.LocalGatewayBottomPadding

@Composable
fun ColorPaletteScreenMiuix(
    onBack: () -> Unit,
) {
    AestheticAppearanceScreen(onBack = onBack)
}

@Composable
internal fun AestheticAppearanceScreen(
    onBack: () -> Unit,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val uiState = LocalAppearance.current
    val update = LocalSetAppearance.current
    val isDark = LocalGatewayDark.current
    val colors = MaterialTheme.colorScheme
    val primary = colors.primary
    val cardBg = colors.surface
    val outline = colors.outlineVariant
    val primaryText = colors.onSurface
    val secondaryText = colors.onSurfaceVariant

    var showCustomHex by remember { mutableStateOf(false) }
    var hexInput by remember(uiState.keyColor) {
        mutableStateOf(
            if (uiState.keyColor == 0) "" else "%06X".format(uiState.keyColor and 0xFFFFFF)
        )
    }
    val parsedHex = hexInput.trim().removePrefix("#").takeIf { it.length == 6 }?.toLongOrNull(16)?.toInt()

    KsuSettingsPage(title = "外观与主题", onBack = onBack) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 12.dp,
                bottom = LocalGatewayBottomPadding.current + 28.dp
            ),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item(key = "personalization") { PersonalizationPanel() }
            // 1. 全宽实时美学预览卡
            item(key = "live_preview") {
                Surface(
                    shape = RoundedCornerShape(22.dp),
                    color = cardBg,
                    border = BorderStroke(1.dp, outline),
                    shadowElevation = 1.5.dp,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "实时色彩预览",
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = primaryText
                                )
                                Text(
                                    text = resolveAppearanceSummary(uiState),
                                    fontSize = 11.5.sp,
                                    color = secondaryText,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Surface(
                                shape = RoundedCornerShape(16.dp),
                                color = primary.copy(alpha = if (isDark) 0.22f else 0.12f),
                                border = BorderStroke(1.dp, primary.copy(alpha = 0.45f))
                            ) {
                                Text(
                                    text = "📡 推送通道",
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = primary,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                )
                            }
                        }

                        // 模拟消息与统计条
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = colors.background,
                            border = BorderStroke(1.dp, outline),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(36.dp)
                                            .clip(CircleShape)
                                            .background(primary.copy(alpha = if (isDark) 0.22f else 0.12f)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text("💬", fontSize = 16.sp)
                                    }
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "网关节点运行正常",
                                            fontSize = 13.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = primaryText,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = "主题主色与状态语义绿清晰分层",
                                            fontSize = 11.sp,
                                            color = secondaryText,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                                Surface(
                                    shape = RoundedCornerShape(14.dp),
                                    color = primary
                                ) {
                                    Text(
                                        text = "主按钮",
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = colors.onPrimary,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                                    )
                                }
                            }
                        }

                        // 模拟底栏预览
                        val previewTabs = listOf(
                            "信息" to Icons.Rounded.Message,
                            "大盘" to Icons.Rounded.BarChart,
                            "通道" to Icons.Rounded.Extension,
                            "设置" to Icons.Rounded.Settings,
                        )
                        Surface(
                            shape = RoundedCornerShape(if (uiState.floating) 24.dp else 14.dp),
                            color = colors.background,
                            border = BorderStroke(1.dp, outline),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                previewTabs.forEachIndexed { idx, (label, icon) ->
                                    val active = idx == 2
                                    Column(
                                        modifier = Modifier
                                            .weight(1f)
                                            .clip(RoundedCornerShape(20.dp))
                                            .background(if (active) primary.copy(alpha = if (isDark) 0.22f else 0.13f) else Color.Transparent)
                                            .padding(vertical = 6.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally
                                    ) {
                                        Icon(
                                            imageVector = icon,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp),
                                            tint = if (active) primary else secondaryText
                                        )
                                        Text(
                                            text = label,
                                            fontSize = 10.sp,
                                            fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                                            color = if (active) primary else secondaryText
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 2. 明暗模式与屏幕底色
            item(key = "dark_mode_section") {
                ThemeSectionCard(title = "明暗显示模式", cardBg = cardBg, outline = outline, primaryText = primaryText) {
                    val modes = listOf(
                        0 to "🌗 跟随系统",
                        1 to "☀️ 浅色模式",
                        2 to "🌙 深色模式",
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val currentMode = uiState.mode.coerceIn(0, 2)
                        modes.forEach { (modeVal, label) ->
                            val selected = currentMode == modeVal
                            Surface(
                                onClick = { update(uiState.copy(mode = modeVal)) },
                                shape = RoundedCornerShape(14.dp),
                                color = if (selected) primary.copy(alpha = if (isDark) 0.22f else 0.12f) else colors.background,
                                border = BorderStroke(1.dp, if (selected) primary else outline),
                                modifier = Modifier.weight(1f).height(40.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize().padding(horizontal = 4.dp)) {
                                    Text(
                                        text = label,
                                        fontSize = 12.sp,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                        color = if (selected) primary else secondaryText,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }
                        }
                    }

                    ThemeToggleRow(
                        title = "OLED 纯黑深色背景",
                        subtitle = "深色模式下将页面底色转为纯黑，更省电通透",
                        checked = uiState.amoled,
                        primary = primary,
                        primaryText = primaryText,
                        secondaryText = secondaryText,
                        onCheckedChange = { update(uiState.copy(amoled = it)) }
                    )
                }
            }

            // 3. 精选美学主题色色盘
            item(key = "color_swatches_section") {
                ThemeSectionCard(title = "精选美学主题色", cardBg = cardBg, outline = outline, primaryText = primaryText) {
                    AESTHETIC_THEME_PRESETS.chunked(2).forEach { rowPresets ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            rowPresets.forEach { preset ->
                                val swatchColor = Color(preset.colorInt)
                                val isSelected = !uiState.dynamic && uiState.keyColor == preset.colorInt
                                Surface(
                                    onClick = {
                                        update(uiState.copy(keyColor = preset.colorInt, dynamic = false, accent = 0))
                                    },
                                    shape = RoundedCornerShape(16.dp),
                                    color = if (isSelected) swatchColor.copy(alpha = if (isDark) 0.22f else 0.10f) else colors.background,
                                    border = BorderStroke(
                                        width = if (isSelected) 1.5.dp else 1.dp,
                                        color = if (isSelected) swatchColor else outline
                                    ),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 12.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(26.dp)
                                                .clip(CircleShape)
                                                .background(swatchColor)
                                                .border(1.dp, Color.White.copy(alpha = 0.35f), CircleShape),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            if (isSelected) {
                                                Icon(
                                                    imageVector = Icons.Rounded.Check,
                                                    contentDescription = null,
                                                    tint = contrastForeground(swatchColor),
                                                    modifier = Modifier.size(15.dp)
                                                )
                                            }
                                        }
                                        Spacer(modifier = Modifier.width(10.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = preset.name,
                                                fontSize = 13.sp,
                                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.SemiBold,
                                                color = primaryText,
                                                maxLines = 1,
                                                softWrap = false,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = preset.subtitle,
                                                fontSize = 10.5.sp,
                                                color = secondaryText,
                                                maxLines = 1,
                                                softWrap = false,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        ThemeToggleRow(
                            title = "跟随系统壁纸动态取色 (Monet)",
                            subtitle = "Android 12+ 自动提取桌面壁纸主色调",
                            checked = uiState.dynamic,
                            primary = primary,
                            primaryText = primaryText,
                            secondaryText = secondaryText,
                            onCheckedChange = { enabled ->
                                update(
                                    uiState.copy(
                                        dynamic = enabled,
                                        keyColor = if (!enabled && uiState.keyColor == 0) DEFAULT_AESTHETIC_KEY_COLOR else uiState.keyColor
                                    )
                                )
                            }
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TextButton(onClick = { showCustomHex = !showCustomHex }) {
                            Text(
                                text = if (showCustomHex) "收起自定义色号 ▲" else "🎨 自定义十六进制色号 ▼",
                                fontSize = 12.sp,
                                color = primary
                            )
                        }
                        TextButton(onClick = {
                            val defaults = uiState.resetPalette()
                            update(defaults)
                            hexInput = "%06X".format(defaults.keyColor and 0xFFFFFF)
                            android.widget.Toast.makeText(context, "已恢复默认配色，其他外观设置不变", android.widget.Toast.LENGTH_SHORT).show()
                        }) {
                            Text("恢复默认配色", fontSize = 12.sp, color = secondaryText)
                        }
                    }

                    if (showCustomHex) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedTextField(
                                value = hexInput,
                                onValueChange = { hexInput = it.take(7) },
                                label = { Text("输入 6 位色值 (如 2B5CE6)") },
                                singleLine = true,
                                isError = hexInput.isNotEmpty() && parsedHex == null,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedButton(
                                enabled = parsedHex != null,
                                onClick = {
                                    parsedHex?.let {
                                        update(uiState.copy(keyColor = it or 0xFF000000.toInt(), dynamic = false))
                                        android.widget.Toast.makeText(context, "配色已应用，显示时会自动调整对比度", android.widget.Toast.LENGTH_SHORT).show()
                                    }
                                },
                                shape = RoundedCornerShape(14.dp),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = primary)
                            ) {
                                Text("应用", maxLines = 1, softWrap = false)
                            }
                        }
                    }
                }
            }

            // 4. 界面排版风格与导航底栏
            item(key = "layout_and_dock_section") {
                ThemeSectionCard(
                    title = stringResource(R.string.dashboard_layout_title),
                    cardBg = cardBg,
                    outline = outline,
                    primaryText = primaryText,
                ) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        DashboardLayout.entries.forEach { layout ->
                            val label = when (layout) {
                                DashboardLayout.AUTO -> R.string.dashboard_layout_auto
                                DashboardLayout.GRID -> R.string.dashboard_layout_grid
                                DashboardLayout.COMPACT -> R.string.dashboard_layout_compact
                            }
                            FilterChip(
                                selected = uiState.dashboardLayout == layout,
                                onClick = { update(uiState.copy(dashboardLayout = layout)) },
                                label = { Text(stringResource(label)) },
                            )
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                ThemeSectionCard(title = "排版风格与底部导航栏", cardBg = cardBg, outline = outline, primaryText = primaryText) {
                    ThemeToggleRow(
                        title = "悬浮胶囊导航底栏",
                        subtitle = "底部采用轻盈圆角悬浮胶囊栏替代传统通栏",
                        checked = uiState.floating,
                        primary = primary,
                        primaryText = primaryText,
                        secondaryText = secondaryText,
                        onCheckedChange = { update(uiState.copy(floating = it)) }
                    )

                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        ThemeToggleRow(
                            title = "底栏实时毛玻璃效果",
                            subtitle = "开启悬浮底栏背景模糊与液态光泽 (Android 13+)",
                            checked = uiState.blur,
                            primary = primary,
                            primaryText = primaryText,
                            secondaryText = secondaryText,
                            onCheckedChange = { update(uiState.copy(blur = it)) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ThemeSectionCard(
    title: String,
    cardBg: Color,
    outline: Color,
    primaryText: Color,
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(22.dp),
        color = cardBg,
        border = BorderStroke(1.dp, outline),
        shadowElevation = 1.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = title,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                color = primaryText
            )
            content()
        }
    }
}

@Composable
private fun ThemeToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    primary: Color,
    primaryText: Color,
    secondaryText: Color,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(text = title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = primaryText)
            Text(text = subtitle, fontSize = 11.5.sp, color = secondaryText)
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                checkedTrackColor = primary
            )
        )
    }
}
