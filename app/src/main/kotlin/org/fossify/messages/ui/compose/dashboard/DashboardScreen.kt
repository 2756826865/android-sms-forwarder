package org.fossify.messages.ui.compose.dashboard

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.platform.LocalDensity
import org.fossify.messages.ui.compose.theme.DashboardLayout
import org.fossify.messages.ui.compose.theme.DashboardCard
import org.fossify.messages.ui.compose.theme.LocalAppearance
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.fossify.messages.BuildConfig
import kotlinx.coroutines.launch
import org.fossify.messages.R
import org.fossify.messages.forwarding.ForwardingChannels
import org.fossify.messages.ui.common.UiState
import org.fossify.messages.ui.compose.components.GatewayCard
import org.fossify.messages.ui.compose.components.MetricGauge
import org.fossify.messages.ui.compose.components.StatusBadge
import org.fossify.messages.ui.compose.theme.AppBackground
import org.fossify.messages.ui.compose.theme.BrandGreen
import org.fossify.messages.ui.compose.theme.BrandGreenDark
import org.fossify.messages.ui.compose.theme.BrandGreenSoft
import org.fossify.messages.ui.compose.theme.DarkBackground
import org.fossify.messages.ui.compose.theme.DarkOutline
import org.fossify.messages.ui.compose.theme.DarkSurface
import org.fossify.messages.ui.compose.theme.GatewayBlue
import org.fossify.messages.ui.compose.theme.GatewayGreen
import org.fossify.messages.ui.compose.theme.GatewayOrange
import org.fossify.messages.ui.compose.theme.GatewayPurple
import org.fossify.messages.ui.compose.theme.GatewayRed
import org.fossify.messages.ui.compose.theme.OutlineSoft
import org.fossify.messages.ui.compose.theme.RefreshIconBlue
import org.fossify.messages.ui.compose.theme.SurfaceCard
import org.fossify.messages.ui.compose.theme.TextPrimary
import org.fossify.messages.ui.compose.theme.TextSecondary
import org.fossify.messages.ui.compose.theme.TextTertiary
import org.fossify.messages.ui.dashboard.DashboardViewModel
import org.fossify.messages.ui.dashboard.model.DashboardStats
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DashboardScreen(
    viewModel: DashboardViewModel,
    onRequestDefaultSms: () -> Unit = {},
    onNavigateToOperations: () -> Unit = {},
    onSwitchToClassic: () -> Unit = {}
) {
    val uiState by viewModel.uiState.collectAsState()
    val isDark = org.fossify.messages.ui.compose.theme.LocalGatewayDark.current
    val pageBgColor = androidx.compose.material3.MaterialTheme.colorScheme.background
    val primaryTextColor = if (isDark) Color.White else TextPrimary
    val secondaryTextColor = if (isDark) Color(0xFF9CA3AF) else TextSecondary

    androidx.compose.runtime.LaunchedEffect(Unit) {
        viewModel.loadStats()
    }

    Scaffold(
        containerColor = if (org.fossify.messages.ui.compose.theme.LocalAppearance.current.wallpaper != 0L) androidx.compose.ui.graphics.Color.Transparent else pageBgColor
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            // 顶部 Header (紧凑舒适排版)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 6.dp)) {
                    Text(
                        text = "运行大盘",
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                        color = primaryTextColor,
                        maxLines = 1,
                        softWrap = false
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "版本 v${BuildConfig.VERSION_NAME} · 节点保活态势感知",
                        fontSize = 12.sp,
                        color = secondaryTextColor,
                        maxLines = 2,
                        softWrap = true
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Surface(
                        onClick = onSwitchToClassic,
                        shape = RoundedCornerShape(18.dp),
                        color = BrandGreen.copy(alpha = if (isDark) 0.20f else 0.12f),
                        modifier = Modifier.height(34.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "📱 经典版",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = BrandGreen,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }

                    Surface(
                        onClick = { viewModel.loadStats() },
                        shape = RoundedCornerShape(10.dp),
                        color = androidx.compose.material3.MaterialTheme.colorScheme.surface,
                        shadowElevation = 2.dp,
                        border = BorderStroke(1.dp, if (isDark) DarkOutline else OutlineSoft),
                        modifier = Modifier.size(34.dp)
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.fillMaxSize()
                        ) {
                            Icon(
                                painter = painterResource(id = R.drawable.ic_refresh_modern),
                                contentDescription = "刷新",
                                tint = RefreshIconBlue,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }

            when (val state = uiState) {
                is UiState.Loading -> {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(color = BrandGreen)
                    }
                }
                is UiState.Error -> {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(16.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "加载大盘异常: ${state.message}",
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
                is UiState.Success -> {
                    DashboardContent(
                        stats = state.data,
                        modifier = Modifier.fillMaxSize(),
                        onRefresh = { viewModel.loadStats() },
                        onRequestDefaultSms = onRequestDefaultSms,
                        onNavigateToOperations = onNavigateToOperations,
                        onSwitchToClassic = onSwitchToClassic
                    )
                }
                UiState.Idle -> Unit
            }
        }
    }
}

@Composable
fun DashboardContent(
    stats: DashboardStats,
    modifier: Modifier = Modifier,
    onRefresh: () -> Unit = {},
    onRequestDefaultSms: () -> Unit = {},
    onNavigateToOperations: () -> Unit = {},
    onSwitchToClassic: () -> Unit = {}
) {
    val context = LocalContext.current
    val channelRepo = remember { org.fossify.messages.forwarding.repository.ChannelRepository.getInstance(context) }
    val channelInstances by channelRepo.instancesFlow.collectAsState()
    var selectedRecord by remember { mutableStateOf<org.fossify.messages.forwarding.ForwardingHistoryRecord?>(null) }
    var retryConfirmRecord by remember { mutableStateOf<org.fossify.messages.forwarding.ForwardingHistoryRecord?>(null) }
    var historyFilter by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("ALL") }
    val retryScope = androidx.compose.runtime.rememberCoroutineScope()
    val timeFormat = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }
    val isDark = org.fossify.messages.ui.compose.theme.LocalGatewayDark.current

    fun resolveChannelName(channel: String): String {
        if (channel.startsWith("instance_")) {
            val instId = channel.removePrefix("instance_")
            val found = channelInstances.firstOrNull { it.id == instId }
            if (found != null) return found.name
            return "实例 " + instId.take(8) + "…"
        }
        return ForwardingChannels.displayName(channel)
    }

    // Configuration indicator, not a measurement or guarantee of background survival.
    val healthDataAvailable = stats.collectionFailures.isEmpty()
    val healthScore = remember(stats) {
        var score = 100
        if (!stats.isDefaultSmsApp) score -= 30
        if (stats.isBatteryOptimized) score -= 25
        if (!stats.isNotificationEnabled) score -= 20
        if (stats.failedOutboxCount > 0) score -= 15
        if (stats.todayFailedSendCount > 0) score -= 10
        score.coerceIn(10, 100)
    }

    val scoreColor = when {
        !healthDataAvailable -> GatewayOrange
        healthScore >= 90 -> GatewayGreen
        healthScore >= 70 -> GatewayOrange
        else -> GatewayRed
    }

    val scoreDescription = when {
        !healthDataAvailable -> "⚠️ 部分检查未完成，请重试"
        healthScore >= 90 -> "🛡️ 已检查配置正常 · 后台稳定性仍取决于系统"
        healthScore >= 70 -> "⚠️ 存在休眠风险 · 请点击下面黄色字"
        else -> "⚠️ 多项配置需要检查 · 请查看下面提示"
    }

    val appearance = LocalAppearance.current
    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = 4.dp,
            bottom = org.fossify.messages.ui.compose.navigation.LocalGatewayBottomPadding.current
        ),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (stats.collectionFailures.isNotEmpty()) {
            item { Text("部分统计读取失败，未知值不代表零：" + stats.collectionFailures.joinToString("、"), color = GatewayOrange) }
        }

        // 顶部保活预警条 (单排紧凑，动态显示得分)
        if (!healthDataAvailable || healthScore < 90) {
            item {
                Surface(
                    color = GatewayOrange.copy(alpha = 0.12f),
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, GatewayOrange.copy(alpha = 0.25f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onNavigateToOperations() }
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = if (healthDataAvailable) "⚠️ 当前配置参考分: $healthScore" else "⚠️ 检查数据不完整，暂不评分",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = GatewayOrange,
                            maxLines = 1,
                            softWrap = false
                        )
                        Text(
                            text = "保活设置 ›",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = GatewayOrange,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }
        }

        val healthCard: @Composable LazyItemScope.() -> Unit = {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = androidx.compose.material3.MaterialTheme.colorScheme.surface,
                shadowElevation = 2.dp,
                border = BorderStroke(1.dp, if (isDark) DarkOutline else Color(0xFFF0F3F7)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(15.dp)) {
                    // 卡片标题行 + 右侧状态 Chip
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "运行状态",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (isDark) Color.White else TextPrimary
                        )

                        val isOnline = !stats.isBatteryOptimized
                        val badgeBg = if (isOnline) GatewayGreen.copy(alpha = if (isDark) 0.20f else 0.12f) else Color(0xFFFFF3E0)
                        val badgeColor = if (isOnline) GatewayGreen else GatewayOrange
                        val badgeText = if (isOnline) "● 运行正常" else "● 状态受限"

                        if (appearance.showBadge) Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = badgeBg
                        ) {
                            Text(
                                text = badgeText,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = badgeColor,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(
                                text = "设备: ${Build.MANUFACTURER.uppercase()} ${Build.MODEL}",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (isDark) Color.White else TextPrimary,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(modifier = Modifier.height(3.dp))
                            Text(
                                text = "系统: Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
                                fontSize = 12.sp,
                                color = if (isDark) Color(0xFF9CA3AF) else TextSecondary,
                                maxLines = 1,
                                softWrap = false
                            )
                            Spacer(modifier = Modifier.height(3.dp))
                            Text(
                                text = scoreDescription,
                                fontSize = 12.sp,
                                color = scoreColor,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        // 动态健康分仪表盘
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.size(68.dp)
                        ) {
                            CircularProgressIndicator(
                                progress = { if (healthDataAvailable) healthScore.toFloat() / 100f else 0f },
                                modifier = Modifier.fillMaxSize(),
                                color = scoreColor,
                                strokeWidth = 6.dp,
                                trackColor = scoreColor.copy(alpha = 0.15f)
                            )
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(
                                    text = if (healthDataAvailable) "$healthScore" else "—",
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 18.sp,
                                    color = scoreColor
                                )
                                Text(
                                    text = "配置参考",
                                    fontSize = 8.5.sp,
                                    color = if (isDark) Color(0xFF9CA3AF) else TextSecondary
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    FlowRow(
                        maxItemsInEachRow = if (LocalDensity.current.fontScale > 1.25f) 1 else 3,
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        val isBatteryOk = !stats.isBatteryOptimized
                        val isSmsOk = stats.isDefaultSmsApp
                        val isNotifOk = stats.isNotificationEnabled

                        StatusChipItem(
                            icon = "🔋",
                            text = if (isBatteryOk) "已加白名单" else "未设白名单",
                            isOk = isBatteryOk,
                            modifier = Modifier.weight(1f),
                            onClick = {
                                try {
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                                        val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                                            data = Uri.parse("package:${context.packageName}")
                                        }
                                        context.startActivity(intent)
                                    } else {
                                        onNavigateToOperations()
                                    }
                                } catch (e: Exception) {
                                    try {
                                        context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                                    } catch (_: Exception) {
                                        onNavigateToOperations()
                                    }
                                }
                            }
                        )
                        StatusChipItem(
                            icon = "💬",
                            text = if (isSmsOk) "默认短信" else "未设默认",
                            isOk = isSmsOk,
                            modifier = Modifier.weight(1f),
                            onClick = {
                                onRequestDefaultSms()
                            }
                        )
                        StatusChipItem(
                            icon = "🔔",
                            text = if (isNotifOk) "通知正常" else "通知未开",
                            isOk = isNotifOk,
                            modifier = Modifier.weight(1f),
                            onClick = {
                                try {
                                    val intent = Intent().apply {
                                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                            action = Settings.ACTION_APP_NOTIFICATION_SETTINGS
                                            putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                                        } else {
                                            action = "android.settings.APP_NOTIFICATION_SETTINGS"
                                            putExtra("app_package", context.packageName)
                                            putExtra("app_uid", context.applicationInfo.uid)
                                        }
                                    }
                                    context.startActivity(intent)
                                } catch (e: Exception) {
                                    Toast.makeText(context, "请在系统设置中允许本应用的通知权限", Toast.LENGTH_SHORT).show()
                                }
                            }
                        )
                    }
                }
            }
        }

        val metricsCard: @Composable LazyItemScope.() -> Unit = {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = androidx.compose.material3.MaterialTheme.colorScheme.surface,
                shadowElevation = 2.dp,
                border = BorderStroke(1.dp, if (isDark) DarkOutline else Color(0xFFF0F3F7)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(15.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = if (isDark) Color(0xFF1B3322) else BrandGreenSoft,
                            modifier = Modifier.size(28.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                                Text("📶", fontSize = 14.sp)
                            }
                        }
                        Text(
                            text = "今日短信与转发",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (isDark) Color.White else TextPrimary
                        )
                    }

                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = "成功、队列与失败可查看今日实际转发；成功表示通道受理。",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    val layout = appearance.dashboardLayout
                    val metrics = listOf(
                        DashboardMetric("ALL", "收件(全部)", stats.todayReceivedCount, "📩", GatewayBlue),
                        DashboardMetric("SUCCESS", "成功", stats.todayForwardSuccessCount, "✅", GatewayGreen),
                        DashboardMetric("PENDING", "队列", stats.todayForwardPendingCount, "📦", GatewayBlue),
                        DashboardMetric("FAILED", "失败", stats.todayForwardFailedCount, "⚠️", GatewayRed),
                    )
                    BoxWithConstraints(Modifier.fillMaxWidth()) {
                        val columns = layout.columns(maxWidth.value, LocalDensity.current.fontScale, metrics.maxOf { it.value.length })
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            maxItemsInEachRow = columns,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            metrics.forEach { metric ->
                                val selected = historyFilter == metric.filter
                                StatMetricColumn(
                                    title = metric.title,
                                    value = metric.value,
                                    icon = metric.icon,
                                    color = metric.color,
                                    compact = layout == DashboardLayout.COMPACT,
                                    selected = selected,
                                    onClick = { historyFilter = if (selected) "ALL" else metric.filter },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                    if (stats.todayForwardUnknownCount > 0) {
                        androidx.compose.material3.TextButton(onClick = {
                            historyFilter = if (historyFilter == "UNKNOWN") "ALL" else "UNKNOWN"
                        }) {
                            Text("今日结果未知：${stats.todayForwardUnknownCount} 条")
                        }
                    }
                }
            }
        }

        val historyCard: @Composable LazyItemScope.() -> Unit = {
            val filteredRecords = if (historyFilter == "ALL") stats.recentHistoryRecords.take(20)
                else stats.todayForwardingRecords[historyFilter].orEmpty()
            val selectedTotal = when (historyFilter) {
                "SUCCESS" -> stats.todayForwardSuccessCount
                "PENDING" -> stats.todayForwardPendingCount
                "FAILED" -> stats.todayForwardFailedCount
                "UNKNOWN" -> stats.todayForwardUnknownCount
                else -> null
            }
            val filterLabel = when (historyFilter) {
                "SUCCESS" -> "今日成功"
                "PENDING" -> "今日队列"
                "FAILED" -> "今日失败"
                "UNKNOWN" -> "今日结果未知"
                else -> null
            }

            Surface(
                shape = RoundedCornerShape(20.dp),
                color = androidx.compose.material3.MaterialTheme.colorScheme.surface,
                shadowElevation = 2.dp,
                border = BorderStroke(1.dp, if (isDark) DarkOutline else Color(0xFFF0F3F7)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(15.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = "📜 最近记录",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (isDark) Color.White else TextPrimary
                            )
                            if (filterLabel != null) {
                                Surface(
                                    onClick = { historyFilter = "ALL" },
                                    shape = RoundedCornerShape(10.dp),
                                    color = BrandGreenSoft
                                ) {
                                    Text(
                                        text = "$filterLabel ✕",
                                        fontSize = 10.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = BrandGreen,
                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                                    )
                                }
                            }
                        }

                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (filteredRecords.isNotEmpty()) (if (isDark) Color(0xFF1E3A5F) else Color(0xFFE8F1FF)) else Color(0xFFF3F4F6)
                        ) {
                            Text(
                                text = when {
                                    selectedTotal == -1 -> "读取失败"
                                    filteredRecords.isEmpty() -> "暂无匹配"
                                    selectedTotal != null && selectedTotal > filteredRecords.size ->
                                        "显示 ${filteredRecords.size} / $selectedTotal 条"
                                    else -> "${filteredRecords.size} 条记录"
                                },
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (filteredRecords.isNotEmpty()) GatewayBlue else TextSecondary,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    if (filteredRecords.isEmpty()) {
                        Text(
                            text = if (selectedTotal == -1) {
                                "今日明细读取失败，请刷新。"
                            } else if (historyFilter == "ALL") {
                                "暂无近期转发流水（通道测试和实际转发的处理记录显示在这里；收到的短信请到信息页查看）"
                            } else {
                                "当前筛选条件下暂无记录，点击上方「$filterLabel ✕」恢复全部。"
                            },
                            fontSize = 12.sp,
                            color = if (isDark) Color(0xFF9CA3AF) else TextSecondary,
                            modifier = Modifier.padding(vertical = 4.dp)
                        )
                    } else {
                        filteredRecords.forEach { record ->
                            val statusColor = when (record.status) {
                                "success" -> GatewayGreen
                                "failed" -> GatewayRed
                                "unknown" -> GatewayOrange
                                "retry" -> GatewayOrange
                                "running" -> GatewayBlue
                                else -> if (isDark) Color(0xFF9CA3AF) else TextSecondary
                            }
                            val statusText = when (record.status) {
                                "success" -> "✅ 成功"
                                "failed" -> "❌ 失败"
                                "unknown" -> "❔ 结果未知"
                                "retry" -> "🔄 重试"
                                "running" -> "⚡ 发送中"
                                "skipped" -> "⏭️ 跳过"
                                else -> "⏳ 队列"
                            }
                            val canRetry = record.status in setOf("failed", "unknown") &&
                                record.channel != ForwardingChannels.CHANNEL_GROUP

                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = if (isDark) Color(0xFF22262B) else Color(0xFFF8FAFC),
                                border = BorderStroke(1.dp, if (isDark) Color(0xFF2D333B) else Color(0xFFEEF2F6)),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 2.5.dp)
                                    .clickable { selectedRecord = record }
                            ) {
                                Column(modifier = Modifier.padding(10.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Row(
                                            modifier = Modifier.weight(1f, fill = false),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Text(
                                                text = resolveChannelName(record.channel),
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 12.sp,
                                                color = if (isDark) Color.White else TextPrimary,
                                                maxLines = 1,
                                                softWrap = false,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            if (record.isTest) {
                                                Surface(
                                                    shape = RoundedCornerShape(6.dp),
                                                    color = if (isDark) Color(0xFF331F4A) else Color(0xFFF3E8FF)
                                                ) {
                                                    Text(
                                                        text = "测试",
                                                        fontSize = 9.5.sp,
                                                        fontWeight = FontWeight.Bold,
                                                        color = GatewayPurple,
                                                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                                                    )
                                                }
                                            }
                                        }

                                        Spacer(modifier = Modifier.width(8.dp))

                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Text(
                                                text = timeFormat.format(Date(record.updatedAt)),
                                                fontSize = 10.5.sp,
                                                fontFamily = FontFamily.Monospace,
                                                color = if (isDark) Color(0xFF9CA3AF) else TextSecondary,
                                                maxLines = 1,
                                                softWrap = false
                                            )
                                            Text(
                                                text = statusText,
                                                fontSize = 11.5.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = statusColor,
                                                maxLines = 1,
                                                softWrap = false
                                            )
                                            if (canRetry) {
                                                Surface(
                                                    onClick = { retryConfirmRecord = record },
                                                    shape = RoundedCornerShape(8.dp),
                                                    color = GatewayRed.copy(alpha = 0.14f),
                                                    border = BorderStroke(0.8.dp, GatewayRed.copy(alpha = 0.4f))
                                                ) {
                                                    Text(
                                                        text = "重试",
                                                        fontSize = 10.5.sp,
                                                        fontWeight = FontWeight.Bold,
                                                        color = GatewayRed,
                                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.5.dp)
                                                    )
                                                }
                                            }
                                        }
                                    }

                                    Spacer(modifier = Modifier.height(3.dp))

                                    Text(
                                        text = "${if (record.sender.isNotBlank()) "来自: ${record.sender} · " else ""}${record.body}",
                                        fontSize = 12.sp,
                                        color = if (isDark) Color(0xFFD1D5DB) else Color(0xFF374151),
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )

                                    if (record.detail.isNotBlank() && record.detail != "发送成功" && record.detail != "已加入发送队列") {
                                        Spacer(modifier = Modifier.height(2.dp))
                                        Text(
                                            text = "详情: ${record.detail}",
                                            fontSize = 10.5.sp,
                                            color = if (record.status == "failed") GatewayRed else (if (isDark) Color(0xFF9CA3AF) else TextSecondary),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        appearance.cardOrder.forEach { card ->
            val render = when (card) {
                DashboardCard.HEALTH -> healthCard
                DashboardCard.METRICS -> metricsCard
                DashboardCard.HISTORY -> historyCard
            }
            item(key = card.name, content = render)
        }

        item {
            Spacer(modifier = Modifier.height(16.dp))
        }
    }

    selectedRecord?.let { record ->
        ForwardingRecordDetailDialog(
            record = record,
            resolvedChannelName = resolveChannelName(record.channel),
            onRetryRequest = if (record.status in setOf("failed", "unknown") && record.channel != ForwardingChannels.CHANNEL_GROUP) {
                {
                    selectedRecord = null
                    retryConfirmRecord = record
                }
            } else null,
            onDismiss = { selectedRecord = null }
        )
    }

    retryConfirmRecord?.let { rec ->
        var unavailableReason by remember(rec.recordId) { mutableStateOf<String?>(null) }
        var checkingReason by remember(rec.recordId) { mutableStateOf(true) }
        androidx.compose.runtime.LaunchedEffect(rec.recordId) {
            unavailableReason = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { org.fossify.messages.forwarding.ForwardingRetry.unavailableReason(context, rec) }
                    .getOrElse { it.message ?: "无法核验重试状态" }
            }
            checkingReason = false
        }
        AlertDialog(
            modifier = Modifier.navigationBarsPadding(),
            onDismissRequest = { retryConfirmRecord = null },
            title = { Text("手动重试该条转发？", fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    when {
                        checkingReason -> "正在核验原任务与安全重试条件…"
                        unavailableReason != null -> "⚠️ 暂不支持安全重试：$unavailableReason"
                        rec.status == "unknown" -> "原任务结果未知（接收端可能已收到）。确认仅对该通道重新提交一次吗？"
                        else -> "将仅向【${resolveChannelName(rec.channel)}】单独重新提交该条消息，不会重跑整套规则或其他通道。"
                    },
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                Button(
                    enabled = !checkingReason && unavailableReason == null,
                    onClick = {
                        val targetId = rec.recordId
                        retryConfirmRecord = null
                        retryScope.launch {
                            val result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                runCatching {
                                    org.fossify.messages.forwarding.ForwardingRetry.enqueue(context.applicationContext, targetId)
                                }
                            }
                            if (result.isSuccess) {
                                Toast.makeText(context, "已提交单通道手动重试", Toast.LENGTH_SHORT).show()
                                onRefresh()
                            } else {
                                Toast.makeText(
                                    context,
                                    result.exceptionOrNull()?.message ?: "重试提交失败",
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = BrandGreen)
                ) {
                    Text("确认重试")
                }
            },
            dismissButton = {
                TextButton(onClick = { retryConfirmRecord = null }) { Text("取消") }
            }
        )
    }
}

@Composable
private fun StatusChipItem(
    icon: String,
    text: String,
    isOk: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit = {}
) {
    val isDark = org.fossify.messages.ui.compose.theme.LocalGatewayDark.current
    val bg = if (isOk) GatewayGreen.copy(alpha = if (isDark) 0.20f else 0.12f) else (if (isDark) Color(0xFF332014) else Color(0xFFFFF3E0))
    val textColor = if (isOk) GatewayGreen else GatewayOrange

    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        color = bg,
        modifier = modifier.heightIn(min = 48.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Text(text = icon, fontSize = 11.sp)
            Spacer(modifier = Modifier.width(2.dp))
            Text(
                text = text,
                fontSize = 10.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = textColor,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

private class DashboardMetric(
    val filter: String,
    val title: String,
    count: Int,
    val icon: String,
    val color: Color,
) {
    val value = if (count >= 0) count.toString() else "未知"
}

@Composable
private fun StatMetricColumn(
    title: String,
    value: String,
    icon: String,
    color: Color,
    compact: Boolean,
    selected: Boolean = false,
    onClick: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val isDark = org.fossify.messages.ui.compose.theme.LocalGatewayDark.current

    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        color = if (selected) color.copy(alpha = if (isDark) 0.16f else 0.10f) else Color.Transparent,
        border = if (selected) BorderStroke(1.dp, color.copy(alpha = 0.55f)) else null,
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = title,
                fontSize = 11.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                color = if (selected) color else if (isDark) Color(0xFF9CA3AF) else TextSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = value,
                fontSize = if (compact) 18.sp else 23.sp,
                fontWeight = FontWeight.Bold,
                color = color,
                maxLines = 1,
                softWrap = false
            )
            if (!compact) {
                Spacer(modifier = Modifier.height(4.dp))
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = color.copy(alpha = if (isDark) 0.2f else 0.12f),
                    modifier = Modifier.size(30.dp)
                ) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                        Text(text = icon, fontSize = 13.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun ForwardingRecordDetailDialog(
    record: org.fossify.messages.forwarding.ForwardingHistoryRecord,
    resolvedChannelName: String,
    onRetryRequest: (() -> Unit)? = null,
    onDismiss: () -> Unit
) {
    val isDark = org.fossify.messages.ui.compose.theme.LocalGatewayDark.current
    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current
    val fullDateFormat = remember { SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()) }

    val statusColor = when (record.status) {
        "success" -> GatewayGreen
        "failed" -> GatewayRed
                                "unknown" -> GatewayOrange
        "retry" -> GatewayOrange
        "running" -> GatewayBlue
        else -> if (isDark) Color(0xFF9CA3AF) else TextSecondary
    }

    val statusText = when (record.status) {
        "success" -> "✅ 发送成功"
        "failed" -> "❌ 发送失败"
        "unknown" -> "❔ 结果未知，未自动重试"
        "retry" -> "🔄 正在重试"
        "running" -> "⚡ 正在发送中"
        "skipped" -> "⏭️ 规则跳过"
        else -> "⏳ 队列等待中"
    }

    AlertDialog(
        modifier = Modifier.navigationBarsPadding(),
        onDismissRequest = onDismiss,
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "转发流水详情",
                    fontWeight = FontWeight.Bold,
                    fontSize = 17.sp,
                    color = if (isDark) Color.White else TextPrimary
                )
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = statusColor.copy(alpha = if (isDark) 0.25f else 0.15f)
                ) {
                    Text(
                        text = statusText,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = statusColor,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // 1. 通道信息
                DetailRowItem(label = "目标通道", value = resolvedChannelName)

                // 2. 原始时间
                DetailRowItem(
                    label = "时间",
                    value = fullDateFormat.format(Date(record.updatedAt))
                )

                // 3. 发信人
                if (record.sender.isNotBlank()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "发信人号码",
                                fontSize = 11.sp,
                                color = if (isDark) Color(0xFF9CA3AF) else TextSecondary
                            )
                            Text(
                                text = record.sender,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (isDark) Color.White else TextPrimary
                            )
                        }
                        TextButton(
                            onClick = {
                                clipboardManager.setText(AnnotatedString(record.sender))
                                Toast.makeText(context, "已复制发信人号码", Toast.LENGTH_SHORT).show()
                            }
                        ) {
                            Text("复制", fontSize = 12.sp, color = BrandGreen)
                        }
                    }
                }

                // 4. 详细回执状态/报错日志
                if (record.detail.isNotBlank()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (isDark) Color(0xFF1E2227) else Color(0xFFF1F5F9))
                            .padding(8.dp)
                    ) {
                        Text(
                            text = "通道回执 / 报错",
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (record.status == "failed") GatewayRed else (if (isDark) Color(0xFF9CA3AF) else TextSecondary)
                        )
                        Spacer(modifier = Modifier.height(3.dp))
                        Text(
                            text = record.detail,
                            fontSize = 11.5.sp,
                            color = if (record.status == "failed") GatewayRed else (if (isDark) Color(0xFFD1D5DB) else Color(0xFF334155))
                        )
                    }
                }

                // 5. 短信内容
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (isDark) Color(0xFF1E2227) else Color(0xFFF1F5F9))
                        .padding(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "短信完整正文",
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (isDark) Color(0xFF9CA3AF) else TextSecondary
                        )
                        TextButton(
                            onClick = {
                                clipboardManager.setText(AnnotatedString(record.body))
                                Toast.makeText(context, "已复制短信正文", Toast.LENGTH_SHORT).show()
                            }
                        ) {
                            Text("复制正文", fontSize = 11.5.sp, color = BrandGreen)
                        }
                    }
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = record.body.ifBlank { "(无正文)" },
                        fontSize = 12.5.sp,
                        color = if (isDark) Color.White else TextPrimary
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onDismiss,
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.buttonColors(containerColor = BrandGreen)
            ) {
                Text("关闭", color = MaterialTheme.colorScheme.onPrimary)
            }
        },
        dismissButton = if (onRetryRequest != null) {
            {
                OutlinedButton(
                    onClick = onRetryRequest,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, GatewayRed.copy(alpha = 0.5f))
                ) {
                    Text("手动重试", color = GatewayRed, fontWeight = FontWeight.Bold)
                }
            }
        } else null
    )
}

@Composable
private fun DetailRowItem(label: String, value: String) {
    val isDark = org.fossify.messages.ui.compose.theme.LocalGatewayDark.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            fontSize = 11.5.sp,
            color = if (isDark) Color(0xFF9CA3AF) else TextSecondary
        )
        Text(
            text = value,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.Medium,
            color = if (isDark) Color.White else TextPrimary
        )
    }
}
