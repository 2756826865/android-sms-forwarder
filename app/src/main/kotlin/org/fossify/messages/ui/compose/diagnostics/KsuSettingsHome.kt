// Scheme A: Grouped White Cards with Standard Grey Border (#CBD5E1 light / #2E3746 dark) and hairline dividers.
package org.fossify.messages.ui.compose.diagnostics

import android.content.Context
import android.os.Build
import android.os.PowerManager
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.automirrored.rounded.Message
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import org.fossify.messages.BuildConfig
import org.fossify.messages.forwarding.MultiForwardConfig
import org.fossify.messages.helpers.Config
import org.fossify.messages.helpers.DeviceCompatHelper
import org.fossify.messages.ui.compose.navigation.LocalGatewayBottomPadding
import org.fossify.messages.ui.compose.theme.GatewayGreen
import org.fossify.messages.ui.compose.theme.LocalAppearance
import org.fossify.messages.ui.compose.theme.LocalGatewayDark
import org.fossify.messages.ui.compose.theme.resolveAppearanceSummary
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun KsuSettingsHome(
    onOpen: (String) -> Unit,
    onOverlayChanged: (Boolean) -> Unit = {},
) {
    SchemeASettingsHome(onOpen = onOpen, onOverlayChanged = onOverlayChanged)
}

@Composable
internal fun SchemeASettingsHome(
    onOpen: (String) -> Unit,
    onOverlayChanged: (Boolean) -> Unit = {},
) {
    val context = LocalContext.current
    val isDark = LocalGatewayDark.current
    val appearance = LocalAppearance.current
    val primary = MaterialTheme.colorScheme.primary
    val pageBg = MaterialTheme.colorScheme.background
    val cardBg = MaterialTheme.colorScheme.surface
    // 方案 A 标准灰边：浅色 #CBD5E1，深色 #2E3746
    val cardBorderColor = if (isDark) Color(0xFF2E3746) else Color(0xFFCBD5E1)
    val dividerColor = if (isDark) Color(0xFF242B37) else Color(0xFFE2E8F0)
    val primaryText = MaterialTheme.colorScheme.onSurface
    val secondaryText = MaterialTheme.colorScheme.onSurfaceVariant

    var logsOpen by remember { mutableStateOf(false) }
    var aboutOpen by remember { mutableStateOf(false) }
    var resumeTick by remember { mutableIntStateOf(0) }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) resumeTick++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val appearanceSummary = resolveAppearanceSummary(appearance)
    var showForwardSettings by remember { mutableStateOf(false) }
    if (showForwardSettings) {
        org.fossify.messages.ui.compose.forwarding.ForwardSettingsDialog(
            onDismiss = { showForwardSettings = false }
        )
    }
    // Dismissing a Compose dialog does not resume its Activity.
    val forwardSummary = remember(resumeTick, showForwardSettings) {
        val mf = MultiForwardConfig(context)
        val simText = listOf(mf.simOneLabel, mf.simTwoLabel).filter { it.isNotBlank() }.joinToString("/")
            .ifBlank { "双卡显示名称" }
        val maskText = if (mf.enablePrivacyMask) "脱敏已开" else "脱敏未开"
        val burstText = if (mf.burstProtectionEnabled) "防轰炸已开" else "防轰炸未开"
        "$simText · $maskText · $burstText"
    }
    val (keepAliveSummary, isKeepAliveReady) = remember(resumeTick) {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val batteryOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            pm?.isIgnoringBatteryOptimizations(context.packageName) == true
        } else true
        val smsOk = DeviceCompatHelper.isDefaultSmsApp(context)
        val text = when {
            batteryOk && smsOk -> "已加电池白名单 · 默认短信已开启"
            !batteryOk && !smsOk -> "待开启电池白名单与默认短信角色"
            !batteryOk -> "待加入电池优化白名单"
            else -> "电池无限制 · 未设为默认短信"
        }
        text to (batteryOk && smsOk)
    }
    val smsDisplaySummary = remember(resumeTick) {
        val cfg = Config.newInstance(context)
        val recycle = if (cfg.useRecycleBin) "回收站已开" else "回收站已关"
        val blockedCount = cfg.blockedKeywords.size + cfg.blacklistedNumbers.size
        "$recycle · 拦截名单 $blockedCount 项 · 密度 ${cfg.homeListDensity} 行"
    }

    SupportDialogsHost(
        logsOpen = logsOpen,
        onDismissLogs = { logsOpen = false },
        aboutOpen = aboutOpen,
        onDismissAbout = { aboutOpen = false },
        onOverlayChanged = onOverlayChanged
    )

    androidx.compose.material3.Scaffold(
        containerColor = if (org.fossify.messages.ui.compose.theme.LocalAppearance.current.wallpaper != 0L) androidx.compose.ui.graphics.Color.Transparent else pageBg,
        contentWindowInsets = WindowInsets(0, 0, 0, 0)
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .statusBarsPadding()
        ) {
            // 顶部标题区（与信息/大盘/通道风格完全一致）
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp)
            ) {
                Text(
                    text = "设置",
                    fontSize = if (appearance.coui) 34.sp else 22.sp,
                    fontWeight = FontWeight.Bold,
                    color = primaryText
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = "主题外观 · 转发策略 · 后台守护 · 明文诊断日志",
                    fontSize = 12.sp,
                    color = secondaryText
                )
            }

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = 4.dp,
                    bottom = LocalGatewayBottomPadding.current + 24.dp
                ),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // 分组 1：个性化与显示（外观与主题置顶首位）
                item(key = "group_appearance") {
                    BorderedSettingsGroupCard(
                        groupTitle = "个性化与显示",
                        cardBg = cardBg,
                        borderColor = cardBorderColor,
                        secondaryText = secondaryText
                    ) {
                        BorderedSettingRow(
                            title = "外观与主题",
                            summary = appearanceSummary,
                            icon = Icons.Rounded.Palette,
                            iconTint = primary,
                            iconBg = primary.copy(alpha = if (isDark) 0.22f else 0.11f),
                            primaryText = primaryText,
                            secondaryText = secondaryText,
                            onClick = { onOpen("外观与主题") }
                        )
                        HorizontalDivider(thickness = 0.8.dp, color = dividerColor, modifier = Modifier.padding(start = 62.dp))
                        BorderedSettingRow(
                            title = "短信与显示",
                            summary = smsDisplaySummary,
                            icon = Icons.AutoMirrored.Rounded.Message,
                            iconTint = Color(0xFF0F8A5F),
                            iconBg = Color(0xFF0F8A5F).copy(alpha = if (isDark) 0.22f else 0.11f),
                            primaryText = primaryText,
                            secondaryText = secondaryText,
                            onClick = { onOpen("短信与显示") }
                        )
                    }
                }

                // 分组 2：核心转发与守护
                item(key = "group_core_guard") {
                    BorderedSettingsGroupCard(
                        groupTitle = "核心转发与守护",
                        cardBg = cardBg,
                        borderColor = cardBorderColor,
                        secondaryText = secondaryText
                    ) {
                        BorderedSettingRow(
                            title = "转发与双卡总设置",
                            summary = forwardSummary,
                            icon = Icons.Rounded.Tune,
                            iconTint = Color(0xFF4F46E5),
                            iconBg = Color(0xFF4F46E5).copy(alpha = if (isDark) 0.22f else 0.11f),
                            primaryText = primaryText,
                            secondaryText = secondaryText,
                            onClick = { showForwardSettings = true }
                        )
                        HorizontalDivider(thickness = 0.8.dp, color = dividerColor, modifier = Modifier.padding(start = 62.dp))
                        BorderedSettingRow(
                            title = "保活设置",
                            summary = keepAliveSummary,
                            icon = Icons.Rounded.Shield,
                            iconTint = Color(0xFF16A34A),
                            iconBg = Color(0xFF16A34A).copy(alpha = if (isDark) 0.22f else 0.11f),
                            badgeText = if (isKeepAliveReady) "已就绪" else null,
                            badgeColor = GatewayGreen,
                            primaryText = primaryText,
                            secondaryText = secondaryText,
                            onClick = { onOpen("保活设置") }
                        )
                        HorizontalDivider(thickness = 0.8.dp, color = dividerColor, modifier = Modifier.padding(start = 62.dp))
                        BorderedSettingRow(
                            title = "备份与恢复",
                            summary = "明文 JSON 配置文件导出与导入",
                            icon = Icons.Rounded.Save,
                            iconTint = Color(0xFFD97706),
                            iconBg = Color(0xFFD97706).copy(alpha = if (isDark) 0.22f else 0.11f),
                            primaryText = primaryText,
                            secondaryText = secondaryText,
                            onClick = { onOpen("备份与恢复") }
                        )
                    }
                }

                // 分组 3：诊断与关于（严格按 诊断 / 教程 / 日志 / 关于 四项排列）
                item(key = "group_diag_about") {
                    BorderedSettingsGroupCard(
                        groupTitle = "诊断与关于",
                        cardBg = cardBg,
                        borderColor = cardBorderColor,
                        secondaryText = secondaryText
                    ) {
                        BorderedSettingRow(
                            title = "诊断",
                            summary = "短信链路、转发队列、Root 状态与体检报告",
                            icon = Icons.Rounded.BugReport,
                            iconTint = Color(0xFFDC2626),
                            iconBg = Color(0xFFDC2626).copy(alpha = if (isDark) 0.22f else 0.11f),
                            primaryText = primaryText,
                            secondaryText = secondaryText,
                            onClick = { onOpen("诊断与报告") }
                        )
                        HorizontalDivider(thickness = 0.8.dp, color = dividerColor, modifier = Modifier.padding(start = 62.dp))
                        BorderedSettingRow(
                            title = "教程",
                            summary = "各通道配置指南、常见问题与交流群",
                            icon = Icons.AutoMirrored.Rounded.HelpOutline,
                            iconTint = Color(0xFF0E7490),
                            iconBg = Color(0xFF0E7490).copy(alpha = if (isDark) 0.22f else 0.11f),
                            primaryText = primaryText,
                            secondaryText = secondaryText,
                            onClick = { onOpen("帮助与反馈") }
                        )
                        HorizontalDivider(thickness = 0.8.dp, color = dividerColor, modifier = Modifier.padding(start = 62.dp))
                        BorderedSettingRow(
                            title = "日志",
                            summary = "完整明文导出运行日志、转发流水与进程 Logcat",
                            icon = Icons.Rounded.Description,
                            iconTint = primary,
                            iconBg = primary.copy(alpha = if (isDark) 0.22f else 0.11f),
                            primaryText = primaryText,
                            secondaryText = secondaryText,
                            onClick = { logsOpen = true }
                        )
                        HorizontalDivider(thickness = 0.8.dp, color = dividerColor, modifier = Modifier.padding(start = 62.dp))
                        BorderedSettingRow(
                            title = "关于",
                            summary = "版本 v${BuildConfig.VERSION_NAME} · 更新日志、开源许可与源码",
                            icon = Icons.Rounded.Info,
                            iconTint = Color(0xFF64748B),
                            iconBg = Color(0xFF64748B).copy(alpha = if (isDark) 0.22f else 0.12f),
                            primaryText = primaryText,
                            secondaryText = secondaryText,
                            onClick = { aboutOpen = true }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BorderedSettingsGroupCard(
    groupTitle: String,
    cardBg: Color,
    borderColor: Color,
    secondaryText: Color,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = groupTitle,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            color = secondaryText,
            modifier = Modifier.padding(start = 4.dp)
        )
        Surface(
            shape = RoundedCornerShape(if (LocalAppearance.current.coui) 26.dp else 20.dp),
            color = cardBg,
            border = if (LocalAppearance.current.coui) null else BorderStroke(1.dp, borderColor),
            shadowElevation = if (LocalAppearance.current.coui) 0.dp else 1.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.fillMaxWidth(), content = content)
        }
    }
}

@Composable
private fun BorderedSettingRow(
    title: String,
    summary: String,
    icon: ImageVector,
    iconTint: Color,
    iconBg: Color,
    primaryText: Color,
    secondaryText: Color,
    badgeText: String? = null,
    badgeColor: Color = GatewayGreen,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(if (LocalAppearance.current.coui) Color.Transparent else iconBg),
            contentAlignment = Alignment.Center
        ) {
            androidx.compose.material3.Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (LocalAppearance.current.coui) primaryText else iconTint,
                modifier = Modifier.size(20.dp)
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
            Text(
                text = title,
                fontSize = 14.5.sp,
                fontWeight = FontWeight.Bold,
                color = primaryText,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = summary,
                fontSize = 11.5.sp,
                color = secondaryText,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (badgeText != null) {
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = badgeColor.copy(alpha = 0.14f)
            ) {
                Text(
                    text = badgeText,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = badgeColor,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.5.dp)
                )
            }
            Spacer(modifier = Modifier.width(6.dp))
        }
        Text(
            text = "›",
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold,
            color = secondaryText.copy(alpha = 0.65f)
        )
    }
}

/** Shared secondary-page chrome, using the same Miuix scaffold as upstream. */
@Composable
internal fun KsuSettingsPage(title: String, onBack: () -> Unit, content: @Composable (PaddingValues) -> Unit) {
    if (LocalAppearance.current.coui) {
        GroupedSettingsPage(title, onBack, content)
        return
    }
    if (LocalAppearance.current.material) {
        MaterialSettingsPage(title, onBack, content)
        return
    }
    Scaffold(
        topBar = {
            top.yukonga.miuix.kmp.basic.SmallTopAppBar(title = title, navigationIcon = {
                androidx.compose.material3.IconButton(onClick = onBack) {
                    Icon(
                        Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "返回",
                        tint = MiuixTheme.colorScheme.primary
                    )
                }
            })
        },
        contentWindowInsets = WindowInsets.systemBars.add(WindowInsets.displayCutout).only(WindowInsetsSides.Horizontal),
        content = content
    )
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun MaterialSettingsPage(title: String, onBack: () -> Unit, content: @Composable (PaddingValues) -> Unit) {
    org.fossify.messages.ui.compose.ksu.material.ExpressiveScaffold(topBar = {
        androidx.compose.material3.TopAppBar(title = { Text(title) }, navigationIcon = {
            androidx.compose.material3.IconButton(onClick = onBack) {
                androidx.compose.material3.Icon(Icons.AutoMirrored.Rounded.ArrowBack, "返回")
            }
        })
    }, content = content)
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun GroupedSettingsPage(title: String, onBack: () -> Unit, content: @Composable (PaddingValues) -> Unit) {
    val scroll = androidx.compose.material3.TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    androidx.compose.material3.Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        topBar = {
            androidx.compose.material3.LargeTopAppBar(
                title = { Text(title, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    androidx.compose.material3.FilledTonalIconButton(onClick = onBack) {
                        androidx.compose.material3.Icon(Icons.AutoMirrored.Rounded.ArrowBack, "返回")
                    }
                },
                scrollBehavior = scroll,
            )
        },
        content = content,
    )
}
