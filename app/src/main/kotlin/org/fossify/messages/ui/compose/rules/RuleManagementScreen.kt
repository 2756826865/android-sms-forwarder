package org.fossify.messages.ui.compose.rules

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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.fossify.messages.R
import kotlinx.coroutines.launch
import org.fossify.messages.extensions.messagesDB
import org.fossify.messages.forwarding.repository.ChannelRepository
import org.fossify.messages.forwarding.repository.RuleRepository
import org.fossify.messages.ui.compose.rules.components.RuleCard
import org.fossify.messages.ui.compose.theme.AppBackground
import org.fossify.messages.ui.compose.theme.BrandGreen
import org.fossify.messages.ui.compose.theme.BrandGreenSoft
import org.fossify.messages.ui.compose.theme.DarkBackground
import org.fossify.messages.ui.compose.theme.GatewayRed
import org.fossify.messages.ui.compose.theme.TextPrimary
import org.fossify.messages.ui.compose.theme.TextSecondary
import org.fossify.messages.ui.compose.theme.TextTertiary

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RuleManagementScreen(
    onNavigateBack: (() -> Unit)? = null,
    embedded: Boolean = false,
    onNavigateToEditor: (ruleId: String?) -> Unit
) {
    val context = LocalContext.current
    val repository = remember { RuleRepository.getInstance(context) }
    val channelRepository = remember { ChannelRepository.getInstance(context) }
    val rules by repository.rulesFlow.collectAsState()
    val channelInstances by channelRepository.instancesFlow.collectAsState()
    // 列表展示全部实例；停用实例仍需用于解析规则中的稳定 instanceId。
    val availableInstances = channelInstances

    var isRulesEnabled by remember { mutableStateOf(repository.isRulesEnabled()) }
    var ruleScope by remember { mutableStateOf(repository.getScope()) }
    var resumeTick by remember { mutableStateOf(0) }
    val lifecycleOwner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                repository.refresh()
                channelRepository.refresh()
                isRulesEnabled = repository.isRulesEnabled()
                ruleScope = repository.getScope()
                resumeTick++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val lastDecision = remember(rules, isRulesEnabled, resumeTick) { repository.getLastDecision() }
    var ruleToDelete by remember { mutableStateOf<String?>(null) }
    var batchReplayResults by remember { mutableStateOf<List<String>?>(null) }
    val replayScope = androidx.compose.runtime.rememberCoroutineScope()

    val isDark = org.fossify.messages.ui.compose.theme.LocalGatewayDark.current
    val pageBg = androidx.compose.material3.MaterialTheme.colorScheme.background
    val primaryText = if (isDark) Color.White else TextPrimary
    val secondaryText = if (isDark) Color(0xFF9CA3AF) else TextSecondary

    Scaffold(
        containerColor = pageBg,
        contentWindowInsets = if (embedded) WindowInsets(0, 0, 0, 0) else ScaffoldDefaults.contentWindowInsets,
        floatingActionButton = {
            if (rules.isNotEmpty()) {
                FloatingActionButton(
                    onClick = { onNavigateToEditor(null) },
                    containerColor = BrandGreen,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                    shape = CircleShape,
                    modifier = Modifier.padding(bottom = org.fossify.messages.ui.compose.navigation.LocalGatewayBottomPadding.current) // 预留底部浮动导航栏动态避让
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_plus),
                        contentDescription = "新建规则",
                        modifier = Modifier.size(24.dp)
                    )
                }
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            // 顶栏与全局开关
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = if (embedded) 10.dp else 16.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (onNavigateBack != null) {
                        TextButton(onClick = onNavigateBack) {
                            Text("‹ 通道", color = BrandGreen, fontWeight = FontWeight.Bold)
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                    }
                    Column {
                    Text(
                        text = "规则管理",
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                        color = primaryText
                    )
                    Text(
                        text = if (isRulesEnabled) "符合条件的短信将发送到指定通道" else "规则系统未启用 · 所有短信按通道配置发送",
                        fontSize = 12.sp,
                        color = secondaryText
                    )
                    }
                }

                Switch(
                    checked = isRulesEnabled,
                    onCheckedChange = { checked ->
                        isRulesEnabled = checked
                        repository.setRulesEnabled(checked)
                    },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                        checkedTrackColor = BrandGreen
                    )
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text("规则作用范围：", fontSize = 12.sp, color = secondaryText)
                androidx.compose.foundation.lazy.LazyRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val scopeOptions = listOf(
                        org.fossify.messages.forwarding.ForwardingRulesConfig.SCOPE_FORWARDING_ONLY to "仅网络通道",
                        org.fossify.messages.forwarding.ForwardingRulesConfig.SCOPE_FORWARDING_AND_SMS_DIRECT to "含短信直发",
                        org.fossify.messages.forwarding.ForwardingRulesConfig.SCOPE_ALL to "含直发与远控"
                    )
                    items(scopeOptions, key = { it.first }) { (scopeValue, label) ->
                        val selected = ruleScope == scopeValue
                        Surface(
                            onClick = {
                                ruleScope = scopeValue
                                repository.setScope(scopeValue)
                            },
                            shape = RoundedCornerShape(16.dp),
                            color = if (selected) BrandGreen.copy(alpha = if (isDark) 0.22f else 0.12f) else androidx.compose.material3.MaterialTheme.colorScheme.surface,
                            border = androidx.compose.foundation.BorderStroke(
                                1.dp,
                                if (selected) BrandGreen else androidx.compose.material3.MaterialTheme.colorScheme.outlineVariant
                            )
                        ) {
                            Text(
                                text = label,
                                fontSize = 12.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                color = if (selected) BrandGreen else secondaryText,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                            )
                        }
                    }
                }
                if (rules.isNotEmpty()) {
                    androidx.compose.material3.OutlinedButton(
                        onClick = {
                            replayScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                                val recentMsgs = runCatching {
                                    val recycledIds = context.messagesDB.getAllRecycleBinMessages().mapTo(HashSet()) { it.id }
                                    context.messagesDB.getMessagesWithText("%", limit = 80)
                                        .filter { !it.isScheduled && it.isReceivedMessage() && it.id !in recycledIds }
                                        .sortedByDescending { it.date }
                                        .take(20)
                                }.getOrDefault(emptyList())
                                val rulesCfg = org.fossify.messages.forwarding.ForwardingRulesConfig(context)
                                val multiCfg = org.fossify.messages.forwarding.MultiForwardConfig(context)
                                val rawEnabled = (
                                    multiCfg.enabledChannelIds() +
                                        availableInstances.filter { it.enabled && it.hasDispatchConfiguration() }.map { it.channelType }
                                    ).ifEmpty { org.fossify.messages.forwarding.ForwardingChannels.allRuleChannels.toSet() }
                                val candidates = rulesCfg.channelCandidatesForScope(rawEnabled)
                                val simSlotBySubId = runCatching {
                                    @Suppress("MissingPermission")
                                    context.getSystemService(android.telephony.SubscriptionManager::class.java)
                                        ?.activeSubscriptionInfoList
                                        ?.associate { it.subscriptionId to it.simSlotIndex }
                                        .orEmpty()
                                }.getOrDefault(emptyMap())
                                val engine = org.fossify.messages.forwarding.ForwardingRuleEngine(rules)
                                val instanceNameMap = availableInstances.associate { it.id to it.name }
                                val lines = if (recentMsgs.isEmpty()) {
                                    listOf("本机收件箱暂无已接收短信可供仿真试跑。")
                                } else {
                                    recentMsgs.mapIndexed { idx, m ->
                                        val sender = m.senderPhoneNumber.ifBlank { m.senderName.ifBlank { "未知" } }
                                        val dec = engine.evaluate(
                                            sender = sender,
                                            body = m.body,
                                            subscriptionId = m.subscriptionId,
                                            channelCandidates = candidates,
                                            simSlotIndex = simSlotBySubId[m.subscriptionId],
                                        )
                                        val targetDesc = if (dec.targets.isEmpty() && dec.allowedChannels.isEmpty()) {
                                            "🚫 未命中 (${dec.reason})"
                                        } else {
                                            val dests = if (dec.targets.isNotEmpty()) {
                                                dec.targets.joinToString("、") { t ->
                                                    instanceNameMap[t.instanceId] ?: org.fossify.messages.forwarding.ForwardingChannels.displayName(t.channelType)
                                                }
                                            } else {
                                                dec.allowedChannels.joinToString("、") { ch ->
                                                    org.fossify.messages.forwarding.ForwardingChannels.displayName(ch)
                                                }
                                            }
                                            "✅ 命中 [${dec.matchedRules.joinToString("+") { it.name }}] ➔ $dests"
                                        }
                                        "${idx + 1}. [$sender] ${m.body.replace('\n', ' ').take(38)}\n   $targetDesc"
                                    }
                                }
                                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                                    batchReplayResults = lines
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("🧪 拿本机最近 20 条真实短信一键试跑仿真", fontSize = 12.sp)
                    }
                }
                if (batchReplayResults != null) {
                    AlertDialog(
                        onDismissRequest = { batchReplayResults = null },
                        title = { Text("最近 20 条真实短信仿真结果") },
                        text = {
                            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(batchReplayResults.orEmpty()) { line ->
                                    Text(line, fontSize = 12.sp, lineHeight = 17.sp)
                                }
                            }
                        },
                        confirmButton = {
                            TextButton(onClick = { batchReplayResults = null }) { Text("关闭") }
                        }
                    )
                }
                if (lastDecision.isNotBlank()) {
                    Text(
                        text = "最近规则判定：$lastDecision",
                        fontSize = 11.5.sp,
                        color = secondaryText
                    )
                }
            }

            if (rules.isEmpty()) {
                // 空状态：没有规则时显示规范引导
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(
                            start = 24.dp,
                            top = 32.dp,
                            end = 24.dp,
                            bottom = org.fossify.messages.ui.compose.navigation.LocalGatewayBottomPadding.current + 24.dp
                        ),
                    contentAlignment = Alignment.TopCenter
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Top
                    ) {
                        Text(
                            text = "尚未创建规则",
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold,
                            color = primaryText
                        )

                        Spacer(modifier = Modifier.height(8.dp))

                        Text(
                            text = "创建规则后，符合条件的短信才会发送到所选通道",
                            fontSize = 13.sp,
                            color = secondaryText,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(horizontal = 20.dp)
                        )

                        Spacer(modifier = Modifier.height(28.dp))

                        Button(
                            onClick = { onNavigateToEditor(null) },
                            colors = ButtonDefaults.buttonColors(containerColor = BrandGreen),
                            shape = RoundedCornerShape(24.dp),
                            contentPadding = PaddingValues(horizontal = 28.dp, vertical = 14.dp)
                        ) {
                            Text(text = "新建规则", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        start = 16.dp,
                        end = 16.dp,
                        top = 8.dp,
                        bottom = org.fossify.messages.ui.compose.navigation.LocalGatewayBottomPadding.current
                    ),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    items(rules, key = { it.id }) { rule ->
                        RuleCard(
                            rule = rule,
                            availableInstances = availableInstances,
                            onToggleEnabled = { enabled ->
                                repository.saveRule(rule.copy(enabled = enabled))
                            },
                            onClick = { onNavigateToEditor(rule.id) },
                            onDuplicate = {
                                repository.duplicateRule(rule.id)
                            },
                            onMoveUp = {
                                repository.moveRule(rule.id, -1)
                            },
                            onMoveDown = {
                                repository.moveRule(rule.id, 1)
                            },
                            onDelete = {
                                ruleToDelete = rule.id
                            }
                        )
                    }
                }
            }
        }
    }

    // 删除二次确认 Dialog
    if (ruleToDelete != null) {
        AlertDialog(
            modifier = Modifier.navigationBarsPadding(),
            onDismissRequest = { ruleToDelete = null },
            title = { Text("确认删除规则？") },
            text = { Text("删除后无法恢复，该规则关联的通道将不再接收此类过滤消息。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        ruleToDelete?.let { repository.deleteRule(it) }
                        ruleToDelete = null
                    }
                ) {
                    Text("删除", color = GatewayRed)
                }
            },
            dismissButton = {
                TextButton(onClick = { ruleToDelete = null }) {
                    Text("取消")
                }
            }
        )
    }
}
