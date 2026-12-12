package org.fossify.messages.ui.compose.conversations

import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bumptech.glide.Glide
import com.bumptech.glide.load.engine.DiskCacheStrategy
import org.fossify.messages.helpers.PhoneNumberDisplayHelper
import org.fossify.messages.helpers.YellowPageHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fossify.messages.R
import org.fossify.messages.activities.NewConversationActivity
import org.fossify.messages.activities.ThreadActivity
import org.fossify.messages.extensions.config
import org.fossify.messages.helpers.THREAD_ID
import org.fossify.messages.helpers.THREAD_NUMBER
import org.fossify.messages.helpers.THREAD_TITLE
import org.fossify.messages.models.Conversation
import org.fossify.messages.ui.compose.theme.AppBackground
import org.fossify.messages.ui.compose.theme.BrandGreen
import org.fossify.messages.ui.compose.theme.BrandGreenSoft
import org.fossify.messages.ui.compose.theme.DarkBackground
import org.fossify.messages.ui.compose.theme.DarkOutline
import org.fossify.messages.ui.compose.theme.DarkSurface
import org.fossify.messages.ui.compose.theme.GatewayOrange
import org.fossify.messages.ui.compose.theme.OutlineSoft
import org.fossify.messages.ui.compose.theme.RefreshIconBlue
import org.fossify.messages.ui.compose.theme.SurfaceCard
import org.fossify.messages.ui.compose.theme.TextPrimary
import org.fossify.messages.ui.compose.theme.TextSecondary
import org.fossify.messages.ui.compose.theme.TextTertiary

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConversationsScreen(
    conversationsViewModel: ConversationsViewModel,
    onRequestDefaultSms: () -> Unit = {},
    onSwitchToClassic: () -> Unit = {}
) {
    val context = LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val uiState by conversationsViewModel.uiState.collectAsState()
    var searchQuery by remember { mutableStateOf("") }
    var deleteTarget by remember { mutableStateOf<Conversation?>(null) }
    var confirmSync by remember { mutableStateOf(false) }
    var showMoreOptions by remember { mutableStateOf(false) }
    val syncProgress by org.fossify.messages.helpers.SmsSyncProgress.state.collectAsState()
    var isNotificationBannerDismissed by remember {
        mutableStateOf(context.config.dismissMiuiNotificationSmsBanner)
    }
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                isNotificationBannerDismissed = context.config.dismissMiuiNotificationSmsBanner
                conversationsViewModel.refreshPermissionFlags()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(searchQuery) { conversationsViewModel.search(searchQuery) }
    if (confirmSync) androidx.compose.material3.AlertDialog(
        onDismissRequest = { confirmSync = false }, title = { Text("全量同步历史短信") },
        text = { Text("读取系统短信并补齐本地会话记录，大量历史可能耗时。不会补转发历史短信。普通刷新只刷新会话列表。") },
        confirmButton = { androidx.compose.material3.TextButton(onClick = { confirmSync = false; conversationsViewModel.resyncAll() }) { Text("开始同步") } },
        dismissButton = { androidx.compose.material3.TextButton(onClick = { confirmSync = false }) { Text("取消") } })
    deleteTarget?.let { target ->
        val recycle = context.config.useRecycleBin
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text(if (recycle) "删除会话" else "永久删除会话") },
            text = { Text("将删除与“${target.title}”的整个会话及其中全部短信。" +
                if (recycle) "内容将移入回收站，可在回收站恢复。" else "删除后无法恢复。") },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = {
                    deleteTarget = null
                    conversationsViewModel.deleteConversation(target.threadId)
                }) { Text(if (recycle) "移入回收站" else "永久删除") }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { deleteTarget = null }) { Text("取消") }
            }
        )
    }
    val isDark = org.fossify.messages.ui.compose.theme.LocalGatewayDark.current

    val pageBgColor = androidx.compose.material3.MaterialTheme.colorScheme.background
    val primaryTextColor = if (isDark) Color.White else TextPrimary
    val secondaryTextColor = if (isDark) Color(0xFF9CA3AF) else TextSecondary

    val filteredConversations = remember(uiState.conversations, uiState.searchThreadIds, searchQuery) {
        val query = searchQuery.trim()
        if (query.isBlank()) {
            uiState.conversations
        } else {
            uiState.conversations.filter {
                it.threadId in uiState.searchThreadIds ||
                it.title.contains(query, ignoreCase = true) ||
                it.snippet.contains(query, ignoreCase = true) ||
                it.phoneNumber.contains(query, ignoreCase = true)
            }
        }
    }

    LaunchedEffect(uiState.diagnosticTraceId, filteredConversations.size, uiState.isLoading, searchQuery.isBlank()) {
        uiState.diagnosticTraceId?.let { trace ->
            org.fossify.messages.helpers.SmsSyncDiagnostics.recent(trace)?.let { diagnostics ->
                diagnostics.conversations("screen_filtered_source", filteredConversations)
                diagnostics.log(
                    "screen_source",
                    "loading=${uiState.isLoading} searchActive=${searchQuery.isNotBlank()} scope=data_source"
                )
            }
        }
    }

    Scaffold(
        containerColor = if (org.fossify.messages.ui.compose.theme.LocalAppearance.current.wallpaper != 0L) androidx.compose.ui.graphics.Color.Transparent else pageBgColor,
        floatingActionButton = {
            FloatingActionButton(
                onClick = {
                    context.startActivity(Intent(context, NewConversationActivity::class.java))
                },
                containerColor = BrandGreen,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                shape = CircleShape,
                modifier = Modifier
                    .padding(bottom = org.fossify.messages.ui.compose.navigation.LocalGatewayBottomPadding.current)
                    .size(56.dp)
            ) {
                Icon(
                    painter = painterResource(id = org.fossify.commons.R.drawable.ic_plus_vector),
                    contentDescription = "新建会话",
                    tint = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(24.dp)
                )
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            // 顶部区域：大标题 + 副标题 + 经典版胶囊按钮 + 独立刷新按钮
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(
                        text = "信息",
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold,
                        color = primaryTextColor,
                        maxLines = 1,
                        softWrap = false
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "共 ${uiState.conversations.size} 个会话 · 按联系人/号码归组",
                        fontSize = 12.sp,
                        color = secondaryTextColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        softWrap = false
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    // 📱 经典版胶囊按钮
                    Surface(
                        onClick = onSwitchToClassic,
                        shape = RoundedCornerShape(22.dp),
                        color = BrandGreen.copy(alpha = if (isDark) 0.20f else 0.12f),
                        modifier = Modifier.height(38.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center
                        ) {
                            Text(
                                text = "📱 经典版",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                color = BrandGreen
                            )
                        }
                    }

                    // 🔄 独立刷新按钮
                    Surface(
                        onClick = { conversationsViewModel.refresh(isInitial = false) },
                        shape = RoundedCornerShape(14.dp),
                        color = androidx.compose.material3.MaterialTheme.colorScheme.surface,
                        shadowElevation = 2.dp,
                        border = BorderStroke(1.dp, if (isDark) DarkOutline else OutlineSoft),
                        modifier = Modifier.size(38.dp)
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.fillMaxSize()
                        ) {
                            Icon(
                                painter = painterResource(id = R.drawable.ic_refresh_modern),
                                contentDescription = "刷新",
                                tint = RefreshIconBlue,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                    Box {
                        Surface(
                            onClick = { showMoreOptions = true },
                            shape = RoundedCornerShape(14.dp),
                            color = androidx.compose.material3.MaterialTheme.colorScheme.surface,
                            border = BorderStroke(1.dp, if (isDark) DarkOutline else OutlineSoft),
                            modifier = Modifier.size(38.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                                Icon(painterResource(R.drawable.ic_more), contentDescription = "更多操作",
                                    tint = primaryTextColor, modifier = Modifier.size(20.dp))
                            }
                        }
                        androidx.compose.material3.DropdownMenu(
                            expanded = showMoreOptions,
                            onDismissRequest = { showMoreOptions = false }
                        ) {
                            androidx.compose.material3.DropdownMenuItem(
                                text = { Text("✓ 全部标为已读") },
                                enabled = uiState.conversations.any { !it.read },
                                onClick = {
                                    showMoreOptions = false
                                    conversationsViewModel.markAllRead { count ->
                                        android.widget.Toast.makeText(
                                            context,
                                            if (count > 0) "已将 $count 个未读会话标为已读" else "当前没有未读会话",
                                            android.widget.Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                }
                            )
                            androidx.compose.material3.DropdownMenuItem(
                                text = { Text("🗑️ 打开回收站") },
                                onClick = {
                                    showMoreOptions = false
                                    context.startActivity(
                                        Intent(context, org.fossify.messages.activities.RecycleBinConversationsActivity::class.java)
                                    )
                                }
                            )
                            androidx.compose.material3.DropdownMenuItem(
                                text = { Text("🧹 清理过期验证码") },
                                onClick = {
                                    showMoreOptions = false
                                    scope.launch {
                                        val cleaned = withContext(Dispatchers.IO) {
                                            org.fossify.messages.helpers.ExpiredOtpCleaner.runIfDue(context, force = true)
                                        }
                                        conversationsViewModel.refresh(isInitial = false)
                                        android.widget.Toast.makeText(
                                            context,
                                            if (cleaned > 0) "已安全清理 $cleaned 条已读过期验证码" else "暂无符合安全清理条件的已读过期验证码",
                                            android.widget.Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                }
                            )
                            androidx.compose.material3.DropdownMenuItem(
                                text = { Text("🔄 全量同步历史短信") },
                                enabled = !syncProgress.running,
                                onClick = { showMoreOptions = false; confirmSync = true }
                            )
                        }
                    }
                }
            }

            // 高保真搜索栏
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = androidx.compose.material3.MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, if (isDark) DarkOutline else OutlineSoft),
                shadowElevation = 0.5.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .padding(horizontal = 20.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_search_vector),
                        contentDescription = "搜索",
                        tint = TextTertiary,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Box(modifier = Modifier.weight(1f)) {
                        if (searchQuery.isEmpty()) {
                            Text(
                                text = "搜索短信联系人或正文…",
                                fontSize = 15.5.sp,
                                color = TextTertiary
                            )
                        }
                        BasicTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            singleLine = true,
                            textStyle = TextStyle(
                                fontSize = 15.5.sp,
                                color = primaryTextColor
                            ),
                            cursorBrush = SolidColor(BrandGreen),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    if (searchQuery.isNotEmpty()) {
                        Text(
                            text = "✕",
                            fontSize = 16.sp,
                            color = TextTertiary,
                            modifier = Modifier
                                .clickable { searchQuery = "" }
                                .padding(4.dp)
                        )
                    }
                }
            }

            if (searchQuery.isNotBlank() || syncProgress.running) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
                    if (searchQuery.isNotBlank()) {
                        Text(uiState.searchStatus, style = MaterialTheme.typography.bodySmall, color = secondaryTextColor)
                    }
                    if (syncProgress.running) {
                        val progressText = if (syncProgress.total > 0) {
                            "全量同步：已读取 ${syncProgress.completed}/${syncProgress.total} 条短信 · 失败${syncProgress.failed}"
                        } else {
                            "正在准备全量同步..."
                        }
                        Text(progressText, style = MaterialTheme.typography.bodySmall, color = secondaryTextColor)
                    }
                }
            }
            if (uiState.loadError.isNotBlank()) {
                Text(
                    text = uiState.loadError,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = GatewayOrange
                )
            }
            // 默认短信应用与系统权限提醒条 (置于搜索栏下方)
            if (!uiState.isDefaultSmsApp) {
                Spacer(modifier = Modifier.height(8.dp))
                Surface(
                    color = GatewayOrange.copy(alpha = 0.12f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .clickable { onRequestDefaultSms() },
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "⚠️ 未设为默认短信应用，部分收发特性受限",
                            style = MaterialTheme.typography.bodySmall,
                            color = GatewayOrange,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.weight(1f)
                        )
                        Text("去设置", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = GatewayOrange)
                    }
                }
            }
            if (uiState.isNotificationSmsDenied && !isNotificationBannerDismissed) {
                Spacer(modifier = Modifier.height(8.dp))
                Surface(
                    color = GatewayOrange.copy(alpha = 0.12f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "⚠️ 小米系统未开启「通知类短信」，10086/服务号短信被拦截",
                            style = MaterialTheme.typography.bodySmall,
                            color = GatewayOrange,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier
                                .weight(1f)
                                .clickable {
                                    org.fossify.messages.helpers.DeviceCompatHelper.openMiuiPermissionEditor(context)
                                }
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            "去允许",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = GatewayOrange,
                            modifier = Modifier.clickable {
                                org.fossify.messages.helpers.DeviceCompatHelper.openMiuiPermissionEditor(context)
                            }
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            "✕",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            color = GatewayOrange,
                            modifier = Modifier
                                .clickable {
                                    context.config.dismissMiuiNotificationSmsBanner = true
                                    isNotificationBannerDismissed = true
                                }
                                .padding(horizontal = 4.dp, vertical = 2.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // 列表内容区域
            if (uiState.isLoading && uiState.conversations.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(color = BrandGreen)
                }
            } else if (filteredConversations.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(20.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(text = "💬", fontSize = 48.sp)
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            text = if (searchQuery.isBlank()) "暂无短信会话" else "未搜到匹配短信",
                            style = MaterialTheme.typography.bodyMedium,
                            color = secondaryTextColor
                        )
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        start = 16.dp,
                        end = 16.dp,
                        top = 4.dp,
                        bottom = org.fossify.messages.ui.compose.navigation.LocalGatewayBottomPadding.current
                    ),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(filteredConversations, key = { it.threadId }) { conv ->
                        ConversationItem(
                            conversation = conv,
                            onLongClick = {
                                if (uiState.deletingThreadId == null) deleteTarget = conv
                            },
                            onClick = {
                                conversationsViewModel.markThreadReadLocally(conv.threadId)
                                val yellow = if (YellowPageHelper.isInitialized) {
                                    YellowPageHelper.lookup(context, conv.phoneNumber, conv.snippet)
                                } else {
                                    null
                                }
                                val titleToPass = if (!conv.usesCustomTitle && (
                                        conv.title.isBlank() ||
                                            conv.title.equals(conv.phoneNumber, ignoreCase = true) ||
                                            conv.title.replace("+", "").replace(" ", "").replace("-", "").all { it.isDigit() }
                                        )
                                ) {
                                    yellow?.brand ?: conv.title
                                } else {
                                    conv.title
                                }
                                val intent = Intent(context, ThreadActivity::class.java).apply {
                                    putExtra(THREAD_ID, conv.threadId)
                                    putExtra(THREAD_TITLE, titleToPass)
                                    putExtra(THREAD_NUMBER, conv.phoneNumber)
                                }
                                context.startActivity(intent)
                            }
                        )
                    }

                    item {
                        Spacer(modifier = Modifier.height(16.dp))
                    }
                }
            }
        }
    }
}

private val avatarLruCache = object : android.util.LruCache<String, Bitmap>(128) {
    override fun sizeOf(key: String, value: Bitmap): Int = 1
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ConversationItem(
    conversation: Conversation,
    onLongClick: () -> Unit = {},
    onClick: () -> Unit
) {
    val context = LocalContext.current
    val isDark = org.fossify.messages.ui.compose.theme.LocalGatewayDark.current
    val density = context.config.homeListDensity
    val itemHeight = when (density) { 4 -> 98.dp; 8 -> 64.dp; 10 -> 58.dp; else -> 74.dp }
    val rowPadding = when (density) { 4 -> 18.dp; 8 -> 7.dp; 10 -> 4.dp; else -> 11.dp }
    val formattedDate = org.fossify.messages.helpers.formatDeveloperConversationDate(conversation.date)

    var yellowResult by remember(conversation.phoneNumber, conversation.snippet) {
        mutableStateOf(
            if (YellowPageHelper.isInitialized) {
                YellowPageHelper.lookup(context, conversation.phoneNumber, conversation.snippet)
            } else {
                null
            }
        )
    }
    LaunchedEffect(conversation.phoneNumber, conversation.snippet) {
        if (!YellowPageHelper.isInitialized) {
            yellowResult = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                YellowPageHelper.lookup(context, conversation.phoneNumber, conversation.snippet)
            }
        }
    }

    val displayTitle = remember(conversation.title, conversation.usesCustomTitle, yellowResult) {
        val isJustNumber = !conversation.usesCustomTitle && (
            conversation.title.isBlank() ||
                conversation.title.equals(conversation.phoneNumber, ignoreCase = true) ||
                conversation.title.replace("+", "").replace(" ", "").replace("-", "").all { it.isDigit() }
            )
        if (yellowResult != null) {
            if (isJustNumber) {
                yellowResult?.brand ?: conversation.title
            } else {
                conversation.title
            }
        } else if (isJustNumber) {
            PhoneNumberDisplayHelper.formatDisplayNumber(conversation.title.ifBlank { conversation.phoneNumber })
        } else {
            conversation.title
        }
    }

    val avatarSource = remember(conversation.photoUri, yellowResult) {
        conversation.photoUri.ifBlank { yellowResult?.logoUrl.orEmpty() }
    }

    var contactBitmap by remember(avatarSource) {
        mutableStateOf<Bitmap?>(if (avatarSource.isNotBlank()) avatarLruCache.get(avatarSource) else null)
    }
    LaunchedEffect(avatarSource) {
        if (avatarSource.isNotBlank()) {
            val cached = avatarLruCache.get(avatarSource)
            if (cached != null) {
                contactBitmap = cached
            } else {
                withContext(Dispatchers.IO) {
                    val bmp = runCatching {
                        Glide.with(context)
                            .asBitmap()
                            .load(avatarSource)
                            .diskCacheStrategy(DiskCacheStrategy.ALL)
                            .timeout(3000)
                            .submit(120, 120)
                            .get()
                    }.getOrNull()
                    if (bmp != null) {
                        avatarLruCache.put(avatarSource, bmp)
                    }
                    contactBitmap = bmp
                }
            }
        } else {
            contactBitmap = null
        }
    }

    // 独立白色卡片结构
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = itemHeight)
            .combinedClickable(
                onClick = onClick,
                onLongClickLabel = "删除会话",
                onLongClick = onLongClick
            ),
        shape = RoundedCornerShape(20.dp),
        color = androidx.compose.material3.MaterialTheme.colorScheme.surface,
        shadowElevation = 2.dp,
        border = BorderStroke(1.dp, if (isDark) DarkOutline else Color(0xFFF0F3F7))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = rowPadding),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // 联系人头像：真实头像 / 黄页官方圆形Logo / 品牌文字占位 / 默认绿色头像
            if (contactBitmap != null) {
                Image(
                    bitmap = contactBitmap!!.asImageBitmap(),
                    contentDescription = displayTitle,
                    modifier = Modifier
                        .size(46.dp)
                        .clip(CircleShape),
                    contentScale = ContentScale.Crop
                )
            } else if (yellowResult != null) {
                Box(
                    modifier = Modifier
                        .size(46.dp)
                        .clip(CircleShape)
                        .background(if (isDark) Color(0xFF1E2D3D) else Color(0xFFE8F1FC)),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = yellowResult?.brand?.take(1).orEmpty(),
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (isDark) Color(0xFF64B5F6) else Color(0xFF1976D2)
                    )
                }
            } else {
                Box(
                    modifier = Modifier
                        .size(46.dp)
                        .clip(CircleShape)
                        .background(BrandGreen.copy(alpha = if (isDark) 0.20f else 0.12f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_person_vector),
                        contentDescription = null,
                        tint = BrandGreen,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.width(14.dp))

            // 标题、时间、短信正文摘要与未读圆点
            Column(modifier = Modifier.weight(1f)) {
                // 第一行：联系人/号码 + 右侧时间
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = displayTitle,
                        fontSize = 16.sp,
                        fontWeight = if (conversation.read) FontWeight.SemiBold else FontWeight.Bold,
                        color = if (isDark) Color.White else TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        softWrap = false,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = formattedDate,
                        fontSize = 11.sp,
                        fontWeight = if (conversation.read) FontWeight.Normal else FontWeight.SemiBold,
                        color = if (conversation.read) TextSecondary else BrandGreen,
                        maxLines = 1,
                        softWrap = false
                    )
                }

                Spacer(modifier = Modifier.height(6.dp))

                // 第二行：短信摘要 + 未读小绿点
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = conversation.snippet.ifBlank { "无正文" },
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Normal,
                        color = if (isDark) Color(0xFF9CA3AF) else Color(0xFF4B515B),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        softWrap = false,
                        modifier = Modifier.weight(1f)
                    )

                    if (!conversation.read) {
                        Spacer(modifier = Modifier.width(8.dp))
                        if (conversation.unreadCount > 1) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(BrandGreen)
                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = if (conversation.unreadCount > 99) "99+" else conversation.unreadCount.toString(),
                                    color = MaterialTheme.colorScheme.onPrimary,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        } else {
                            Box(
                                modifier = Modifier
                                    .size(9.dp)
                                    .clip(CircleShape)
                                    .background(BrandGreen)
                            )
                        }
                    }
                }
            }
        }
    }
}
