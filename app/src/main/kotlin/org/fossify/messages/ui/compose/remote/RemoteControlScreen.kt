package org.fossify.messages.ui.compose.remote

import android.app.Activity
import android.Manifest
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import org.fossify.messages.R
import org.fossify.messages.forwarding.repository.ChannelRepository
import org.fossify.messages.messaging.SubscriptionResolver
import org.fossify.messages.permissions.PermissionCapability
import org.fossify.messages.permissions.XXPermissionGateway
import org.fossify.messages.remote.RemoteControlReceiptConfig
import org.fossify.messages.remote.repository.RemoteSourceConnectionState
import org.fossify.messages.remote.repository.RemoteSourceInstance
import org.fossify.messages.remote.repository.RemoteSourceRepository
import org.fossify.messages.remote.repository.RemoteSourceType
import org.fossify.messages.ui.compose.components.StatusBadge
import org.fossify.messages.ui.compose.theme.AppBackground
import org.fossify.messages.ui.compose.theme.BrandGreen
import org.fossify.messages.ui.compose.theme.DarkBackground
import org.fossify.messages.ui.compose.theme.DarkOutline
import org.fossify.messages.ui.compose.theme.DarkSurface
import org.fossify.messages.ui.compose.theme.GatewayBlue
import org.fossify.messages.ui.compose.theme.GatewayGreen
import org.fossify.messages.ui.compose.theme.GatewayOrange
import org.fossify.messages.ui.compose.theme.GatewayRed
import org.fossify.messages.ui.compose.theme.OutlineSoft
import org.fossify.messages.ui.compose.theme.SurfaceCard
import org.fossify.messages.ui.compose.theme.TextPrimary
import org.fossify.messages.ui.compose.theme.TextSecondary
import org.fossify.messages.ui.compose.navigation.GatewayDockContentPadding
import org.fossify.messages.ui.compose.navigation.LocalGatewayBottomPadding
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun RemoteControlScreen(
    onBack: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val isDark = org.fossify.messages.ui.compose.theme.LocalGatewayDark.current
    val remoteRepo = remember { RemoteSourceRepository.getInstance(context) }
    val channelRepo = remember { ChannelRepository.getInstance(context) }
    val sources by remoteRepo.sourcesFlow.collectAsState()
    val channelInstances by channelRepo.instancesFlow.collectAsState()
    // 白名单已启用但名单为空：运行时会被 AUTHORIZED_USERS_REQUIRED 拒绝，需要常驻提示。
    val missingAuthSources = sources.filter { it.whitelistEnabled && it.authorizedUsers.isEmpty() }
    val autoBackfilledIds by remoteRepo.autoBackfilledIds.collectAsState()

    var showAddDialog by remember { mutableStateOf(false) }
    var selectedNewSourceType by remember { mutableStateOf<RemoteSourceType?>(null) }
    var editingSource by remember { mutableStateOf<RemoteSourceInstance?>(null) }
    var sourcePendingDelete by remember { mutableStateOf<RemoteSourceInstance?>(null) }
    var showReceiptDialog by remember { mutableStateOf(false) }
    var showHttpApiDialog by remember { mutableStateOf(false) }
    var showKeepNumberDialog by remember { mutableStateOf(false) }

    val bgColor = androidx.compose.material3.MaterialTheme.colorScheme.background
    val cardColor = androidx.compose.material3.MaterialTheme.colorScheme.surface
    val outlineColor = if (isDark) DarkOutline else OutlineSoft

    Scaffold(
        containerColor = bgColor,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            if (onBack != null) Surface(
                color = cardColor,
                border = BorderStroke(1.dp, outlineColor)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (onBack != null) {
                        IconButton(onClick = onBack, modifier = Modifier.size(36.dp)) {
                            Icon(
                                painter = painterResource(id = R.drawable.ic_chevron_left),
                                contentDescription = "Back",
                                tint = if (isDark) Color.White else TextPrimary
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                    }
                    Text(
                        text = "远程发送",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = if (isDark) Color.White else TextPrimary
                    )
                }
            }
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            contentPadding = PaddingValues(top = 16.dp, bottom = LocalGatewayBottomPadding.current)
        ) {
            if (missingAuthSources.isNotEmpty()) {
                item(key = "whitelist_missing_banner") {
                    WhitelistMissingBanner(
                        count = missingAuthSources.size,
                        cardColor = cardColor,
                        isDark = isDark,
                        onFix = { editingSource = missingAuthSources.first() }
                    )
                }
            }

            item(key = "prerequisite_card") {
                PrerequisiteCard(
                    context = context,
                    isDark = isDark,
                    cardColor = cardColor,
                    outlineColor = outlineColor
                )
            }

            item(key = "remote_advanced_hub") {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = cardColor,
                    border = BorderStroke(1.dp, outlineColor)
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "💡 全渠道支持只读查询指令：发送 `/状态`、`/查短信 5 验证码`、`/查来电 5` 可随时远程查验备用机电量、信号、收件箱与最近来电。",
                            fontSize = 11.5.sp,
                            lineHeight = 16.sp,
                            color = TextSecondary
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            OutlinedButton(
                                onClick = { showHttpApiDialog = true },
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                            ) {
                                val apiOn = org.fossify.messages.remote.LocalHttpApiServer.isRunning()
                                Text(if (apiOn) "🌐 局域网 API (运行中)" else "🌐 局域网 HTTP API", fontSize = 12.sp)
                            }
                            OutlinedButton(
                                onClick = { showKeepNumberDialog = true },
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                            ) {
                                val keepCount = remember(showKeepNumberDialog) {
                                    org.fossify.messages.messaging.KeepNumberScheduler.getRules(context).count { it.enabled }
                                }
                                Text(if (keepCount > 0) "📅 自动保号 ($keepCount)" else "📅 周期自动保号", fontSize = 12.sp)
                            }
                        }
                    }
                }
            }

            // 3. 远程来源列表头部与添加来源
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "远程来源",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = if (isDark) Color.White else TextPrimary
                    )

                    Button(
                        onClick = { showAddDialog = true },
                        shape = RoundedCornerShape(20.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = BrandGreen),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
                    ) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_plus),
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("添加来源", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
                Text(
                    text = "${sources.size} 个来源 · ${sources.count { it.enabled }} 个已启用",
                    fontSize = 11.sp,
                    color = TextSecondary
                )
            }

            if (sources.isEmpty()) {
                item {
                    EmptySourcesPlaceholder(
                        cardColor = cardColor,
                        outlineColor = outlineColor,
                        isDark = isDark,
                        onAdd = { showAddDialog = true }
                    )
                }
            } else {
                items(sources, key = { it.id }) { source ->
                    RemoteSourceCard(
                        source = source,
                        cardColor = cardColor,
                        outlineColor = outlineColor,
                        isDark = isDark,
                        autoBackfilled = source.id in autoBackfilledIds,
                        onToggle = { enabled -> remoteRepo.toggleEnabled(source.id, enabled) },
                        onEdit = { editingSource = source },
                        onDelete = { sourcePendingDelete = source }
                    )
                }
            }
        }
    }

    sourcePendingDelete?.let { pending ->
        AlertDialog(
            modifier = Modifier.navigationBarsPadding(),
            onDismissRequest = { sourcePendingDelete = null },
            title = { Text("删除远程来源？", fontWeight = FontWeight.Bold) },
            text = { Text("确定要删除远程来源【${pending.name}】吗？删除后将立即断开连接并清除该来源的白名单配置。") },
            confirmButton = {
                Button(
                    onClick = {
                        remoteRepo.deleteSource(pending.id)
                        sourcePendingDelete = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = GatewayRed)
                ) {
                    Text("确认删除", color = Color.White)
                }
            },
            dismissButton = {
                TextButton(onClick = { sourcePendingDelete = null }) {
                    Text("取消")
                }
            }
        )
    }

    if (showAddDialog) {
        RemoteSourceTypePickerDialog(
            onDismiss = { showAddDialog = false },
            onSelect = { selectedType ->
                showAddDialog = false
                selectedNewSourceType = selectedType
            }
        )
    }

    if (selectedNewSourceType != null || editingSource != null) {
        RemoteSourceEditDialog(
            initialSource = editingSource,
            initialType = selectedNewSourceType ?: editingSource?.type ?: RemoteSourceType.DINGTALK,
            onDismiss = {
                selectedNewSourceType = null
                editingSource = null
            },
            onSave = { saved ->
                remoteRepo.saveSource(saved)
                selectedNewSourceType = null
                editingSource = null
            },
            onOpenReceiptSettings = { showReceiptDialog = true }
        )
    }

    if (showReceiptDialog) {
        ReceiptSettingsDialog(
            context = context,
            channelInstances = channelInstances,
            onDismiss = { showReceiptDialog = false }
        )
    }

    if (showHttpApiDialog) {
        LocalHttpApiSettingsDialog(
            context = context,
            onDismiss = { showHttpApiDialog = false }
        )
    }

    if (showKeepNumberDialog) {
        KeepNumberScheduleDialog(
            context = context,
            onDismiss = { showKeepNumberDialog = false }
        )
    }
}

@Composable
private fun PrerequisiteCard(
    context: android.content.Context,
    isDark: Boolean,
    cardColor: Color,
    outlineColor: Color
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    var hasSendSms by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, android.Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED
        )
    }
    var hasReceiveSms by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECEIVE_SMS) == PackageManager.PERMISSION_GRANTED
        )
    }
    var hasPhoneState by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, android.Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED
        )
    }

    val updatePermissions = {
        hasSendSms = ContextCompat.checkSelfPermission(context, android.Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED
        hasReceiveSms = ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECEIVE_SMS) == PackageManager.PERMISSION_GRANTED
        hasPhoneState = ContextCompat.checkSelfPermission(context, android.Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                updatePermissions()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        updatePermissions()
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    val isAllGranted = hasSendSms && hasReceiveSms && hasPhoneState
    val hasCoreSend = hasSendSms

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = cardColor,
        border = BorderStroke(1.dp, outlineColor)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("🛡️", fontSize = 18.sp)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        "系统发信环境检查",
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp,
                        color = if (isDark) Color.White else TextPrimary
                    )
                }
                StatusBadge(
                    text = when {
                        isAllGranted -> "全权就绪"
                        hasCoreSend -> "发信可用·部分受限"
                        else -> "缺少核心发信权限"
                    },
                    color = when {
                        isAllGranted -> GatewayGreen
                        hasCoreSend -> GatewayOrange
                        else -> GatewayRed
                    }
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            Text(
                text = if (hasCoreSend) {
                    "系统已具备基础发信能力。收到经过校验的合法远程指令后，将直接调起底层短信发送通道。"
                } else {
                    "核心发送权限 (SEND_SMS) 缺失，任何远程指令到达时均无法分发短信，请立即开启授权。"
                },
                fontSize = 12.sp,
                color = TextSecondary,
                lineHeight = 18.sp
            )

            Spacer(modifier = Modifier.height(12.dp))

            // 权限子状态指示器
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                PermissionMiniChip(
                    name = "发送短信",
                    isGranted = hasSendSms,
                    isRequired = true,
                    isDark = isDark,
                    modifier = Modifier.weight(1f)
                )
                PermissionMiniChip(
                    name = "短信接收",
                    isGranted = hasReceiveSms,
                    isRequired = false,
                    isDark = isDark,
                    modifier = Modifier.weight(1f)
                )
                PermissionMiniChip(
                    name = "卡槽识别",
                    isGranted = hasPhoneState,
                    isRequired = false,
                    isDark = isDark,
                    modifier = Modifier.weight(1f)
                )
            }

            if (!isAllGranted && context is Activity) {
                Spacer(modifier = Modifier.height(14.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    Button(
                        onClick = {
                            XXPermissionGateway.openAppPermissionSettings(context)
                        },
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (!hasCoreSend) GatewayRed else GatewayOrange
                        ),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = if (!hasCoreSend) "前往授予发送短信权限" else "完善相关权限设置",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PermissionMiniChip(
    name: String,
    isGranted: Boolean,
    isRequired: Boolean,
    isDark: Boolean,
    modifier: Modifier = Modifier
) {
    val chipBg = if (isGranted) {
        GatewayGreen.copy(alpha = 0.12f)
    } else if (isRequired) {
        GatewayRed.copy(alpha = 0.12f)
    } else {
        GatewayOrange.copy(alpha = 0.12f)
    }
    val chipBorder = if (isGranted) {
        GatewayGreen.copy(alpha = 0.35f)
    } else if (isRequired) {
        GatewayRed.copy(alpha = 0.35f)
    } else {
        GatewayOrange.copy(alpha = 0.35f)
    }
    val textColor = if (isGranted) {
        GatewayGreen
    } else if (isRequired) {
        GatewayRed
    } else {
        GatewayOrange
    }

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(8.dp),
        color = chipBg,
        border = BorderStroke(1.dp, chipBorder)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Text(
                text = if (isGranted) "✓" else "✕",
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                color = textColor
            )
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = name,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                color = if (isDark) Color.White else TextPrimary
            )
        }
    }
}

/**
 * 常驻安全横幅：升级后有来源处于「白名单已启用但未配置授权用户」状态，
 * 这类来源在运行时会拒绝所有远程发短信指令，必须引导用户补充名单。
 */
@Composable
private fun WhitelistMissingBanner(
    count: Int,
    cardColor: Color,
    isDark: Boolean,
    onFix: () -> Unit
) {
    Surface(
        color = cardColor,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, GatewayRed)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onFix)
                .padding(horizontal = 14.dp, vertical = 12.dp)
        ) {
            Text(
                text = "⚠ 需要补充授权用户",
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                color = GatewayRed
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "已为 $count 个远程来源启用白名单，请补充授权用户，否则远程发短信将失效。",
                fontSize = 12.sp,
                color = if (isDark) Color.White else TextPrimary
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = "点击前往配置 →",
                fontSize = 11.sp,
                color = GatewayOrange
            )
        }
    }
    Spacer(modifier = Modifier.height(4.dp))
}

@Composable
private fun EmptySourcesPlaceholder(
    cardColor: Color,
    outlineColor: Color,
    isDark: Boolean,
    onAdd: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 20.dp),
        shape = RoundedCornerShape(16.dp),
        color = cardColor,
        border = BorderStroke(1.dp, outlineColor)
    ) {
        Column(
            modifier = Modifier.padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                "暂无远程来源",
                fontWeight = FontWeight.Bold,
                fontSize = 16.sp,
                color = if (isDark) Color.White else TextPrimary
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                "添加钉钉、飞书等来源后，即可远程触发本机发送短信。",
                fontSize = 12.sp,
                color = TextSecondary,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                lineHeight = 18.sp
            )
            Spacer(modifier = Modifier.height(10.dp))
            Button(
                onClick = onAdd,
                shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.buttonColors(containerColor = BrandGreen)
            ) {
                Text("添加来源", fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun RemoteSourceTypePickerDialog(
    onDismiss: () -> Unit,
    onSelect: (RemoteSourceType) -> Unit
) {
    val isDark = org.fossify.messages.ui.compose.theme.LocalGatewayDark.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column {
                Text("选择来源", fontWeight = FontWeight.Bold)
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    "仅会创建您选中的来源，其他渠道不会生成或启动。",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary
                )
            }
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                RemoteSourceTypeSection(
                    title = "国内推荐",
                    subtitle = "无需公网回调地址",
                    types = listOf(RemoteSourceType.DINGTALK, RemoteSourceType.FEISHU, RemoteSourceType.WECOM),
                    isDark = isDark,
                    onSelect = onSelect
                )
                RemoteSourceTypeSection(
                    title = "专业接入",
                    subtitle = "适合已有自建服务或智能家居总线的用户",
                    types = listOf(RemoteSourceType.WEBSOCKET, RemoteSourceType.MQTT),
                    isDark = isDark,
                    onSelect = onSelect
                )
                RemoteSourceTypeSection(
                    title = "备用方式",
                    subtitle = "用于兼容或断网应急",
                    types = listOf(RemoteSourceType.EMAIL, RemoteSourceType.SMS),
                    isDark = isDark,
                    onSelect = onSelect
                )
                RemoteSourceTypeSection(
                    title = "其他",
                    subtitle = "可能受所在网络环境影响",
                    types = listOf(RemoteSourceType.TELEGRAM),
                    isDark = isDark,
                    onSelect = onSelect
                )
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}

@Composable
private fun RemoteSourceTypeSection(
    title: String,
    subtitle: String,
    types: List<RemoteSourceType>,
    isDark: Boolean,
    onSelect: (RemoteSourceType) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, fontWeight = FontWeight.Bold, fontSize = 13.sp)
        Text(subtitle, fontSize = 11.sp, color = TextSecondary)
        types.forEach { type ->
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onSelect(type) },
                shape = RoundedCornerShape(12.dp),
                color = if (isDark) Color(0xFF252D3A) else Color(0xFFF7F8FA),
                border = BorderStroke(1.dp, if (isDark) DarkOutline else OutlineSoft)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(type.emoji, fontSize = 22.sp)
                    Spacer(modifier = Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(type.label, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                            if (type == RemoteSourceType.DINGTALK || type == RemoteSourceType.FEISHU || type == RemoteSourceType.WECOM) {
                                Spacer(modifier = Modifier.width(6.dp))
                                StatusBadge(text = "Beta", color = GatewayOrange)
                            }
                        }
                        Text(
                            text = when (type) {
                                RemoteSourceType.DINGTALK -> "钉钉企业内部应用 Stream 长连接"
                                RemoteSourceType.FEISHU -> "飞书企业自建应用 WebSocket 长连接"
                                RemoteSourceType.WECOM -> "企业微信智能机器人 WebSocket 长连接"
                                RemoteSourceType.WEBSOCKET -> "连接您的自建 WebSocket 服务端"
                                RemoteSourceType.MQTT -> "订阅 MQTT 3.1.1 主题接收指令并回执 (HomeAssistant/EMQX)"
                                RemoteSourceType.EMAIL -> "通过 IMAP 轮询接收指令"
                                RemoteSourceType.SMS -> "从白名单号码接收应急短信指令"
                                RemoteSourceType.TELEGRAM -> "Telegram Bot 长轮询"
                                else -> type.label
                            },
                            fontSize = 11.sp,
                            color = TextSecondary
                        )
                    }
                    Text("›", fontSize = 22.sp, color = TextSecondary)
                }
            }
        }
    }
}

@Composable
private fun RemoteSourceCard(
    source: RemoteSourceInstance,
    cardColor: Color,
    outlineColor: Color,
    isDark: Boolean,
    autoBackfilled: Boolean = false,
    onToggle: (Boolean) -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = cardColor,
        border = BorderStroke(1.dp, outlineColor)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                    Text(source.type.emoji, fontSize = 22.sp)
                    Spacer(modifier = Modifier.width(10.dp))
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = source.name,
                                fontWeight = FontWeight.Bold,
                                fontSize = 15.sp,
                                color = if (isDark) Color.White else TextPrimary
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            ConnectionBadge(state = source.connectionState)
                        }
                        Text(
                            text = source.type.label,
                            fontSize = 11.sp,
                            color = TextSecondary
                        )
                    }
                }

                Switch(
                    checked = source.enabled,
                    onCheckedChange = onToggle,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color.White,
                        checkedTrackColor = BrandGreen
                    )
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            val simLabel = when (source.defaultSimMode) {
                SubscriptionResolver.MODE_SIM1 -> "指定 SIM1"
                SubscriptionResolver.MODE_SIM2 -> "指定 SIM2"
                SubscriptionResolver.MODE_DEFAULT -> "系统默认卡"
                else -> "跟随接收卡"
            }
            val prefixLabel = if (source.customCommandPrefix.isNotBlank()) {
                "前缀: ${source.customCommandPrefix}"
            } else {
                "默认前缀 (/发信)"
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SmallTag(text = simLabel, isDark = isDark)
                SmallTag(text = prefixLabel, isDark = isDark)
                if (source.whitelistEnabled && source.authorizedUsers.isEmpty()) {
                    WarningTag(text = "缺授权用户·远程发短信已停用", color = GatewayRed)
                } else if (!source.whitelistEnabled) {
                    SmallTag(text = "白名单关闭", isDark = isDark)
                } else {
                    SmallTag(text = "白名单: ${source.authorizedUsers.size}人", isDark = isDark)
                }
            }

            // 名单是升级时由历史发信记录自动生成的，用户没亲手填过，必须提示核对。
            // 仅提示，不阻断编辑与删除。
            if (autoBackfilled) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "授权名单由历史发信记录自动生成，请核对",
                    fontSize = 11.sp,
                    color = GatewayOrange
                )
            }

            if (source.lastMessageAt > 0L) {
                Spacer(modifier = Modifier.height(6.dp))
                val timeStr = SimpleDateFormat(
                    "MM-dd HH:mm:ss",
                    LocalConfiguration.current.locales[0]
                ).format(Date(source.lastMessageAt))
                Text(
                    text = "最后收到指令: $timeStr",
                    fontSize = 11.sp,
                    color = TextSecondary
                )
            }
            if (source.type == RemoteSourceType.FEISHU && source.lastConnectedAt > 0L) {
                Spacer(modifier = Modifier.height(6.dp))
                val connectedAt = SimpleDateFormat("MM-dd HH:mm:ss", LocalConfiguration.current.locales[0])
                    .format(Date(source.lastConnectedAt))
                Text(
                    text = "最近连接成功: $connectedAt",
                    fontSize = 11.sp,
                    color = TextSecondary
                )
            }
            if (source.type == RemoteSourceType.FEISHU &&
                source.connectionState == RemoteSourceConnectionState.ERROR && source.lastErrorMessage.isNotBlank()
            ) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = source.lastErrorMessage.take(120),
                    fontSize = 11.sp,
                    color = GatewayOrange
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(onClick = onDelete) {
                    Text("删除", color = GatewayRed, fontSize = 12.sp)
                }
                Spacer(modifier = Modifier.width(6.dp))
                Button(
                    onClick = onEdit,
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (isDark) Color(0xFF2C3E50) else Color(0xFFEAECEF)
                    ),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
                ) {
                    Text(
                        "编辑配置",
                        color = if (isDark) Color.White else TextPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
    }
}

@Composable
private fun ConnectionBadge(state: RemoteSourceConnectionState) {
    val color = when (state) {
        RemoteSourceConnectionState.READY,
        RemoteSourceConnectionState.AUTHENTICATED -> GatewayGreen
        RemoteSourceConnectionState.CONNECTING -> GatewayBlue
        RemoteSourceConnectionState.DISABLED,
        RemoteSourceConnectionState.CONFIG_REQUIRED -> TextSecondary
        RemoteSourceConnectionState.DEGRADED -> GatewayOrange
        RemoteSourceConnectionState.ERROR -> GatewayRed
    }
    StatusBadge(text = state.label, color = color)
}

@Composable
private fun SmallTag(text: String, isDark: Boolean) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = if (isDark) Color(0xFF252D3A) else Color(0xFFF1F3F5),
        border = BorderStroke(0.5.dp, if (isDark) DarkOutline else OutlineSoft)
    ) {
        Text(
            text = text,
            fontSize = 10.sp,
            color = TextSecondary,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
        )
    }
}

/** 安全告警标签：白名单缺失或显式关闭时使用警告色，提示该来源存在被滥发风险。 */
@Composable
private fun WarningTag(text: String, color: Color) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = color.copy(alpha = 0.12f),
        border = BorderStroke(0.5.dp, color)
    ) {
        Text(
            text = text,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            color = color,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
        )
    }
}

@Composable
private fun RemoteConnectionGuide(title: String, steps: String) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(8.dp),
        color = GatewayBlue.copy(alpha = 0.08f),
        border = BorderStroke(1.dp, GatewayBlue.copy(alpha = 0.2f))
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            Text(title, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = GatewayBlue)
            Spacer(modifier = Modifier.height(4.dp))
            Text(steps, fontSize = 11.sp, lineHeight = 16.sp, color = TextSecondary)
        }
    }
}

@Composable
private fun RemoteSourceEditDialog(
    initialSource: RemoteSourceInstance?,
    initialType: RemoteSourceType,
    onDismiss: () -> Unit,
    onSave: (RemoteSourceInstance) -> Unit,
    onOpenReceiptSettings: () -> Unit
) {
    val context = LocalContext.current
    var type by remember(initialSource?.id, initialType) {
        mutableStateOf(initialSource?.type ?: initialType)
    }
    var name by remember { mutableStateOf(initialSource?.name ?: type.label) }
    var prefix by remember { mutableStateOf(initialSource?.customCommandPrefix ?: "") }
    var simMode by remember { mutableStateOf(initialSource?.defaultSimMode ?: SubscriptionResolver.MODE_FOLLOW_RECEIVE) }

    var whitelistEnabled by remember { mutableStateOf(initialSource?.whitelistEnabled ?: false) }
    var authUsersText by remember { mutableStateOf(initialSource?.authorizedUsers?.joinToString("\n") ?: "") }
    var authGroupsText by remember { mutableStateOf(initialSource?.authorizedGroups?.joinToString("\n") ?: "") }
    var requireMention by remember { mutableStateOf(initialSource?.requireMention ?: true) }

    var quietHoursEnabled by remember { mutableStateOf(initialSource?.quietHoursEnabled ?: false) }
    var quietStartText by remember { mutableStateOf(initialSource?.quietHoursStart?.toString() ?: "23") }
    var quietEndText by remember { mutableStateOf(initialSource?.quietHoursEnd?.toString() ?: "7") }

    var hourlyLimitText by remember { mutableStateOf(initialSource?.hourlyLimit?.toString() ?: "10") }
    var dailyLimitText by remember { mutableStateOf(initialSource?.dailyLimit?.toString() ?: "50") }

    var param1 by remember {
        mutableStateOf(
            when (initialSource?.type) {
                RemoteSourceType.WEBSOCKET -> initialSource.optString("url")
                    .ifBlank { initialSource.optString("wsUrl") }
                RemoteSourceType.EMAIL -> initialSource.optString("host")
                RemoteSourceType.TELEGRAM -> initialSource.optString("botToken")
                    .ifBlank { initialSource.optString("token") }
                RemoteSourceType.DINGTALK -> initialSource.optString("clientId")
                RemoteSourceType.FEISHU -> initialSource.optString("appId")
                RemoteSourceType.WECOM -> initialSource.optString("botId")
                    .ifBlank { initialSource.optString("corpId") }
                RemoteSourceType.MQTT -> initialSource.optString("brokerUrl")
                else -> if (initialType == RemoteSourceType.MQTT) "tcp://192.168.1.10:1883" else ""
            }
        )
    }
    var param2 by remember {
        mutableStateOf(
            when (initialSource?.type) {
                RemoteSourceType.WEBSOCKET -> initialSource.optString("token")
                RemoteSourceType.EMAIL -> initialSource.optString("user")
                RemoteSourceType.DINGTALK -> initialSource.optString("clientSecret")
                RemoteSourceType.FEISHU -> initialSource.optString("appSecret")
                RemoteSourceType.WECOM -> initialSource.optString("secret")
                RemoteSourceType.MQTT -> initialSource.optString("commandTopic")
                else -> if (initialType == RemoteSourceType.MQTT) "sms/command" else ""
            }
        )
    }
    var param3 by remember {
        mutableStateOf(
            when (initialSource?.type) {
                RemoteSourceType.EMAIL -> initialSource.optString("pass")
                RemoteSourceType.TELEGRAM -> initialSource.optString("chatId")
                RemoteSourceType.WECOM -> initialSource.optString("chatId")
                    .ifBlank { initialSource.optString("agentId") }
                RemoteSourceType.MQTT -> initialSource.optString("replyTopic")
                else -> if (initialType == RemoteSourceType.MQTT) "sms/reply" else ""
            }
        )
    }
    var mqttUsername by remember { mutableStateOf(initialSource?.optString("username").orEmpty()) }
    var mqttPassword by remember { mutableStateOf(initialSource?.optString("password").orEmpty()) }
    var emailPortText by remember { mutableStateOf(initialSource?.optInt("port", 993)?.toString() ?: "993") }
    var emailSsl by remember {
        mutableStateOf(
            initialSource?.let { src ->
                val raw = runCatching { JSONObject(src.configJson) }.getOrNull()
                when {
                    raw?.has("ssl") == true -> raw.optBoolean("ssl", true)
                    raw?.has("security") == true -> raw.optInt("security", 0) != org.fossify.messages.forwarding.MultiForwardConfig.EMAIL_SECURITY_STARTTLS
                    else -> true
                }
            } ?: true
        )
    }
    var telegramCustomHost by remember {
        mutableStateOf(
            initialSource?.optString("customHost").orEmpty()
                .ifBlank { org.fossify.messages.forwarding.MultiForwardConfig(context).telegramRemoteCustomHost() }
        )
    }
    var showSecrets by remember { mutableStateOf(false) }
    val secretVisual = if (showSecrets) VisualTransformation.None else PasswordVisualTransformation()
    val hasValidCredentialsInput = when (type) {
        RemoteSourceType.SMS -> true
        RemoteSourceType.TELEGRAM -> param1.isNotBlank()
        RemoteSourceType.DINGTALK, RemoteSourceType.FEISHU, RemoteSourceType.WECOM -> param1.isNotBlank() && param2.isNotBlank()
        RemoteSourceType.EMAIL -> param1.isNotBlank() && param2.isNotBlank() && param3.isNotBlank()
        RemoteSourceType.WEBSOCKET -> param1.isNotBlank()
        RemoteSourceType.MQTT -> param1.isNotBlank() && param2.isNotBlank()
    }

    val scrollState = rememberScrollState()

    AlertDialog(
        modifier = Modifier.navigationBarsPadding(),
        onDismissRequest = onDismiss,
        title = {
            Text(if (initialSource != null) "编辑远程来源" else "添加远程来源", fontWeight = FontWeight.Bold)
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(scrollState),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // 类型在上一步选择；实例创建后不允许变更类型，避免凭据与运行句柄错配。
                Text("来源类型", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = TextSecondary)
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                    color = BrandGreen.copy(alpha = 0.08f),
                    border = BorderStroke(1.dp, BrandGreen.copy(alpha = 0.25f))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(type.emoji, fontSize = 20.sp)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(type.label, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                        if (type == RemoteSourceType.DINGTALK || type == RemoteSourceType.FEISHU || type == RemoteSourceType.WECOM) {
                            Spacer(modifier = Modifier.width(6.dp))
                            StatusBadge(text = "Beta", color = GatewayOrange)
                        }
                    }
                }

                if (type == RemoteSourceType.DINGTALK || type == RemoteSourceType.FEISHU || type == RemoteSourceType.WECOM) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(8.dp),
                        color = GatewayOrange.copy(alpha = 0.08f),
                        border = BorderStroke(1.dp, GatewayOrange.copy(alpha = 0.25f))
                    ) {
                        Text(
                            text = when (type) {
                                RemoteSourceType.DINGTALK -> "Beta：通过钉钉官方 Stream 长连接直接接收指令，无需公网回调地址。需要企业内部应用并启用机器人 Stream 模式。"
                                RemoteSourceType.FEISHU -> "Beta：通过飞书官方 WebSocket 长连接接收指令，无需公网回调地址。需要企业自建应用、机器人能力和消息事件权限。"
                                RemoteSourceType.WECOM -> "Beta：通过企业微信官方智能机器人 WebSocket 长连接直接接收指令，无需公网回调地址。配置 Bot ID 与 Secret 即可建连。"
                                else -> ""
                            },
                            modifier = Modifier.padding(10.dp),
                            fontSize = 11.sp,
                            lineHeight = 16.sp,
                            color = TextSecondary
                        )
                    }
                }

                // 2. 来源名称与指令前缀
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("来源名称") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = prefix,
                    onValueChange = { prefix = it },
                    label = { Text("自定义指令前缀 (留空默认 /发信)") },
                    placeholder = { Text("例如：/sms 或 #发信") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                // 3. 发信卡槽选择
                Text("发信 SIM 卡槽", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = TextSecondary)
                val simOptions = listOf(
                    SubscriptionResolver.MODE_FOLLOW_RECEIVE to "跟随接收卡",
                    SubscriptionResolver.MODE_SIM1 to "SIM 1",
                    SubscriptionResolver.MODE_SIM2 to "SIM 2",
                    SubscriptionResolver.MODE_DEFAULT to "系统默认卡"
                )
                LazyRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(simOptions) { (mode, label) ->
                        FilterChip(
                            selected = simMode == mode,
                            onClick = { simMode = mode },
                            label = { Text(label, fontSize = 12.sp) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = GatewayBlue.copy(alpha = 0.15f),
                                selectedLabelColor = GatewayBlue
                            )
                        )
                    }
                }

                // 4. 各平台专有凭证与连接配置
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("连接与鉴权凭据", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = TextSecondary)
                    if (type != RemoteSourceType.SMS) {
                        TextButton(
                            onClick = { showSecrets = !showSecrets },
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                            modifier = Modifier.height(26.dp)
                        ) {
                            Text(if (showSecrets) "隐藏密钥" else "显示密钥", fontSize = 11.sp)
                        }
                    }
                }
                when (type) {
                    RemoteSourceType.SMS -> {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(8.dp),
                            color = GatewayBlue.copy(alpha = 0.08f),
                            border = BorderStroke(1.dp, GatewayBlue.copy(alpha = 0.2f))
                        ) {
                            Text(
                                text = "短信指令将持续监听本机收到的短信。当内容以指定前缀开头且发送者处于白名单时，自动触发短信外发任务。",
                                fontSize = 11.sp,
                                color = TextSecondary,
                                modifier = Modifier.padding(10.dp),
                                lineHeight = 16.sp
                            )
                        }
                    }
                    RemoteSourceType.TELEGRAM -> {
                        OutlinedTextField(
                            value = param1,
                            onValueChange = { param1 = it },
                            label = { Text("Telegram Bot Token") },
                            placeholder = { Text("例如 123456789:ABCdefGhI...") },
                            visualTransformation = secretVisual,
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = param3,
                            onValueChange = { param3 = it },
                            label = { Text("默认 ChatID (选填，原路回复时自动填充)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = telegramCustomHost,
                            onValueChange = { telegramCustomHost = it },
                            label = { Text("自定义反代 API 地址 (选填，国内免代理)") },
                            placeholder = { Text("留空默认 https://api.telegram.org") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    RemoteSourceType.DINGTALK -> {
                        RemoteConnectionGuide(
                            title = "钉钉 Stream 远程发信配置",
                            steps = "1. 登录 open.dingtalk.com，创建企业内部应用，在应用凭证中取得 Client ID 与 Client Secret。\n" +
                                "2. 为该应用添加机器人能力，在机器人消息接收设置中选择 Stream 模式；发布/启用应用，并把机器人添加到目标群。无需填写公网回调地址。\n" +
                                "3. 将凭证填入下方，保存并启用来源，确认连接状态就绪。在私聊发送 /发信 10086 查询；群聊请 @机器人 再发送指令。\n" +
                                "4. 获取白名单 ID：在目标群 @机器人 发送“申请用户白名单”或“申请群白名单”；有私聊入口的平台也可私聊申请用户 ID。机器人会回复用户 ID 和当前群会话 ID；这不会自动授权，也不会发送短信。将回复的 ID 填入对应白名单，每行一个。用户优先用 senderStaffId，缺失时用 senderId；群组用 conversationId。群自定义机器人 Webhook 不能代替此应用凭证。"
                        )
                        OutlinedTextField(
                            value = param1,
                            onValueChange = { param1 = it },
                            label = { Text("Client ID (AppKey)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = param2,
                            onValueChange = { param2 = it },
                            label = { Text("Client Secret (AppSecret)") },
                            visualTransformation = secretVisual,
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    RemoteSourceType.FEISHU -> {
                        RemoteConnectionGuide(
                            title = "飞书长连接远程发信配置",
                            steps = "1. 登录 open.feishu.cn 创建企业自建应用，启用机器人能力，在应用凭证中取得 App ID 和 App Secret；申请接收消息及机器人回复所需权限，并按平台要求发布可用版本。\n" +
                                "2. 进入「开发配置 → 事件与回调 → 事件配置」，选择「使用长连接接收事件」，订阅「接收消息」事件 im.message.receive_v1。这里配置的是事件订阅，不是 Webhook 回调地址。\n" +
                                "3. 填入下方凭证，保存并启用来源，保持手机联网，待连接就绪后在飞书后台完成长连接验证。在单聊发送 /发信 10086 查询；群聊请 @机器人。\n" +
                                "4. 在目标群 @机器人 发送“申请用户白名单”或“申请群白名单”；有私聊入口的平台也可私聊申请用户 ID，复制回复的用户 ID 和 chat_id 到对应白名单。申请不会自动授权或发送短信；用户优先使用 open_id。事件未送达时检查飞书后台日志、权限和可见范围。"
                        )
                        OutlinedTextField(
                            value = param1,
                            onValueChange = { param1 = it },
                            label = { Text("App ID (飞书机器人凭据)") },
                            placeholder = { Text("cli_a1b2c3d4...") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = param2,
                            onValueChange = { param2 = it },
                            label = { Text("App Secret") },
                            visualTransformation = secretVisual,
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    RemoteSourceType.WECOM -> {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(8.dp),
                            color = GatewayBlue.copy(alpha = 0.08f),
                            border = BorderStroke(1.dp, GatewayBlue.copy(alpha = 0.2f))
                        ) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                Text(
                                    text = "📌 企业微信智能机器人官方长连接配置指南",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = GatewayBlue
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = "【电脑端后台创建】\n" +
                                           "1. 登录企业微信后台 (work.weixin.qq.com)，进入「安全与管理 → 管理工具 → 智能专区 → 智能机器人」；\n" +
                                           "2. 点击「创建机器人」，选择【API模式】；\n" +
                                           "3. 连接方式必须勾选【使用长连接】（免公网IP/免域名），点击查看/获取 Bot ID 与 Secret 密钥；\n\n" +
                                           "【手机企微App直接创建】\n" +
                                           "打开企业微信手机端 →「通讯录」→「智能机器人」→「创建智能机器人」→ 选择【API模式】并勾选【使用长连接】；\n\n" +
                                   "【使用说明】\n" +
                                           "将 Bot ID 与 Secret 填入下方保存并启用来源，确认连接就绪；把机器人拉入群聊或单聊，群聊 @机器人 发送 /发信 10086 查询。在目标群 @机器人 发送“申请用户白名单”或“申请群白名单”；有私聊入口的平台也可私聊申请用户 ID；复制回复的 from.userid 和 chatid 到对应白名单。申请不会自动授权或发送短信。单向群机器人 Webhook 凭证不能用于此处。",
                                    fontSize = 11.sp,
                                    color = TextSecondary,
                                    lineHeight = 16.sp
                                )
                            }
                        }
                        OutlinedTextField(
                            value = param1,
                            onValueChange = { param1 = it },
                            label = { Text("Bot ID (企业微信智能机器人 ID)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = param2,
                            onValueChange = { param2 = it },
                            label = { Text("Secret (机器人密钥)") },
                            visualTransformation = secretVisual,
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = param3,
                            onValueChange = { param3 = it },
                            label = { Text("默认推送 Chat ID (选填)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    RemoteSourceType.EMAIL -> {
                        Surface(
                            color = GatewayBlue.copy(alpha = 0.08f),
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("163 邮箱配置", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = GatewayBlue)
                                Text(
                                    "先在网易邮箱网页端开启 IMAP/SMTP 服务并生成客户端授权码。这里填写完整邮箱账号和授权码，不是网页登录密码。推荐 imap.163.com、993、SSL/TLS。远程指令写在新邮件主题中，例如：/发信 10086 测试。发件邮箱必须与下方用户白名单完全一致。",
                                    fontSize = 11.sp,
                                    lineHeight = 16.sp,
                                    color = TextSecondary
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    FilterChip(
                                        selected = param1.equals("imap.163.com", ignoreCase = true),
                                        onClick = {
                                            param1 = "imap.163.com"
                                            emailPortText = "993"
                                            emailSsl = true
                                        },
                                        label = { Text("163 预设") }
                                    )
                                    FilterChip(
                                        selected = param1.equals("imap.qq.com", ignoreCase = true),
                                        onClick = {
                                            param1 = "imap.qq.com"
                                            emailPortText = "993"
                                            emailSsl = true
                                        },
                                        label = { Text("QQ 邮箱预设") }
                                    )
                                }
                            }
                        }
                        OutlinedTextField(
                            value = param1,
                            onValueChange = { param1 = it },
                            label = { Text("IMAP 邮件服务器主机") },
                            placeholder = { Text("例如 imap.qq.com / imap.163.com") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = param2,
                            onValueChange = { param2 = it },
                            label = { Text("邮箱账号") },
                            placeholder = { Text("例如 example@qq.com") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = param3,
                            onValueChange = { param3 = it },
                            label = { Text("邮箱授权码 / 密码") },
                            visualTransformation = secretVisual,
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedTextField(
                                value = emailPortText,
                                onValueChange = { emailPortText = it },
                                label = { Text("IMAP 端口") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("SSL/TLS（关闭则 STARTTLS）", fontSize = 12.sp)
                                Spacer(modifier = Modifier.width(6.dp))
                                Switch(checked = emailSsl, onCheckedChange = { emailSsl = it })
                            }
                        }
                    }
                    RemoteSourceType.WEBSOCKET -> {
                        OutlinedTextField(
                            value = param1,
                            onValueChange = { param1 = it },
                            label = { Text("WebSocket URL") },
                            placeholder = { Text("ws:// 或 wss://") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = param2,
                            onValueChange = { param2 = it },
                            label = { Text("鉴权 Token / API Key (选填)") },
                            visualTransformation = secretVisual,
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    RemoteSourceType.MQTT -> {
                        RemoteConnectionGuide(
                            title = "MQTT 双向指令订阅配置",
                            steps = "1. 填写 MQTT 3.1.1 Broker 地址（局域网 tcp://IP:1883 或公网加密 ssl://域名:8883）。\n" +
                                "2. 订阅指令 Topic（如 sms/command），向该 Topic 发布纯文本 `/发信 10086 测试` 或 `/状态`、`/查短信 5`，或 JSON `{\"sender\":\"admin\",\"content\":\"/状态\"}`。\n" +
                                "3. 填写回执 Topic（如 sms/reply）后，查询结果与发信回执将原路发布至该主题。"
                        )
                        OutlinedTextField(
                            value = param1,
                            onValueChange = { param1 = it },
                            label = { Text("MQTT Broker 地址") },
                            placeholder = { Text("tcp://192.168.1.10:1883 或 ssl://broker:8883") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = param2,
                            onValueChange = { param2 = it },
                            label = { Text("订阅指令 Topic (必填)") },
                            placeholder = { Text("例如 sms/command") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = param3,
                            onValueChange = { param3 = it },
                            label = { Text("回执发布 Topic (选填)") },
                            placeholder = { Text("例如 sms/reply") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = mqttUsername,
                            onValueChange = { mqttUsername = it },
                            label = { Text("MQTT 账号 Username (选填)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = mqttPassword,
                            onValueChange = { mqttPassword = it },
                            label = { Text("MQTT 密码 Password (选填)") },
                            visualTransformation = secretVisual,
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }

                // 5. 安全与授权白名单
                Text("安全与群聊过滤", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = TextSecondary)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("启用用户白名单", fontSize = 13.sp)
                        if (whitelistEnabled) {
                            Text(
                                "已开启：仅接受名单内用户的指令",
                                fontSize = 11.sp,
                                color = TextSecondary
                            )
                        } else {
                            Text("未限制发送者；开启后仅允许名单内用户", fontSize = 11.sp, color = TextSecondary)
                        }
                    }
                    Switch(checked = whitelistEnabled, onCheckedChange = { whitelistEnabled = it })
                }

                OutlinedTextField(
                    value = authUsersText,
                    onValueChange = { authUsersText = it },
                    label = { Text(if (whitelistEnabled) "用户白名单（必填，每行一个）" else "用户白名单（可选，每行一个）") },
                    placeholder = { Text("账号、手机号或用户 ID") },
                    supportingText = {
                        if (whitelistEnabled && authUsersText.lines().none { it.isNotBlank() }) {
                            Text("必须至少填写一个授权用户，否则无法保存")
                        } else {
                            Text(if (whitelistEnabled) "仅名单内用户可以发送指令" else "白名单关闭时不按此名单过滤")
                        }
                    },
                    isError = whitelistEnabled && authUsersText.lines().none { it.isNotBlank() },
                    modifier = Modifier.fillMaxWidth(),
                    maxLines = 3
                )

                if (type != RemoteSourceType.SMS && type != RemoteSourceType.EMAIL) {
                    if (whitelistEnabled) {
                        OutlinedTextField(
                            value = authGroupsText,
                            onValueChange = { authGroupsText = it },
                            label = { Text("群组白名单（群内使用时必填）") },
                            placeholder = { Text("每行一个群 ID 或会话 ID") },
                            modifier = Modifier.fillMaxWidth(),
                            maxLines = 3
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("群消息必须 @ 机器人", fontSize = 13.sp)
                        Switch(checked = requireMention, onCheckedChange = { requireMention = it })
                    }
                }

                // 6. 防刷频次上限与夜间免打扰
                Text("频次限制与免打扰", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = TextSecondary)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = hourlyLimitText,
                        onValueChange = { hourlyLimitText = it },
                        label = { Text("每小时上限(条)") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = dailyLimitText,
                        onValueChange = { dailyLimitText = it },
                        label = { Text("每天上限(条)") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("启用夜间免打扰", fontSize = 13.sp)
                    Switch(checked = quietHoursEnabled, onCheckedChange = { quietHoursEnabled = it })
                }

                if (quietHoursEnabled) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = quietStartText,
                            onValueChange = { quietStartText = it },
                            label = { Text("起始小时(0-23)") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        Text("至")
                        OutlinedTextField(
                            value = quietEndText,
                            onValueChange = { quietEndText = it },
                            label = { Text("结束小时(0-23)") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                OutlinedButton(
                    onClick = onOpenReceiptSettings,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("发送回执", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val authSet = authUsersText.lines().map(String::trim).filter(String::isNotBlank).toSet()
                    val groupSet = authGroupsText.lines().map(String::trim).filter(String::isNotBlank).toSet()

                    val json = (initialSource?.takeIf { it.type == type }?.let {
                        runCatching { JSONObject(it.configJson) }.getOrNull()
                    } ?: JSONObject()).apply {
                        when (type) {
                            RemoteSourceType.SMS -> {}
                            RemoteSourceType.TELEGRAM -> {
                                put("botToken", param1.trim())
                                put("chatId", param3.trim())
                                put("customHost", telegramCustomHost.trim())
                            }
                            RemoteSourceType.DINGTALK -> {
                                put("clientId", param1.trim())
                                put("clientSecret", param2.trim())
                            }
                            RemoteSourceType.FEISHU -> {
                                put("appId", param1.trim())
                                put("appSecret", param2.trim())
                            }
                            RemoteSourceType.WECOM -> {
                                put("botId", param1.trim())
                                put("secret", param2.trim())
                                put("chatId", param3.trim())
                            }
                            RemoteSourceType.EMAIL -> {
                                remove("security")
                                put("host", param1.trim())
                                put("user", param2.trim())
                                put("pass", param3.trim())
                                put("port", (emailPortText.toIntOrNull() ?: 993).coerceIn(1, 65535))
                                put("ssl", emailSsl)
                            }
                            RemoteSourceType.WEBSOCKET -> {
                                put("url", param1.trim())
                                put("token", param2.trim())
                            }
                            RemoteSourceType.MQTT -> {
                                put("brokerUrl", param1.trim())
                                put("commandTopic", param2.trim())
                                put("replyTopic", param3.trim())
                                put("username", mqttUsername.trim())
                                put("password", mqttPassword)
                            }
                        }
                    }

                    val hasValid = when (type) {
                        RemoteSourceType.SMS -> true
                        RemoteSourceType.TELEGRAM -> param1.isNotBlank()
                        RemoteSourceType.DINGTALK -> param1.isNotBlank() && param2.isNotBlank()
                        RemoteSourceType.FEISHU -> param1.isNotBlank() && param2.isNotBlank()
                        RemoteSourceType.WECOM -> param1.isNotBlank() && param2.isNotBlank()
                        RemoteSourceType.EMAIL -> param1.isNotBlank() && param2.isNotBlank() && param3.isNotBlank()
                        RemoteSourceType.WEBSOCKET -> param1.isNotBlank()
                        RemoteSourceType.MQTT -> param1.isNotBlank() && param2.isNotBlank()
                    }

                    // 拒绝虚假就绪：网络来源若有效则标记为 CONNECTING 等待后台服务握手，SMS 在权限满足时标为 READY
                    val isSourceEnabled = initialSource?.enabled ?: true
                    val calculatedState = if (!isSourceEnabled) {
                        RemoteSourceConnectionState.DISABLED
                    } else if (type == RemoteSourceType.SMS) {
                        val hasSmsPerm = ContextCompat.checkSelfPermission(
                            context,
                            Manifest.permission.SEND_SMS
                        ) == PackageManager.PERMISSION_GRANTED
                        if (hasSmsPerm) RemoteSourceConnectionState.READY else RemoteSourceConnectionState.CONFIG_REQUIRED
                    } else {
                        if (!hasValid) {
                            RemoteSourceConnectionState.CONFIG_REQUIRED
                        } else {
                            RemoteSourceConnectionState.CONNECTING
                        }
                    }

                    val item = (initialSource ?: RemoteSourceInstance(name = name, type = type)).copy(
                        name = name.ifBlank { type.label },
                        type = type,
                        customCommandPrefix = prefix.trim(),
                        whitelistEnabled = whitelistEnabled,
                        authorizedUsers = authSet,
                        authorizedGroups = groupSet,
                        requireMention = requireMention,
                        defaultSimMode = simMode,
                        quietHoursEnabled = quietHoursEnabled,
                        quietHoursStart = (quietStartText.toIntOrNull() ?: 23).coerceIn(0, 23),
                        quietHoursEnd = (quietEndText.toIntOrNull() ?: 7).coerceIn(0, 23),
                        hourlyLimit = (hourlyLimitText.toIntOrNull() ?: 10).coerceIn(1, 1000),
                        dailyLimit = (dailyLimitText.toIntOrNull() ?: 50).coerceIn(1, 5000),
                        configJson = json.toString(),
                        connectionState = calculatedState
                    )
                    onSave(item)
                },
                enabled = hasValidCredentialsInput &&
                    (!whitelistEnabled || authUsersText.lines().any { it.isNotBlank() }),
                colors = ButtonDefaults.buttonColors(containerColor = BrandGreen)
            ) {
                Text("保存")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消")
            }
        }
    )
}

@Composable
private fun LocalHttpApiSettingsDialog(
    context: android.content.Context,
    onDismiss: () -> Unit
) {
    val cfg = remember { org.fossify.messages.forwarding.MultiForwardConfig(context) }
    var enabled by remember { mutableStateOf(cfg.localHttpApiEnabled) }
    var portText by remember { mutableStateOf(cfg.localHttpApiPort.toString()) }
    var tokenText by remember { mutableStateOf(cfg.localHttpApiToken()) }
    var showToken by remember { mutableStateOf(false) }

    AlertDialog(
        modifier = Modifier.navigationBarsPadding(),
        onDismissRequest = onDismiss,
        title = { Text("🌐 内置局域网 / Tailscale HTTP API", fontWeight = FontWeight.Bold) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "仅允许本机、局域网私网 IP (192.168/10/172.16) 与 Tailscale (100.64.0.0/10) 访问，公网直连在套接字层直接拒绝。所有请求必须携带 Header: Authorization: Bearer <Token>。",
                    fontSize = 11.5.sp,
                    lineHeight = 16.sp,
                    color = TextSecondary
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("启用本地 HTTP API 服务", fontWeight = FontWeight.SemiBold)
                    Switch(checked = enabled, onCheckedChange = { enabled = it })
                }
                OutlinedTextField(
                    value = portText,
                    onValueChange = { portText = it.filter(Char::isDigit).take(5) },
                    label = { Text("监听端口 (1024~65535)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = tokenText,
                    onValueChange = { tokenText = it.trim() },
                    label = { Text("Bearer 鉴权密钥 (至少 8 位)") },
                    visualTransformation = if (showToken) VisualTransformation.None else PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { showToken = !showToken }) {
                        Text(if (showToken) "隐藏密钥" else "显示密钥", fontSize = 11.5.sp)
                    }
                    TextButton(onClick = {
                        tokenText = java.util.UUID.randomUUID().toString().replace("-", "").take(24)
                        showToken = true
                    }) {
                        Text("随机生成密钥", fontSize = 11.5.sp)
                    }
                }
                Text(
                    "接口列表：\n• GET /api/status — 电量、充电、双卡信号与暂停状态\n• GET /api/sms?limit=10&q=验证码 — 查询收件箱与提取码\n• POST /api/sms/send — JSON {\"to\":\"10086\",\"content\":\"101\",\"simSlot\":1}",
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    color = TextSecondary
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val port = (portText.toIntOrNull() ?: 8787).coerceIn(1024, 65535)
                    if (enabled && tokenText.trim().length < 8) {
                        Toast.makeText(context, "开启 HTTP API 必须设置至少 8 位 Bearer Token", Toast.LENGTH_SHORT).show()
                        return@Button
                    }
                    cfg.localHttpApiPort = port
                    cfg.saveLocalHttpApiToken(tokenText.trim())
                    cfg.localHttpApiEnabled = enabled
                    if (enabled) {
                        org.fossify.messages.services.SmsKeepAliveService.ensureStarted(context.applicationContext)
                    }
                    org.fossify.messages.remote.LocalHttpApiServer.syncWithConfig(context.applicationContext)
                    Toast.makeText(context, if (enabled) "HTTP API 已启动 (端口 $port)" else "HTTP API 已关闭", Toast.LENGTH_SHORT).show()
                    onDismiss()
                },
                colors = ButtonDefaults.buttonColors(containerColor = BrandGreen)
            ) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}

@Composable
private fun KeepNumberScheduleDialog(
    context: android.content.Context,
    onDismiss: () -> Unit
) {
    var rules by remember { mutableStateOf(org.fossify.messages.messaging.KeepNumberScheduler.getRules(context)) }
    var taskName by remember { mutableStateOf("保号定时短信") }
    var targetNumber by remember { mutableStateOf("") }
    var content by remember { mutableStateOf("CXLL") }
    var simSlot by remember { mutableStateOf(0) }
    var intervalDays by remember { mutableStateOf(30) }
    val dateFmt = remember { SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()) }

    AlertDialog(
        modifier = Modifier.navigationBarsPadding(),
        onDismissRequest = onDismiss,
        title = { Text("📅 周期循环自动保号定时发信", fontWeight = FontWeight.Bold) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "专为境外卡（ClubSIM / Ultra Mobile / giffgaff）及 8 元保号副卡设计：按设定天数自动循环发信保号，发信前原子推进下次计划时间绝不双发，并自动推送回执。",
                    fontSize = 11.5.sp,
                    lineHeight = 16.sp,
                    color = TextSecondary
                )
                if (rules.isNotEmpty()) {
                    rules.forEach { rule ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f).padding(end = 6.dp)) {
                                    Text("${rule.name} · SIM${rule.simSlotIndex + 1} → ${rule.targetNumber}", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                                    Text(
                                        "每 ${rule.intervalDays} 天 · 内容「${rule.content}」· 下次：${dateFmt.format(Date(rule.nextDueAtMs))}",
                                        fontSize = 11.sp,
                                        color = TextSecondary
                                    )
                                }
                                Switch(
                                    checked = rule.enabled,
                                    onCheckedChange = { checked ->
                                        val updated = rules.map { if (it.id == rule.id) it.copy(enabled = checked) else it }
                                        rules = updated
                                        org.fossify.messages.messaging.KeepNumberScheduler.saveRules(context, updated)
                                    }
                                )
                                TextButton(onClick = {
                                    val updated = rules.filterNot { it.id == rule.id }
                                    rules = updated
                                    org.fossify.messages.messaging.KeepNumberScheduler.saveRules(context, updated)
                                }) {
                                    Text("删除", color = GatewayRed, fontSize = 11.sp)
                                }
                            }
                        }
                    }
                }
                Text("新增循环保号任务", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                OutlinedTextField(value = taskName, onValueChange = { taskName = it }, label = { Text("任务备注名称") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = targetNumber, onValueChange = { targetNumber = it.trim() }, label = { Text("目标号码 (如 10086)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = content, onValueChange = { content = it }, label = { Text("发送短信内容") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(0 to "固定 SIM 1", 1 to "固定 SIM 2").forEach { (slot, label) ->
                        FilterChip(selected = simSlot == slot, onClick = { simSlot = slot }, label = { Text(label, fontSize = 11.5.sp) })
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(30, 60, 90, 180).forEach { days ->
                        FilterChip(selected = intervalDays == days, onClick = { intervalDays = days }, label = { Text("每${days}天", fontSize = 11.sp) })
                    }
                }
                Button(
                    onClick = {
                        if (targetNumber.isBlank() || content.isBlank()) {
                            Toast.makeText(context, "请填写目标号码与短信内容", Toast.LENGTH_SHORT).show()
                            return@Button
                        }
                        val newRule = org.fossify.messages.messaging.KeepNumberRule(
                            name = taskName.ifBlank { "保号任务" },
                            targetNumber = targetNumber.trim(),
                            content = content.trim(),
                            simSlotIndex = simSlot,
                            intervalDays = intervalDays,
                            enabled = true,
                            nextDueAtMs = System.currentTimeMillis() + java.util.concurrent.TimeUnit.DAYS.toMillis(intervalDays.toLong())
                        )
                        val updated = rules + newRule
                        rules = updated
                        org.fossify.messages.messaging.KeepNumberScheduler.saveRules(context, updated)
                        targetNumber = ""
                        Toast.makeText(context, "已添加自动保号计划", Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = BrandGreen)
                ) { Text("+ 添加保号计划") }
            }
        },
        confirmButton = {
            Button(onClick = onDismiss) { Text("完成") }
        }
    )
}

@Composable
private fun ReceiptSettingsDialog(
    context: android.content.Context,
    channelInstances: List<org.fossify.messages.forwarding.ForwardingChannelInstance>,
    onDismiss: () -> Unit
) {
    val receiptConfig = remember { RemoteControlReceiptConfig(context) }
    var enabled by remember { mutableStateOf(receiptConfig.enabled) }
    var includeDelivered by remember { mutableStateOf(receiptConfig.includeDelivered) }
    var selectedChannels by remember { mutableStateOf(receiptConfig.channels) }

    AlertDialog(
        modifier = Modifier.navigationBarsPadding(),
        onDismissRequest = onDismiss,
        title = { Text("发送回执", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("启用回执派发", fontWeight = FontWeight.SemiBold)
                    Switch(checked = enabled, onCheckedChange = { enabled = it })
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("包含送达报告回执", fontWeight = FontWeight.SemiBold)
                        Text("当运营商返回送达短信时再次派发最终回执", fontSize = 11.sp, color = TextSecondary)
                    }
                    Switch(checked = includeDelivered, onCheckedChange = { includeDelivered = it })
                }

                Text(
                    "同时派发至以下已有普通转发通道：",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = TextPrimary
                )

                Text(
                    "企业微信、钉钉、飞书、Telegram 和 WebSocket 可原路返回；短信与邮箱来源为避免额外资费或缺少 SMTP 凭据，需选择下方普通通道接收回执。",
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                    color = TextSecondary
                )

                if (channelInstances.isEmpty()) {
                    Text("尚未配置普通发送通道；短信和邮箱来源将只保留本地状态记录。", fontSize = 11.sp, color = TextSecondary)
                } else {
                    channelInstances.forEach { instance ->
                        val isChecked = selectedChannels.contains(instance.id) || selectedChannels.contains(instance.channelType)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    selectedChannels = if (isChecked) {
                                        selectedChannels - instance.id - instance.channelType
                                    } else {
                                        selectedChannels + instance.id
                                    }
                                }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            androidx.compose.material3.Checkbox(
                                checked = isChecked,
                                onCheckedChange = null
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(instance.name, fontSize = 13.sp)
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    receiptConfig.enabled = enabled
                    receiptConfig.includeDelivered = includeDelivered
                    receiptConfig.channels = selectedChannels
                    Toast.makeText(context, "回执设置已更新", Toast.LENGTH_SHORT).show()
                    onDismiss()
                },
                colors = ButtonDefaults.buttonColors(containerColor = BrandGreen)
            ) {
                Text("保存")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消")
            }
        }
    )
}
