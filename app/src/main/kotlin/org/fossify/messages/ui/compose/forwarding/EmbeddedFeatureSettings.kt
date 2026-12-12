package org.fossify.messages.ui.compose.forwarding

import org.fossify.messages.forwarding.ForwardingChannels

import android.widget.Toast
import org.fossify.messages.R
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.runtime.DisposableEffect
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.fossify.messages.autoreply.AutoReplyConfig
import org.fossify.messages.autoreply.AutoReplyRule
import org.fossify.messages.autofill.AutofillConfig
import org.fossify.messages.extensions.config
import org.fossify.messages.forwarding.CallForwardConfig
import org.fossify.messages.forwarding.HeartbeatConfig
import org.fossify.messages.forwarding.MultiChannelForwardWorker
import org.fossify.messages.forwarding.MultiForwardConfig
import org.fossify.messages.forwarding.NotificationForwardConfig
import org.fossify.messages.forwarding.TemplateDataRetriever
import org.fossify.messages.forwarding.repository.ChannelRepository
import org.fossify.messages.services.NotificationForwardListenerService
import org.fossify.messages.helpers.HeartbeatWorker
import org.fossify.messages.helpers.LowBatteryCheckWorker
import org.fossify.messages.ui.compose.theme.BrandGreen
import org.fossify.messages.ui.compose.theme.DarkOutline
import org.fossify.messages.ui.compose.theme.DarkSurface
import org.fossify.messages.ui.compose.theme.GatewayRed
import org.fossify.messages.ui.compose.theme.OutlineSoft
import org.fossify.messages.ui.compose.theme.SurfaceCard
import org.fossify.messages.ui.compose.theme.TextPrimary
import org.fossify.messages.ui.compose.theme.TextSecondary
import org.fossify.messages.ui.compose.navigation.LocalGatewayBottomPadding

@Composable
private fun FeatureCard(content: @Composable () -> Unit) {
    val dark = org.fossify.messages.ui.compose.theme.LocalGatewayDark.current
    Surface(
        shape = androidx.compose.foundation.shape.RoundedCornerShape(20.dp),
        color = if (dark) DarkSurface else SurfaceCard,
        border = BorderStroke(1.dp, if (dark) DarkOutline else OutlineSoft),
        shadowElevation = 2.dp,
        modifier = Modifier.fillMaxWidth()
    ) { Column(Modifier.padding(15.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) { content() } }
}

@Composable
private fun SettingSwitch(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    val dark = org.fossify.messages.ui.compose.theme.LocalGatewayDark.current
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 10.dp)) {
            Text(title, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = if (dark) Color.White else TextPrimary)
            Text(subtitle, fontSize = 12.sp, color = if (dark) Color(0xFF9CA3AF) else TextSecondary)
        }
        Switch(checked = checked, onCheckedChange = onChange, colors = SwitchDefaults.colors(checkedTrackColor = BrandGreen))
    }
}

@Composable
fun AutoReplyEmbeddedScreen() {
    val context = LocalContext.current
    val cfg = remember { AutoReplyConfig(context) }
    var enabled by remember { mutableStateOf(cfg.enabled) }
    var dailyLimit by remember { mutableStateOf(cfg.dailyLimit) }
    var rules by remember { mutableStateOf(cfg.rules) }
    var auditHistory by remember { mutableStateOf(org.fossify.messages.autoreply.AutoReplyHistoryStore.list(context)) }
    var editing by remember { mutableStateOf<AutoReplyRule?>(null) }
    var adding by remember { mutableStateOf(false) }
    val dark = org.fossify.messages.ui.compose.theme.LocalGatewayDark.current

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            FeatureCard {
                SettingSwitch("自动回复", "符合规则时使用本机 SIM 自动回复短信", enabled) {
                    enabled = it; cfg.enabled = it
                }
                if (cfg.lastDecision.isNotBlank()) {
                    Text("最近自动回复状态：${cfg.lastDecision}", fontSize = 12.sp, color = TextSecondary)
                }
                Text("每日上限：$dailyLimit 条", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(5, 10, 20, 50).forEach { limit ->
                        OutlinedButton(
                            onClick = { dailyLimit = limit; cfg.dailyLimit = limit },
                            contentPadding = PaddingValues(horizontal = 9.dp),
                            border = BorderStroke(1.dp, if (dailyLimit == limit) BrandGreen else if (dark) DarkOutline else OutlineSoft)
                        ) { Text("$limit", color = if (dailyLimit == limit) BrandGreen else MaterialTheme.colorScheme.onSurface, fontSize = 12.sp) }
                    }
                }
            }
        }
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("回复规则", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                Button(onClick = { adding = true }, colors = ButtonDefaults.buttonColors(containerColor = BrandGreen)) { Text("+ 新建规则") }
            }
        }
        if (rules.isEmpty()) item { FeatureCard { Text("暂无自动回复规则", color = TextSecondary, fontSize = 13.sp) } }
        items(rules.size, key = { rules[it].id }) { index ->
            val rule = rules[index]
            FeatureCard {
                SettingSwitch(rule.name.ifBlank { "未命名规则" }, "${rule.senderFilter.ifBlank { "任意号码" }} · 冷却 ${rule.formatCooldownLabel()}", rule.enabled) { checked ->
                    rules = rules.toMutableList().also { it[index] = rule.copy(enabled = checked) }; cfg.rules = rules
                }
                Text("匹配：${rule.includeKeywords.joinToString("、").ifBlank { "所有短信" }}", fontSize = 12.sp, color = TextSecondary)
                Text("回复：${rule.replyContent}", fontSize = 13.sp)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = { editing = rule }) { Text("编辑") }
                    TextButton(onClick = {
                        rules = rules.filterNot { it.id == rule.id }; cfg.rules = rules
                    }) { Text("删除", color = GatewayRed) }
                }
            }
        }
        item {
            FeatureCard {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("自动回复审计记录 (${auditHistory.size})", fontSize = 15.sp, fontWeight = FontWeight.Bold)
                    Row {
                        TextButton(onClick = { auditHistory = org.fossify.messages.autoreply.AutoReplyHistoryStore.list(context) }) { Text("刷新") }
                        if (auditHistory.isNotEmpty()) {
                            TextButton(onClick = {
                                org.fossify.messages.autoreply.AutoReplyHistoryStore.clear(context)
                                auditHistory = emptyList()
                            }) { Text("清空", color = GatewayRed) }
                        }
                    }
                }
                if (auditHistory.isEmpty()) {
                    Text("暂无自动回复触发与拦截记录", fontSize = 12.sp, color = TextSecondary)
                } else {
                    val fmt = remember { java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.getDefault()) }
                    auditHistory.take(15).forEach { rec ->
                        Surface(
                            shape = androidx.compose.foundation.shape.RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    "${fmt.format(java.util.Date(rec.timestamp))} · [${rec.status}] ${rec.ruleName}",
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text("目标：${rec.targetNumber} · 内容：${rec.replyPreview}", fontSize = 11.sp, color = TextSecondary)
                                if (rec.detail.isNotBlank()) {
                                    Text(rec.detail, fontSize = 10.5.sp, color = TextSecondary)
                                }
                            }
                        }
                    }
                }
            }
        }
        item { Spacer(Modifier.height(LocalGatewayBottomPadding.current)) }
    }

    if (adding || editing != null) {
        AutoReplyRuleDialog(
            existing = editing,
            onSave = { saved ->
                rules = rules.toMutableList().also { list ->
                    val index = list.indexOfFirst { it.id == saved.id }
                    if (index >= 0) list[index] = saved else list.add(saved)
                }
                cfg.rules = rules; adding = false; editing = null
            },
            onDismiss = { adding = false; editing = null }
        )
    }
}

@Composable
private fun AutoReplyRuleDialog(existing: AutoReplyRule?, onSave: (AutoReplyRule) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var name by remember(existing?.id) { mutableStateOf(existing?.name.orEmpty()) }
    var sender by remember(existing?.id) { mutableStateOf(existing?.senderFilter.orEmpty()) }
    var keywords by remember(existing?.id) { mutableStateOf(existing?.includeKeywords?.joinToString(",").orEmpty()) }
    var excludes by remember(existing?.id) { mutableStateOf(existing?.excludeKeywords?.joinToString(",").orEmpty()) }
    var regex by remember(existing?.id) { mutableStateOf(existing?.includeRegex.orEmpty()) }
    var reply by remember(existing?.id) { mutableStateOf(existing?.replyContent.orEmpty()) }
    var cooldown by remember(existing?.id) { mutableStateOf((existing?.rateLimitMinutes ?: 1440).toString()) }
    var delay by remember(existing?.id) { mutableStateOf((existing?.delaySeconds ?: 3).toString()) }
    var simScope by remember(existing?.id) { mutableStateOf(existing?.simScope ?: AutoReplyRule.SIM_SAME) }
    AlertDialog(
        modifier = Modifier.navigationBarsPadding(),
        onDismissRequest = onDismiss,
        title = { Text(if (existing == null) "新建回复规则" else "编辑回复规则") },
        text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(name, { name = it }, label = { Text("规则名称") }, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(sender, { sender = it }, label = { Text("发件号码（留空为任意）") }, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(keywords, { keywords = it }, label = { Text("关键词（逗号分隔）") }, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(excludes, { excludes = it }, label = { Text("排除词（逗号分隔）") }, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(regex, { regex = it }, label = { Text("匹配正则（选填）") }, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(reply, { reply = it }, label = { Text("回复内容") }, modifier = Modifier.fillMaxWidth(), minLines = 2)
            OutlinedTextField(cooldown, { cooldown = it.filter(Char::isDigit) }, label = { Text("同号码冷却分钟") }, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(delay, { delay = it.filter(Char::isDigit) }, label = { Text("回复延迟秒数") }, modifier = Modifier.fillMaxWidth())
            Text("发送卡槽", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                listOf(AutoReplyRule.SIM_SAME to "跟随接收卡", AutoReplyRule.SIM_1 to "SIM1", AutoReplyRule.SIM_2 to "SIM2").forEach { (value, label) ->
                    OutlinedButton(onClick = { simScope = value }, contentPadding = PaddingValues(horizontal = 8.dp), border = BorderStroke(1.dp, if (simScope == value) BrandGreen else OutlineSoft)) {
                        Text(label, fontSize = 11.sp, color = if (simScope == value) BrandGreen else MaterialTheme.colorScheme.onSurface)
                    }
                }
            }
        } },
        confirmButton = { Button(onClick = {
            if (reply.isBlank()) {
                Toast.makeText(context, "请填写自动回复内容", Toast.LENGTH_SHORT).show()
                return@Button
            }
            if (regex.isNotBlank() && runCatching { Regex(regex.trim()) }.isFailure) {
                Toast.makeText(context, "匹配正则表达式语法无效，请检查", Toast.LENGTH_SHORT).show()
                return@Button
            }
            onSave((existing ?: AutoReplyRule()).copy(
                name = name.trim(), senderFilter = sender.trim(),
                includeKeywords = keywords.split(',', '，').map(String::trim).filter(String::isNotBlank),
                excludeKeywords = excludes.split(',', '，').map(String::trim).filter(String::isNotBlank),
                includeRegex = regex.trim(), replyContent = reply.trim(),
                rateLimitMinutes = cooldown.toIntOrNull()?.coerceAtLeast(0) ?: 1440,
                delaySeconds = delay.toIntOrNull()?.coerceIn(0, 300) ?: 3,
                simScope = simScope
            ))
        }) { Text("保存") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}

@Composable
fun MissedCallEmbeddedScreen() {
    val context = LocalContext.current
    val cfg = remember { CallForwardConfig(context) }
    val channelRepository = remember { ChannelRepository.getInstance(context) }
    val allInstances by channelRepository.instancesFlow.collectAsState()
    val realInstances = allInstances.filterNot { it.id.startsWith("catalog:") || it.channelType == ForwardingChannels.CHANNEL_GROUP }
    var enabled by remember { mutableStateOf(cfg.enabled) }
    var notifyOnRinging by remember { mutableStateOf(cfg.notifyOnRinging) }
    var missedOnly by remember { mutableStateOf(cfg.missedCallOnly) }
    var answered by remember { mutableStateOf(cfg.forwardAnsweredCall) }
    var customTemplate by remember { mutableStateOf(cfg.customTemplate) }
    var selectedIds by remember { mutableStateOf(cfg.channelInstanceIds) }
    var hasSelection by remember { mutableStateOf(cfg.hasChannelSelection) }
    var choosingChannels by remember { mutableStateOf(false) }
    var enableOnConfirm by remember { mutableStateOf(false) }
    var enableOnChannelConfirm by remember { mutableStateOf(false) }
    val accessScope = androidx.compose.runtime.rememberCoroutineScope()
    var accessCheckRunning by remember { mutableStateOf(false) }
    var accessResult by remember { mutableStateOf<org.fossify.messages.helpers.CallAccessResult?>(null) }
    var accessJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    fun checkCallAccess(enableAfterCheck: Boolean) {
        if (accessCheckRunning) return
        accessCheckRunning = true
        accessJob = accessScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    org.fossify.messages.helpers.CallAccessDiagnostics.check(context.applicationContext)
                }
                accessResult = result
                if (enableAfterCheck) {
                    if (!result.canEnable) {
                        enabled = false; cfg.enabled = false
                        Toast.makeText(context, "来电访问检测未通过，请查看检测结果", Toast.LENGTH_LONG).show()
                    } else if (hasSelection && selectedIds.isEmpty()) {
                        enableOnChannelConfirm = true
                        choosingChannels = true
                    } else { enabled = true; cfg.enabled = true }
                }
            } finally { accessCheckRunning = false }
        }
    }
    val callPermissions = arrayOf(android.Manifest.permission.READ_PHONE_STATE, android.Manifest.permission.READ_CALL_LOG)
    fun hasCallPermissions() = callPermissions.all {
        androidx.core.content.ContextCompat.checkSelfPermission(context, it) == android.content.pm.PackageManager.PERMISSION_GRANTED
    }
    val permissionLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()
    ) {
        if (hasCallPermissions()) {
            checkCallAccess(enableAfterCheck = true)
        } else {
            enabled = false; cfg.enabled = false
            checkCallAccess(enableAfterCheck = false)
            Toast.makeText(context, "需要电话状态和通话记录权限才能获取来电号码；模拟测试不代表实际来电监听可用", Toast.LENGTH_LONG).show()
        }
    }
    val hasUnavailableSelection = hasSelection && selectedIds.any { selectedId ->
        realInstances.none { it.id == selectedId && it.enabled && it.hasDispatchConfiguration() }
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { FeatureCard {
            SettingSwitch("来电提醒", "将来电记录发送到指定推送通道", enabled) { checked ->
                if (!checked) {
                    accessJob?.cancel()
                    enabled = false; cfg.enabled = false
                } else if (!accessCheckRunning) {
                    if (!hasCallPermissions()) permissionLauncher.launch(callPermissions)
                    else checkCallAccess(enableAfterCheck = true)
                }
            }
            Text("来电号码需要电话状态、通话记录权限。已保存的自定义模板需包含 [number] 或 [caller]。模拟测试只验证推送通道。", fontSize = 12.sp, color = TextSecondary)
            Text("区分本机卡一/卡二：使用 [sim]；本机接收号码使用 [receiver]。系统不提供本机号码时，可在转发显示中填写对应卡槽号码。卡槽无法识别时显示「未知接收卡」。", fontSize = 12.sp, color = TextSecondary)
            OutlinedButton(enabled = !accessCheckRunning, onClick = {
                if (!hasCallPermissions()) permissionLauncher.launch(callPermissions)
                else checkCallAccess(enableAfterCheck = true)
            }) { Text("授权并启用来电提醒") }
            OutlinedButton(enabled = !accessCheckRunning, onClick = { checkCallAccess(enableAfterCheck = false) }) {
                Text(if (accessCheckRunning) "正在检测…" else "检测权限与通话记录访问")
            }
            accessResult?.let { Text(it.summary(), fontSize = 12.sp, color = TextSecondary) }
            SettingSwitch("来电响铃立即推送", "电话响铃第 1 秒立即推送，不等挂断（单通电话不重复推）", notifyOnRinging) {
                notifyOnRinging = it
                cfg.notifyOnRinging = it
            }
            SettingSwitch("仅未接来电", "忽略已接听和主动拒接的来电", missedOnly) { missedOnly = it; cfg.missedCallOnly = it }
            SettingSwitch("已接来电也提醒", "接听后的通话记录也发送提醒", answered) { answered = it; cfg.forwardAnsweredCall = it }
            OutlinedTextField(
                value = customTemplate,
                onValueChange = {
                    customTemplate = it
                    cfg.customTemplate = it
                },
                label = { Text("自定义提醒模板（留空使用默认模板）") },
                placeholder = { Text("例如：【来电提醒】[caller] ([number]) 卡槽：[sim]") },
                minLines = 2,
                modifier = Modifier.fillMaxWidth()
            )
        } }
        item { FeatureCard {
            Text("发送通道", fontSize = 15.sp, fontWeight = FontWeight.Bold)
            Text(
                if (!hasSelection) "全部已启用通道（兼容模式）" else realInstances.filter { it.id in selectedIds }.joinToString("、") { it.name }.ifBlank { "尚未选择通道" },
                fontSize = 12.sp,
                color = TextSecondary
            )
            if (hasUnavailableSelection) {
                Text("部分已选通道已停用、删除或配置不完整", fontSize = 11.sp, color = MaterialTheme.colorScheme.error)
            }
            OutlinedButton(onClick = { choosingChannels = true }, modifier = Modifier.fillMaxWidth()) { Text("选择通道实例") }
        } }
        item {
            Button(
                onClick = {
                    val selectedInstances = realInstances.filter { instance ->
                        instance.enabled && instance.hasDispatchConfiguration() &&
                            (if (hasSelection) instance.id in selectedIds else instance.channelType != ForwardingChannels.SMS_DIRECT)
                    }
                    val selectedInstanceTypes = realInstances
                        .filter { it.enabled && it.hasDispatchConfiguration() }
                        .mapTo(mutableSetOf()) { it.channelType }
                    val legacyChannels = if (hasSelection) {
                        emptySet()
                    } else {
                        MultiForwardConfig(context).enabledChannelIds().filterNotTo(mutableSetOf()) {
                            it in selectedInstanceTypes || it == ForwardingChannels.SMS_DIRECT
                        }
                    }
                    if (selectedInstances.isEmpty() && legacyChannels.isEmpty()) {
                        android.widget.Toast.makeText(
                            context,
                            "请先选择并启用至少一个发送通道",
                            android.widget.Toast.LENGTH_SHORT
                        ).show()
                    } else {
                        val now = System.currentTimeMillis()
                        val testBody = "【未接来电提醒·模拟测试】\n来电号码：10086（中国移动客服）\n响铃时长：25秒\n发生时间：刚刚\n接收卡槽：SIM 1"
                        legacyChannels.forEach { channel ->
                            MultiChannelForwardWorker.enqueueSingle(
                                context = context,
                                sender = "10086",
                                body = testBody,
                                receivedAt = now,
                                subscriptionId = -1,
                                uniqueId = "test-call-$now-$channel",
                                targetChannel = channel,
                                allowedChannels = setOf(channel),
                                isTest = true,
                                bodyAlreadyRendered = true
                            )
                        }
                        selectedInstances.forEach { instance ->
                            MultiChannelForwardWorker.enqueueSingle(
                                context = context,
                                sender = "10086",
                                body = testBody,
                                receivedAt = now,
                                subscriptionId = -1,
                                uniqueId = "test-call-$now-${instance.id}",
                                targetChannel = instance.channelType,
                                targetInstanceId = instance.id,
                                allowedChannels = setOf(instance.id),
                                isTest = true,
                                bodyAlreadyRendered = true
                            )
                        }
                        android.widget.Toast.makeText(
                            context,
                            "来电提醒模拟测试已提交",
                            android.widget.Toast.LENGTH_SHORT
                        ).show()
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = BrandGreen)
            ) {
                Text("模拟测试")
            }
        }
        item { Spacer(Modifier.height(LocalGatewayBottomPadding.current)) }
    }
    if (choosingChannels) {
        var selected by remember(choosingChannels) {
            mutableStateOf(
                if (hasSelection) selectedIds
                else realInstances.filter { it.enabled && it.hasDispatchConfiguration() }.map { it.id }.toSet()
            )
        }
        AlertDialog(
            modifier = Modifier.navigationBarsPadding(),
            onDismissRequest = {
                enableOnChannelConfirm = false
                choosingChannels = false
            },
            title = { Text("选择来电提醒通道") },
            text = { LazyColumn {
                if (selected.any { id -> realInstances.none { it.id == id } }) {
                    item { Text("部分已选通道已删除，点击确定将清除失效选择", color = TextSecondary) }
                }
                if (realInstances.isEmpty()) item { Text("请先添加并配置推送通道", color = TextSecondary) }
                items(realInstances, key = { it.id }) { instance ->
                    val usable = instance.enabled && instance.hasDispatchConfiguration()
                    val canToggle = usable || instance.id in selected
                    Row(
                        Modifier.fillMaxWidth().clickable(enabled = canToggle) {
                            selected = if (instance.id in selected) selected - instance.id else selected + instance.id
                        }.padding(vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = instance.id in selected,
                            enabled = canToggle,
                            onCheckedChange = { checked -> selected = if (checked && usable) selected + instance.id else selected - instance.id }
                        )
                        Column {
                            Text(instance.name, fontSize = 13.sp)
                            Text(
                                when {
                                    !instance.enabled -> "已停用"
                                    !instance.hasDispatchConfiguration() -> "配置不完整"
                                    else -> getInstanceSummary(instance)
                                },
                                fontSize = 11.sp,
                                color = TextSecondary
                            )
                        }
                    }
                }
            } },
            confirmButton = { Button(onClick = {
                val retained = selected.intersect(realInstances.map { it.id }.toSet())
                selectedIds = retained
                hasSelection = true
                cfg.channelInstanceIds = retained
                if (retained.isEmpty()) {
                    enabled = false; cfg.enabled = false
                } else if (enableOnChannelConfirm) {
                    enabled = true; cfg.enabled = true
                }
                enableOnChannelConfirm = false
                choosingChannels = false
            }) { Text("确定") } },
            dismissButton = { TextButton(onClick = { enableOnChannelConfirm = false; choosingChannels = false }) { Text("取消") } }
        )
    }
}

@Composable
fun LowBatteryEmbeddedScreen() {
    val context = LocalContext.current
    val cfg = context.config
    val channelRepository = remember { ChannelRepository.getInstance(context) }
    val allInstances by channelRepository.instancesFlow.collectAsState()
    val realInstances = allInstances.filterNot { it.id.startsWith("catalog:") || it.channelType == ForwardingChannels.CHANNEL_GROUP }
    var enabled by remember { mutableStateOf(cfg.enableLowBatteryReminder) }
    var enablePowerDisconnect by remember { mutableStateOf(cfg.enablePowerDisconnectReminder) }
    var enableSimHealth by remember { mutableStateOf(cfg.enableSimHealthAlert) }
    var threshold by remember { mutableStateOf(cfg.lowBatteryThreshold) }
    val phonePermLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            org.fossify.messages.helpers.HardwareAlertManager.resetKnownSimBaselineToCurrent(context.applicationContext)
        }
    }
    var deviceName by remember { mutableStateOf(cfg.lowBatteryDeviceName) }
    var selectedIds by remember { mutableStateOf(cfg.lowBatteryChannelInstanceIds) }
    var hasSelection by remember { mutableStateOf(cfg.hasLowBatteryInstanceSelection) }
    var choosingChannels by remember { mutableStateOf(false) }
    var enableOnConfirm by remember { mutableStateOf(false) }
    val testScope = androidx.compose.runtime.rememberCoroutineScope()
    var testSending by remember { mutableStateOf(false) }
    var testStatus by remember { mutableStateOf("") }
    val hasUnavailableSelection = hasSelection && selectedIds.any { selectedId ->
        realInstances.none { it.id == selectedId && it.enabled && it.hasDispatchConfiguration() }
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { FeatureCard {
            SettingSwitch("电量提醒", "电量低于阈值时发送一次提醒", enabled) { checked ->
                if (checked && hasSelection && selectedIds.isEmpty()) {
                    enableOnConfirm = true
                    choosingChannels = true
                } else {
                    enabled = checked; cfg.enableLowBatteryReminder = checked
                    if (!checked) cfg.lowBatteryLastNotifiedLevel = -1
                    LowBatteryCheckWorker.sync(context.applicationContext)
                }
            }
            Text("提醒电量：$threshold%", fontSize = 14.sp, fontWeight = FontWeight.Bold)
            Slider(value = threshold.toFloat(), onValueChange = { threshold = it.toInt() }, onValueChangeFinished = {
                cfg.lowBatteryThreshold = threshold; cfg.lowBatteryLastNotifiedLevel = -1
            }, valueRange = 5f..50f, steps = 44)
            SettingSwitch("外接电源断开告警", "拔掉充电器满 3 分钟告警，恢复供电同步发送恢复通知", enablePowerDisconnect) { checked ->
                enablePowerDisconnect = checked
                cfg.enablePowerDisconnectReminder = checked
                LowBatteryCheckWorker.sync(context.applicationContext)
                if (checked) {
                    org.fossify.messages.services.SmsKeepAliveService.ensureStarted(context.applicationContext)
                } else {
                    org.fossify.messages.services.SmsKeepAliveService.stop(context.applicationContext)
                }
            }
            SettingSwitch("SIM 卡掉卡 / 无服务告警", "在位 SIM 卡掉卡或持续无服务满 5 分钟告警（自动忽略空卡槽与飞行模式）", enableSimHealth) { checked ->
                enableSimHealth = checked
                cfg.enableSimHealthAlert = checked
                if (checked) {
                    if (androidx.core.content.ContextCompat.checkSelfPermission(
                            context,
                            android.Manifest.permission.READ_PHONE_STATE
                        ) != android.content.pm.PackageManager.PERMISSION_GRANTED
                    ) {
                        phonePermLauncher.launch(android.Manifest.permission.READ_PHONE_STATE)
                    } else {
                        org.fossify.messages.helpers.HardwareAlertManager.resetKnownSimBaselineToCurrent(context.applicationContext)
                    }
                    org.fossify.messages.services.SmsKeepAliveService.ensureStarted(context.applicationContext)
                } else {
                    org.fossify.messages.services.SmsKeepAliveService.stop(context.applicationContext)
                }
                LowBatteryCheckWorker.sync(context.applicationContext)
            }
        } }
        item { FeatureCard {
            OutlinedTextField(
                value = deviceName,
                onValueChange = { value ->
                    if (value.length <= 64) {
                        deviceName = value
                    }
                },
                label = { Text(stringResource(R.string.low_battery_device_name_label)) },
                placeholder = { Text(stringResource(R.string.low_battery_device_name_hint)) },
                supportingText = { Text("点击确定保存，最多64个字符；留空时不显示设备名称") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Button(
                onClick = {
                    cfg.lowBatteryDeviceName = deviceName
                    deviceName = cfg.lowBatteryDeviceName
                    Toast.makeText(context, "设备名称已保存", Toast.LENGTH_SHORT).show()
                },
                modifier = Modifier.fillMaxWidth()
            ) { Text("确定") }

        } }
        item { FeatureCard {
            Text("发送通道", fontSize = 15.sp, fontWeight = FontWeight.Bold)
            Text(
                when {
                    !hasSelection && cfg.lowBatteryChannels.isEmpty() -> "默认推送至全部已启用网络通道（不含短信直发）"
                    !hasSelection -> "沿用经典版通道选择"
                    else -> realInstances.filter { it.id in selectedIds }.joinToString("、") { it.name }.ifBlank { "尚未选择通道" }
                },
                fontSize = 12.sp,
                color = TextSecondary
            )
            if (hasUnavailableSelection) {
                Text("部分已选通道已停用、删除或配置不完整", fontSize = 11.sp, color = MaterialTheme.colorScheme.error)
            }
            OutlinedButton(onClick = { choosingChannels = true }, modifier = Modifier.fillMaxWidth()) { Text("选择通道实例") }
        } }
        item { FeatureCard {
            Button(enabled = !testSending, modifier = Modifier.fillMaxWidth(), onClick = {
                val targets = realInstances.filter { it.id in selectedIds && it.enabled && it.hasDispatchConfiguration() }
                if (!hasSelection || targets.isEmpty() || hasUnavailableSelection) {
                    testStatus = "请先在上方选择已启用且配置完整的通道实例"
                } else if (deviceName != cfg.lowBatteryDeviceName) {
                    testStatus = "设备名称尚未保存，请先点击确定"
                } else {
                    testSending = true
                    testScope.launch {
                        try {
                            val battery = TemplateDataRetriever.batterySnapshot(context)
                            val body = buildString {
                                append("【电量提醒测试】\n")
                                if (cfg.lowBatteryDeviceName.isNotBlank()) append("设备：${cfg.lowBatteryDeviceName}\n")
                                append("当前电量：${battery.percent}\n提醒阈值：$threshold%\n这是手动测试，不代表低电量事件。")
                            }
                            val appContext = context.applicationContext
                            withContext(Dispatchers.IO) {
                                val eventId = "low-battery-test-${java.util.UUID.randomUUID()}"
                                val now = System.currentTimeMillis()
                                targets.forEach { instance ->
                                    MultiChannelForwardWorker.enqueueSingle(
                                        context = appContext,
                                        sender = appContext.getString(R.string.low_battery_system_sender),
                                        body = body, receivedAt = now, subscriptionId = -1,
                                        uniqueId = "$eventId-${instance.id}", targetChannel = instance.channelType,
                                        allowedChannels = setOf(instance.id), targetInstanceId = instance.id,
                                        isTest = true,
                                        bodyAlreadyRendered = true
                                    )
                                }
                            }
                            testStatus = "已提交 ${targets.size} 个通道的测试任务；请在大盘最近记录查看处理结果。提交不代表送达。"
                        } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel
                        } catch (_: Exception) {
                            testStatus = "测试任务提交未完成，部分任务可能已入队，请先检查最近记录。"
                        } finally { testSending = false }
                    }
                }
            }) { Text(if (testSending) "提交中…" else "测试发送") }
            Text("按当前已保存的设备名称和所选通道发送，不受电量阈值限制，也不修改正式提醒状态。", fontSize = 11.sp, color = TextSecondary)
            if (testStatus.isNotBlank()) Text(testStatus, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface)
        } }
        item { Spacer(Modifier.height(LocalGatewayBottomPadding.current)) }
    }
    if (choosingChannels) {
        var selected by remember(choosingChannels) {
            mutableStateOf(
                if (hasSelection) selectedIds
                else realInstances.filter { it.enabled && it.hasDispatchConfiguration() }.map { it.id }.toSet()
            )
        }
        AlertDialog(
            modifier = Modifier.navigationBarsPadding(),
            onDismissRequest = { enableOnConfirm = false; choosingChannels = false },
            title = { Text("选择发送通道") },
            text = { LazyColumn {
                if (selected.any { id -> realInstances.none { it.id == id } }) {
                    item { Text("部分已选通道已删除，点击确定将清除失效选择", color = TextSecondary) }
                }
                if (realInstances.isEmpty()) item { Text("请先添加并配置推送通道", color = TextSecondary) }
                items(realInstances, key = { it.id }) { instance ->
                    val usable = instance.enabled && instance.hasDispatchConfiguration()
                    val canToggle = usable || instance.id in selected
                    Row(Modifier.fillMaxWidth().clickable(enabled = canToggle) { selected = if (instance.id in selected) selected - instance.id else selected + instance.id }.padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = instance.id in selected, enabled = canToggle, onCheckedChange = { checked -> selected = if (checked && usable) selected + instance.id else selected - instance.id })
                        Column {
                            Text(instance.name, fontSize = 13.sp)
                            Text(
                                when {
                                    !instance.enabled -> "已停用"
                                    !instance.hasDispatchConfiguration() -> "配置不完整"
                                    else -> getInstanceSummary(instance)
                                },
                                fontSize = 11.sp,
                                color = TextSecondary
                            )
                        }
                    }
                }
            } },
            confirmButton = { Button(onClick = {
                val retained = selected.intersect(realInstances.map { it.id }.toSet())
                selectedIds = retained
                hasSelection = true
                cfg.lowBatteryChannelInstanceIds = retained
                if (retained.isEmpty()) { enabled = false; cfg.enableLowBatteryReminder = false }
                else if (enableOnConfirm) { enabled = true; cfg.enableLowBatteryReminder = true }
                enableOnConfirm = false
                LowBatteryCheckWorker.sync(context.applicationContext); choosingChannels = false
            }) { Text("确定") } },
            dismissButton = { TextButton(onClick = { enableOnConfirm = false; choosingChannels = false }) { Text("取消") } }
        )
    }
}

@Composable
fun AutofillEmbeddedScreen() {
    val context = LocalContext.current
    val cfg = remember { AutofillConfig(context) }
    var enabled by remember { mutableStateOf(cfg.enabled) }
    var copyToClipboard by remember { mutableStateOf(cfg.copyToClipboard) }
    var floatingPill by remember { mutableStateOf(cfg.enableFloatingPill) }
    var autoSubmit by remember { mutableStateOf(cfg.autoSubmit) }
    var a11yRunning by remember {
        mutableStateOf(org.fossify.messages.autofill.SmsAutofillAccessibilityService.isServiceRunning(context))
    }
    var canDrawOverlay by remember {
        mutableStateOf(android.provider.Settings.canDrawOverlays(context))
    }
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                a11yRunning = org.fossify.messages.autofill.SmsAutofillAccessibilityService.isServiceRunning(context)
                canDrawOverlay = android.provider.Settings.canDrawOverlays(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            FeatureCard {
                SettingSwitch("验证码自动复制、填充与提示", "识别短信验证码，按下方设置自动写入剪贴板、悬浮提示或无障碍填充", enabled) {
                    enabled = it
                    cfg.enabled = it
                }
                Text(if (canDrawOverlay) "悬浮窗权限：已允许" else "悬浮窗权限：未允许，胶囊提示不可用", fontSize = 12.sp)
                Text(if (a11yRunning) "无障碍填充服务：运行中" else "无障碍填充服务：未开启（开启后可自动填入当前焦点输入框）", fontSize = 12.sp, color = if (a11yRunning) BrandGreen else TextSecondary)
                OutlinedButton(
                    onClick = {
                        runCatching {
                            context.startActivity(android.content.Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS))
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(if (a11yRunning) "管理无障碍填充服务" else "去开启无障碍自动填充服务")
                }
                SettingSwitch("写入剪贴板", "识别成功后可直接在其他应用粘贴", copyToClipboard) {
                    copyToClipboard = it
                    cfg.copyToClipboard = it
                }
                SettingSwitch("悬浮胶囊", "在其他应用上层显示验证码提示", floatingPill) { checked ->
                    floatingPill = checked
                    cfg.enableFloatingPill = checked
                    if (checked && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M &&
                        !android.provider.Settings.canDrawOverlays(context)
                    ) {
                        context.startActivity(
                            android.content.Intent(
                                android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                android.net.Uri.parse("package:${context.packageName}")
                            )
                        )
                    }
                }
                SettingSwitch("无障碍填充后自动点击提交", "自动填入输入框后延迟 0.5 秒尝试点击登录/确定/下一步按钮", autoSubmit) {
                    autoSubmit = it
                    cfg.autoSubmit = it
                }
                if (org.fossify.messages.helpers.DeviceCompatHelper.isHarmonyOsOrContainer()) {
                    Text(
                        "💡 鸿蒙 / 卓易通环境提示：若在鸿蒙 NEXT 卓易通容器内运行，安卓无障碍与悬浮窗仅对容器内安卓应用生效，无法跨越容器边界自动填充鸿蒙原生应用；推荐开启「写入剪贴板」直接在原生应用中粘贴验证码。",
                        fontSize = 11.5.sp,
                        color = TextSecondary
                    )
                }
            }
        }
        item { Spacer(Modifier.height(LocalGatewayBottomPadding.current)) }
    }
}

@Composable
fun HeartbeatEmbeddedScreen() {
    val context = LocalContext.current
    val cfg = remember { HeartbeatConfig(context) }
    var enabled by remember { mutableStateOf(cfg.enabled) }
    var intervalHours by remember { mutableStateOf(cfg.intervalHours) }
    var heartbeatTemplate by remember { mutableStateOf(cfg.customTemplate) }
    val channelConfig = remember { MultiForwardConfig(context) }
    val channelRepository = remember { ChannelRepository.getInstance(context) }
    val allInstances by channelRepository.instancesFlow.collectAsState()
    val enabledInstances = allInstances.filter {
        it.enabled && !it.id.startsWith("catalog:") && it.hasDispatchConfiguration()
    }
    val realInstances = allInstances.filterNot { it.id.startsWith("catalog:") || it.channelType == ForwardingChannels.CHANNEL_GROUP }
    var selectedIds by remember { mutableStateOf(cfg.channelInstanceIds) }
    var hasSelection by remember { mutableStateOf(cfg.hasChannelSelection) }
    var choosingChannels by remember { mutableStateOf(false) }
    var enableOnConfirm by remember { mutableStateOf(false) }
    val hasUnavailableSelection = hasSelection && selectedIds.any { selectedId ->
        realInstances.none { it.id == selectedId && it.enabled && it.hasDispatchConfiguration() }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            FeatureCard {
                SettingSwitch("定时心跳", "周期发送设备状态，确认手机仍在线", enabled) { checked ->
                    val defaultTargetsExist = enabledInstances.any { it.channelType != ForwardingChannels.SMS_DIRECT } ||
                        channelConfig.enabledChannelIds().any { it != ForwardingChannels.SMS_DIRECT }
                    if (checked && hasSelection && selectedIds.isEmpty()) {
                        enableOnConfirm = true
                        choosingChannels = true
                        return@SettingSwitch
                    }
                    val hasTarget = if (hasSelection) {
                        enabledInstances.any { it.id in selectedIds }
                    } else {
                        defaultTargetsExist
                    }
                    if (checked && !hasTarget) {
                        android.widget.Toast.makeText(context, "请先启用至少一个发送通道", android.widget.Toast.LENGTH_SHORT).show()
                    } else {
                        enabled = checked
                        cfg.enabled = checked
                        HeartbeatWorker.sync(context.applicationContext, forceUpdate = true)
                    }
                }
                OutlinedTextField(
                    value = heartbeatTemplate,
                    onValueChange = { heartbeatTemplate = it },
                    label = { Text("报活自定义模板") },
                    supportingText = { Text("留空使用默认格式。变量：{{DEVICE_NAME}} {{BATTERY}} {{NETWORK}} {{TRAFFIC}} {{SIM1}} {{SIM2}} {{UPTIME}} {{TIME}}") },
                    modifier = Modifier.fillMaxWidth(), minLines = 3
                )
                Button(onClick = {
                    cfg.customTemplate = heartbeatTemplate
                    Toast.makeText(context, "报活模板已保存", Toast.LENGTH_SHORT).show()
                }) { Text("确定保存模板") }
                Text("发送周期：每 $intervalHours 小时", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    listOf(1, 3, 6, 12, 24).forEach { hours ->
                        OutlinedButton(
                            onClick = {
                                intervalHours = hours
                                cfg.intervalHours = hours
                                if (enabled) HeartbeatWorker.sync(context.applicationContext, forceUpdate = true)
                            },
                            contentPadding = PaddingValues(horizontal = 8.dp),
                            border = BorderStroke(1.dp, if (intervalHours == hours) BrandGreen else OutlineSoft)
                        ) {
                            Text("$hours", fontSize = 11.sp, color = if (intervalHours == hours) BrandGreen else MaterialTheme.colorScheme.onSurface)
                        }
                    }
                }
                Text("发送通道", fontSize = 15.sp, fontWeight = FontWeight.Bold)
                Text(
                    if (!hasSelection) "全部已启用通道（兼容模式）"
                    else realInstances.filter { it.id in selectedIds }.joinToString("、") { it.name }
                        .ifBlank { "尚未选择通道" },
                    fontSize = 12.sp,
                    color = TextSecondary
                )
                if (hasUnavailableSelection) {
                    Text(
                        "部分已选通道已停用或删除；心跳仅发送到仍可用的实例",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                OutlinedButton(
                    onClick = { choosingChannels = true },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("选择通道实例") }
                Button(
                    onClick = {
                        val targetInstances = enabledInstances.filter {
                            if (hasSelection) it.id in selectedIds else it.channelType != ForwardingChannels.SMS_DIRECT
                        }
                        val instanceTypes = enabledInstances.mapTo(mutableSetOf()) { it.channelType }
                        val legacyChannels = if (hasSelection) emptySet() else {
                            channelConfig.enabledChannelIds().filterNotTo(mutableSetOf()) {
                                it in instanceTypes || it == ForwardingChannels.SMS_DIRECT
                            }
                        }
                        if (targetInstances.isEmpty() && legacyChannels.isEmpty()) {
                            android.widget.Toast.makeText(
                                context,
                                if (hasSelection) {
                                    "已选择的心跳通道均已停用或删除，请重新选择"
                                } else {
                                    "请先启用至少一个发送通道"
                                },
                                android.widget.Toast.LENGTH_SHORT
                            ).show()
                        } else {
                            val now = System.currentTimeMillis()
                            val uptimeMillis = android.os.SystemClock.elapsedRealtime()
                            val uptimeHours = java.util.concurrent.TimeUnit.MILLISECONDS.toHours(uptimeMillis)
                            val rx = android.net.TrafficStats.getTotalRxBytes()
                            val tx = android.net.TrafficStats.getTotalTxBytes()
                            val traffic = if (rx < 0L || tx < 0L) {
                                "设备不支持统计"
                            } else {
                                "接收 ${formatHeartbeatBytes(rx)} · 发送 ${formatHeartbeatBytes(tx)}"
                            }
                            val body = HeartbeatWorker.buildReport(context, channelConfig, now)
                            targetInstances.forEach { instance ->
                                MultiChannelForwardWorker.enqueueSingle(
                                    context = context,
                                    sender = "设备心跳",
                                    body = body,
                                    receivedAt = now,
                                    subscriptionId = -1,
                                    uniqueId = "test-heartbeat-$now-${instance.id}",
                                    targetChannel = instance.channelType,
                                    targetInstanceId = instance.id,
                                    allowedChannels = setOf(instance.id),
                                    isTest = true,
                                    bodyAlreadyRendered = true
                                )
                            }
                            legacyChannels.forEach { channel ->
                                MultiChannelForwardWorker.enqueueSingle(
                                    context = context,
                                    sender = "设备心跳",
                                    body = body,
                                    receivedAt = now,
                                    subscriptionId = -1,
                                    uniqueId = "test-heartbeat-$now-$channel",
                                    targetChannel = channel,
                                    allowedChannels = setOf(channel),
                                    isTest = true,
                                    bodyAlreadyRendered = true
                                )
                            }
                            android.widget.Toast.makeText(context, "心跳模拟测试已提交", android.widget.Toast.LENGTH_SHORT).show()
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = BrandGreen)
                ) {
                    Text("模拟测试")
                }
            }
        }
        item { Spacer(Modifier.height(LocalGatewayBottomPadding.current)) }
    }
    if (choosingChannels) {
        var selected by remember(choosingChannels) {
            mutableStateOf(if (hasSelection) selectedIds else enabledInstances.map { it.id }.toSet())
        }
        AlertDialog(
            modifier = Modifier.navigationBarsPadding(),
            onDismissRequest = { enableOnConfirm = false; choosingChannels = false },
            title = { Text("选择心跳发送通道") },
            text = {
                LazyColumn {
                    if (selected.any { id -> realInstances.none { it.id == id } }) {
                        item { Text("部分已选通道已删除，点击确定将清除失效选择", color = TextSecondary) }
                    }
                    if (realInstances.isEmpty()) {
                        item { Text("请先添加并配置推送通道", color = TextSecondary) }
                    }
                    items(realInstances, key = { it.id }) { instance ->
                        val usable = instance.enabled && instance.hasDispatchConfiguration()
                        val canToggle = usable || instance.id in selected
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable(enabled = canToggle) {
                                    selected = if (instance.id in selected) selected - instance.id else selected + instance.id
                                }
                                .padding(vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = instance.id in selected,
                                enabled = canToggle,
                                onCheckedChange = { checked ->
                                    selected = if (checked && usable) selected + instance.id else selected - instance.id
                                }
                            )
                            Column {
                                Text(instance.name, fontSize = 13.sp)
                                Text(
                                    when {
                                        !instance.enabled -> "已停用"
                                        !instance.hasDispatchConfiguration() -> "配置不完整"
                                        else -> getInstanceSummary(instance)
                                    },
                                    fontSize = 11.sp,
                                    color = TextSecondary
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    val retained = selected.intersect(realInstances.map { it.id }.toSet())
                    selectedIds = retained
                    hasSelection = true
                    cfg.channelInstanceIds = retained
                    if (retained.isEmpty()) {
                        enabled = false
                        cfg.enabled = false
                    } else if (enableOnConfirm) {
                        enabled = true
                        cfg.enabled = true
                    }
                    enableOnConfirm = false
                    HeartbeatWorker.sync(context.applicationContext, forceUpdate = true)
                    choosingChannels = false
                }) { Text("确定") }
            },
            dismissButton = {
                TextButton(onClick = { enableOnConfirm = false; choosingChannels = false }) { Text("取消") }
            }
        )
    }
}

private fun formatHeartbeatBytes(bytes: Long): String {
    if (bytes < 1024L) return "$bytes B"
    val units = arrayOf("KB", "MB", "GB", "TB")
    var value = bytes.toDouble() / 1024.0
    var unitIndex = 0
    while (value >= 1024.0 && unitIndex < units.lastIndex) {
        value /= 1024.0
        unitIndex++
    }
    return String.format(java.util.Locale.getDefault(), "%.1f %s", value, units[unitIndex])
}

@Composable
fun ClassicFeatureEntryScreen(
    title: String,
    description: String,
    buttonText: String,
    activityClass: Class<*>,
) {
    val context = LocalContext.current
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            FeatureCard {
                Text(title, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                Text(description, fontSize = 12.sp, color = TextSecondary)
                Button(
                    onClick = {
                        context.startActivity(android.content.Intent(context, activityClass))
                    },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = BrandGreen)
                ) {
                    Text(buttonText)
                }
            }
        }
        item { Spacer(Modifier.height(LocalGatewayBottomPadding.current)) }
    }
}

private val PRESET_NOTIFICATION_APPS = listOf(
    "com.android.mms" to "系统短信 (原生/小米/魅族)",
    "com.vivo.message" to "vivo/iQOO 系统信息",
    "com.oplus.mms" to "OPPO/一加/Realme 欢太信息",
    "com.coloros.mms" to "OPPO/ColorOS 短信",
    "com.oneplus.mms" to "一加短信",
    "com.meizu.mms" to "魅族 Flyme 短信",
    "com.huawei.message" to "华为系统信息",
    "com.hihonor.mms" to "荣耀系统信息",
    "com.samsung.android.messaging" to "三星系统信息",
    "com.google.android.apps.messaging" to "Google 信息",
    "com.tencent.mm" to "微信",
    "com.eg.android.AlipayGphone" to "支付宝",
    "com.tencent.mobileqq" to "QQ",
    "com.tencent.wework" to "企业微信",
    "com.alibaba.android.rimet" to "钉钉",
    "com.ss.android.lark" to "飞书",
    "com.unionpay" to "云闪付",
    "com.jingdong.app.mall" to "京东",
    "com.taobao.taobao" to "淘宝"
)

@Composable
fun NotificationForwardEmbeddedScreen() {
    val context = LocalContext.current
    val cfg = remember { NotificationForwardConfig(context) }
    var enabled by remember { mutableStateOf(cfg.enabled) }
    var ignoreOngoing by remember { mutableStateOf(cfg.ignoreOngoing) }
    var saveSms by remember { mutableStateOf(cfg.saveSystemSms) }
    var forwardSms by remember { mutableStateOf(cfg.forwardSystemSms) }
    var skipSystemSmsWhenDefault by remember { mutableStateOf(cfg.skipSystemSmsWhenDefault) }
    var targetPackages by remember { mutableStateOf(cfg.targetPackageNames) }
    var selectedIds by remember { mutableStateOf(cfg.channelInstanceIds) }
    var hasPermission by remember { mutableStateOf(NotificationForwardListenerService.isPermissionGranted(context)) }
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                hasPermission = NotificationForwardListenerService.isPermissionGranted(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val channelRepo = remember { ChannelRepository.getInstance(context) }
    val instances by channelRepo.instancesFlow.collectAsState()
    val realInstances = remember(instances) {
        instances.filterNot { it.id.startsWith("catalog:") || it.channelType == ForwardingChannels.CHANNEL_GROUP }
    }

    var choosingChannels by remember { mutableStateOf(false) }
    var enableOnConfirm by remember { mutableStateOf(false) }
    var choosingPackages by remember { mutableStateOf(false) }
    var customPackageInput by remember { mutableStateOf("") }
    var customTemplate by remember { mutableStateOf(cfg.customTemplate) }
    var appRoutes by remember { mutableStateOf(cfg.appRoutes) }
    var addingAppRoute by remember { mutableStateOf(false) }

    val dark = org.fossify.messages.ui.compose.theme.LocalGatewayDark.current

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // 权限状态提示卡片
        item {
            FeatureCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(
                            text = if (hasPermission) "✅ 通知监听权限已授予" else "⚠️ 未授予通知监听使用权",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (hasPermission) BrandGreen else Color(0xFFEAB308)
                        )
                        Spacer(modifier = Modifier.height(3.dp))
                        Text(
                            text = if (hasPermission) "系统通知栏监听服务处于就绪状态" else "Android 系统要求必须手动在系统设置中允许本应用读取通知",
                            fontSize = 12.sp,
                            color = if (dark) Color(0xFF9CA3AF) else TextSecondary
                        )
                    }
                    OutlinedButton(
                        onClick = {
                            NotificationForwardListenerService.requestPermission(context)
                            hasPermission = NotificationForwardListenerService.isPermissionGranted(context)
                        }
                    ) {
                        Text(if (hasPermission) "重新检查" else "去授权")
                    }
                }
            }
        }

        // 功能总开关卡片
        item {
            FeatureCard {
                SettingSwitch(
                    title = "通知栏转发",
                    subtitle = "总开关。关闭后停止通知入库和通知转发，正常短信广播不受影响",
                    checked = enabled
                ) { checked ->
                    if (checked && !hasPermission) {
                        Toast.makeText(context, "请先授予通知监听权限", Toast.LENGTH_SHORT).show()
                        NotificationForwardListenerService.requestPermission(context)
                        return@SettingSwitch
                    }
                    if (checked && selectedIds.isEmpty() && !saveSms && !forwardSms) {
                        enableOnConfirm = true
                        choosingChannels = true
                        return@SettingSwitch
                    }
                    enabled = checked
                    cfg.enabled = checked
                }

                SettingSwitch(
                    title = "过滤常驻通知",
                    subtitle = "自动忽略音乐播放、后台下载、计步器等非交互式常驻通知",
                    checked = ignoreOngoing
                ) { checked ->
                    ignoreOngoing = checked
                    cfg.ignoreOngoing = checked
                }

                SettingSwitch(
                    title = "保存系统短信通知到会话",
                    subtitle = "仅处理已选短信应用。需打开通知栏转发总开关。",
                    checked = saveSms
                ) { saveSms = it; cfg.saveSystemSms = it }
                SettingSwitch(
                    title = "按短信规则转发系统短信通知",
                    subtitle = "使用短信规则和短信通道，独立于保存开关。需打开通知栏转发总开关。",
                    checked = forwardSms
                ) { forwardSms = it; cfg.forwardSystemSms = it }
                SettingSwitch(
                    title = "默认短信正常时跳过系统短信通知",
                    subtitle = "开启后：若本应用已正常持有默认短信权限，自动忽略系统信息通知防重复；若被系统夺回默认权限，则自动通过通知兜底转发",
                    checked = skipSystemSmsWhenDefault
                ) { checked ->
                    skipSystemSmsWhenDefault = checked
                    cfg.skipSystemSmsWhenDefault = checked
                }
            }
        }

        // 系统短信通知兜底快捷卡片（专治 vivo/OPPO/魅族系统夺权与飞信通知）
        item {
            FeatureCard {
                Text("🛡️ 系统短信通知监听兜底（防夺权模式）", fontSize = 15.sp, fontWeight = FontWeight.Bold)
                Text(
                    "针对 vivo/iQOO、OPPO/ColorOS、魅族/Flyme 等频繁自动将默认短信切换回系统「信息」、或验证码仅在通知栏弹出的机型：一键将主流品牌系统短信包名加入监听列表，请按需开启上方保存或转发开关。",
                    fontSize = 12.sp,
                    color = if (dark) Color(0xFF9CA3AF) else TextSecondary
                )
                val allSysIncluded = NotificationForwardConfig.SYSTEM_SMS_PACKAGES.all { it in targetPackages }
                OutlinedButton(
                    onClick = {
                        val merged = targetPackages + NotificationForwardConfig.SYSTEM_SMS_PACKAGES
                        targetPackages = merged
                        cfg.targetPackageNames = merged
                        skipSystemSmsWhenDefault = true
                        cfg.skipSystemSmsWhenDefault = true
                        Toast.makeText(context, "已加入全部主流系统短信应用包名并开启防重保护", Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(if (allSysIncluded) "✅ 已包含全部系统短信兜底包名（点击刷新）" else "一键开启系统短信通知兜底包名")
                }
            }
        }

        // 监听应用列表卡片
        item {
            FeatureCard {
                Text("监听目标应用", fontSize = 15.sp, fontWeight = FontWeight.Bold)
                val summaryText = if (targetPackages.isEmpty()) {
                    "未配置任何监听目标（不会转发通知）"
                } else {
                    targetPackages.joinToString("、") { pkg ->
                        PRESET_NOTIFICATION_APPS.firstOrNull { it.first == pkg }?.second ?: pkg
                    }
                }
                Text(
                    summaryText,
                    fontSize = 12.sp,
                    color = if (dark) Color(0xFF9CA3AF) else TextSecondary,
                    maxLines = 3
                )
                OutlinedButton(
                    onClick = { choosingPackages = true },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("选择目标应用 (${targetPackages.size})")
                }
            }
        }

        // 推送通道卡片
        item {
            FeatureCard {
                Text("转发推送通道", fontSize = 15.sp, fontWeight = FontWeight.Bold)
                val channelSummary = if (selectedIds.isEmpty()) {
                    "尚未选择通道"
                } else {
                    realInstances.filter { it.id in selectedIds }.joinToString("、") { it.name }.ifBlank { "尚未选择通道" }
                }
                Text(
                    channelSummary,
                    fontSize = 12.sp,
                    color = if (dark) Color(0xFF9CA3AF) else TextSecondary
                )
                OutlinedButton(
                    onClick = { choosingChannels = true },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("选择通道实例 (${selectedIds.size})")
                }
            }
        }

        // 按应用独立路由规则卡片
        item {
            FeatureCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text("🔀 按应用独立路由规则（可选）", fontSize = 15.sp, fontWeight = FontWeight.Bold)
                        Text(
                            "为特定 App 单独配置关键词过滤与专属通道实例（如：微信收款→财务群，监控 App→运维飞书）；未配置独立路由的应用走上方全局通道。",
                            fontSize = 12.sp,
                            color = if (dark) Color(0xFF9CA3AF) else TextSecondary
                        )
                    }
                    OutlinedButton(onClick = { addingAppRoute = true }) {
                        Text("+ 添加")
                    }
                }
                if (appRoutes.isNotEmpty()) {
                    appRoutes.forEach { route ->
                        val appLabel = PRESET_NOTIFICATION_APPS.firstOrNull { it.first == route.packageName }?.second ?: route.packageName
                        val chNames = realInstances.filter { it.id in route.channelInstanceIds }.joinToString("、") { it.name }.ifBlank { "沿用全局通道" }
                        Surface(
                            shape = androidx.compose.foundation.shape.RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f).padding(end = 6.dp)) {
                                    Text("$appLabel (${route.packageName})", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                                    Text(
                                        "关键词：${route.includeKeyword.ifBlank { "全部通知" }} · 通道：$chNames",
                                        fontSize = 11.sp,
                                        color = TextSecondary
                                    )
                                }
                                TextButton(onClick = {
                                    val updated = appRoutes.filterNot { it.packageName == route.packageName }
                                    appRoutes = updated
                                    cfg.appRoutes = updated
                                }) {
                                    Text("移除", color = GatewayRed, fontSize = 11.5.sp)
                                }
                            }
                        }
                    }
                }
            }
        }

        // 自定义消息模板卡片
        item {
            FeatureCard {
                Text("📝 转发消息模板", fontSize = 15.sp, fontWeight = FontWeight.Bold)
                Text(
                    "支持变量：{{APP_NAME}} {{TITLE}} {{CONTENT}} {{TIME}} {{PACKAGE}}",
                    fontSize = 12.sp,
                    color = if (dark) Color(0xFF9CA3AF) else TextSecondary
                )
                OutlinedTextField(
                    value = customTemplate,
                    onValueChange = {
                        customTemplate = it
                        cfg.customTemplate = it
                    },
                    label = { Text("通知消息模板") },
                    minLines = 3,
                    modifier = Modifier.fillMaxWidth()
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val variables = listOf(
                        "{{APP_NAME}}" to "应用名",
                        "{{TITLE}}" to "通知标题",
                        "{{CONTENT}}" to "通知内容",
                        "{{TIME}}" to "通知时间",
                        "{{PACKAGE}}" to "应用包名"
                    )
                    variables.forEach { (tag, label) ->
                        Surface(
                            shape = androidx.compose.foundation.shape.RoundedCornerShape(8.dp),
                            color = if (dark) Color(0xFF22262B) else Color(0xFFF1F5F9),
                            border = BorderStroke(1.dp, if (dark) Color(0xFF374151) else Color(0xFFE2E8F0)),
                            modifier = Modifier.clickable {
                                customTemplate += tag
                                cfg.customTemplate = customTemplate
                            }
                        ) {
                            Text(
                                text = "+ $tag ($label)",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                color = BrandGreen,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }
                    Surface(
                        shape = androidx.compose.foundation.shape.RoundedCornerShape(8.dp),
                        color = if (dark) Color(0xFF22262B) else Color(0xFFF1F5F9),
                        border = BorderStroke(1.dp, if (dark) Color(0xFF374151) else Color(0xFFE2E8F0)),
                        modifier = Modifier.clickable {
                            customTemplate = NotificationForwardConfig.DEFAULT_TEMPLATE
                            cfg.customTemplate = customTemplate
                        }
                    ) {
                        Text(
                            text = "↺ 恢复默认模板",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            color = if (dark) Color(0xFF9CA3AF) else TextSecondary,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }
            }
        }

        // 模拟测试与操作
        item {
            FeatureCard {
                Text("功能测试与诊断", fontSize = 15.sp, fontWeight = FontWeight.Bold)
                Text(
                    "向当前已选的推送通道发送一条模拟的微信通知转发消息，仅验证模板生成和通道投递，不验证真实通知监听。",
                    fontSize = 12.sp,
                    color = if (dark) Color(0xFF9CA3AF) else TextSecondary
                )
                Button(
                    onClick = {
                        if (selectedIds.isEmpty()) {
                            Toast.makeText(context, "请先选择至少一个推送通道", Toast.LENGTH_SHORT).show()
                            return@Button
                        }
                        NotificationForwardListenerService.testForward(context)
                        Toast.makeText(context, "已触发模拟通知转发测试", Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = BrandGreen)
                ) {
                    Text("发送模拟通知测试")
                }
            }
        }

        item { Spacer(Modifier.height(LocalGatewayBottomPadding.current)) }
    }

    // 选择通道弹窗
    if (choosingChannels) {
        var tempSelected by remember(choosingChannels) {
            mutableStateOf(
                if (selectedIds.isNotEmpty()) selectedIds
                else realInstances.filter { it.enabled && it.hasDispatchConfiguration() }.map { it.id }.toSet()
            )
        }
        AlertDialog(
            modifier = Modifier.navigationBarsPadding(),
            onDismissRequest = { enableOnConfirm = false; choosingChannels = false },
            title = { Text("选择推送通道") },
            text = {
                LazyColumn {
                    if (realInstances.isEmpty()) {
                        item { Text("请先添加并配置推送通道", color = TextSecondary) }
                    }
                    items(realInstances, key = { it.id }) { instance ->
                        val usable = instance.enabled && instance.hasDispatchConfiguration()
                        val isChecked = instance.id in tempSelected
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable(enabled = usable || isChecked) {
                                    tempSelected = if (isChecked) tempSelected - instance.id else tempSelected + instance.id
                                }
                                .padding(vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = isChecked,
                                enabled = usable || isChecked,
                                onCheckedChange = { checked ->
                                    tempSelected = if (checked && usable) tempSelected + instance.id else tempSelected - instance.id
                                }
                            )
                            Column {
                                Text(instance.name, fontSize = 13.sp)
                                Text(
                                    when {
                                        !instance.enabled -> "已停用"
                                        !instance.hasDispatchConfiguration() -> "配置不完整"
                                        else -> getInstanceSummary(instance)
                                    },
                                    fontSize = 11.sp,
                                    color = TextSecondary
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    val retained = tempSelected.intersect(realInstances.map { it.id }.toSet())
                    selectedIds = retained
                    cfg.channelInstanceIds = retained
                    if (retained.isEmpty()) {
                        enabled = false
                        cfg.enabled = false
                    } else if (enableOnConfirm) {
                        enabled = true
                        cfg.enabled = true
                    }
                    enableOnConfirm = false
                    choosingChannels = false
                }) {
                    Text("确定")
                }
            },
            dismissButton = {
                TextButton(onClick = { enableOnConfirm = false; choosingChannels = false }) { Text("取消") }
            }
        )
    }

    // 选择目标应用弹窗
    if (choosingPackages) {
        var tempPackages by remember(choosingPackages) { mutableStateOf(targetPackages) }
        var installedApps by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
        var appSearch by remember { mutableStateOf("") }
        var loadingApps by remember { mutableStateOf(true) }
        var loadError by remember { mutableStateOf(false) }
        androidx.compose.runtime.LaunchedEffect(Unit) {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val pm = context.packageManager
                    val intent = android.content.Intent(android.content.Intent.ACTION_MAIN)
                        .addCategory(android.content.Intent.CATEGORY_LAUNCHER)
                    pm.queryIntentActivities(intent, 0)
                        .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }
                        .filter { it.first != context.packageName }
                        .distinctBy { it.first }.sortedBy { it.second.lowercase() }
                }
            }
            installedApps = result.getOrDefault(emptyList())
            loadError = result.isFailure
            loadingApps = false
        }
        val appChoices = (installedApps + tempPackages.filter { pkg -> installedApps.none { it.first == pkg } }
            .map { pkg -> pkg to (PRESET_NOTIFICATION_APPS.firstOrNull { it.first == pkg }?.second ?: pkg) })
            .filter { (pkg, label) -> appSearch.isBlank() || pkg.contains(appSearch, true) || label.contains(appSearch, true) }

        AlertDialog(
            modifier = Modifier.navigationBarsPadding(),
            onDismissRequest = { choosingPackages = false },
            title = { Text("选择监听目标应用") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TextButton(onClick = {
                            tempPackages = tempPackages + appChoices.map { it.first }
                        }) {
                            Text("勾选当前列表")
                        }
                        TextButton(onClick = {
                            tempPackages = emptySet()
                        }) {
                            Text("清空")
                        }
                    }

                    OutlinedTextField(value = appSearch, onValueChange = { appSearch = it },
                        label = { Text("搜索应用名称或包名") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Text(if (loadingApps) "正在读取应用…" else if (loadError) "读取失败，可手动添加包名" else "已读取 ${installedApps.size} 个可启动应用；无桌面入口的应用可手动添加", fontSize = 12.sp)
                    LazyColumn(modifier = Modifier.weight(1f, fill = false)) {
                        items(appChoices, key = { it.first }) { (pkg, appName) ->
                            val isChecked = pkg in tempPackages
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        tempPackages = if (isChecked) tempPackages - pkg else tempPackages + pkg
                                    }
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(
                                    checked = isChecked,
                                    onCheckedChange = { checked ->
                                        tempPackages = if (checked) tempPackages + pkg else tempPackages - pkg
                                    }
                                )
                                Column {
                                    Text(appName, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                                    Text(pkg, fontSize = 11.sp, color = TextSecondary)
                                }
                            }
                        }
                    }

                    // 自定义添加包名
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = customPackageInput,
                            onValueChange = { customPackageInput = it.trim() },
                            placeholder = { Text("输入自定义包名", fontSize = 12.sp) },
                            modifier = Modifier.weight(1f),
                            singleLine = true
                        )
                        Spacer(Modifier.height(4.dp))
                        TextButton(
                            onClick = {
                                if (customPackageInput.isNotBlank()) {
                                    tempPackages = tempPackages + customPackageInput
                                    customPackageInput = ""
                                }
                            },
                            enabled = customPackageInput.isNotBlank()
                        ) {
                            Text("添加")
                        }
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    targetPackages = tempPackages
                    cfg.targetPackageNames = tempPackages
                    choosingPackages = false
                }) {
                    Text("确定")
                }
            },
            dismissButton = {
                TextButton(onClick = { choosingPackages = false }) { Text("取消") }
            }
        )
    }

    if (addingAppRoute) {
        var routePkg by remember { mutableStateOf("com.tencent.mm") }
        var routeKeyword by remember { mutableStateOf("") }
        var routeChannelIds by remember { mutableStateOf<Set<String>>(emptySet()) }
        AlertDialog(
            modifier = Modifier.navigationBarsPadding(),
            onDismissRequest = { addingAppRoute = false },
            title = { Text("添加按应用独立路由") },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = routePkg,
                        onValueChange = { routePkg = it.trim() },
                        label = { Text("应用包名（如 com.tencent.mm）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(
                            "com.tencent.mm" to "微信",
                            "com.eg.android.AlipayGphone" to "支付宝",
                            "com.unionpay" to "云闪付",
                            "com.alibaba.android.rimet" to "钉钉"
                        ).forEach { (pkg, label) ->
                            OutlinedButton(
                                onClick = { routePkg = pkg },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                            ) { Text(label, fontSize = 11.sp) }
                        }
                    }
                    OutlinedTextField(
                        value = routeKeyword,
                        onValueChange = { routeKeyword = it },
                        label = { Text("包含关键词过滤（留空转发该应用全部通知）") },
                        placeholder = { Text("例如：收款到账,支付成功（逗号分隔 OR）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text("选择专属转发通道（不勾选则沿用全局通道）：", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    realInstances.forEach { inst ->
                        val checked = inst.id in routeChannelIds
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { routeChannelIds = if (checked) routeChannelIds - inst.id else routeChannelIds + inst.id }
                                .padding(vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = checked,
                                onCheckedChange = { isChecked ->
                                    routeChannelIds = if (isChecked) routeChannelIds + inst.id else routeChannelIds - inst.id
                                }
                            )
                            Text(inst.name, fontSize = 12.5.sp)
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val pkg = routePkg.trim()
                        if (pkg.isNotBlank()) {
                            val newRoute = org.fossify.messages.forwarding.AppNotificationRoute(
                                packageName = pkg,
                                includeKeyword = routeKeyword.trim(),
                                channelInstanceIds = routeChannelIds
                            )
                            val updated = appRoutes.filterNot { it.packageName == pkg } + newRoute
                            appRoutes = updated
                            cfg.appRoutes = updated
                            if (pkg !in targetPackages) {
                                targetPackages = targetPackages + pkg
                                cfg.targetPackageNames = targetPackages
                            }
                            addingAppRoute = false
                        }
                    },
                    enabled = routePkg.isNotBlank()
                ) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { addingAppRoute = false }) { Text("取消") }
            }
        )
    }
}

@Composable
fun KeepNumberEmbeddedScreen() {
    val context = LocalContext.current
    var rules by remember { mutableStateOf(org.fossify.messages.messaging.KeepNumberScheduler.getRules(context)) }
    var taskName by remember { mutableStateOf("保号定时短信") }
    var targetNumber by remember { mutableStateOf("") }
    var content by remember { mutableStateOf("CXLL") }
    var simSlot by remember { mutableStateOf(0) }
    var intervalDays by remember { mutableStateOf(30) }
    val dateFmt = remember { java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.getDefault()) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            FeatureCard {
                Text("周期循环自动保号发信", fontSize = 15.sp, fontWeight = FontWeight.Bold)
                Text(
                    "专为境外卡（ClubSIM / Ultra Mobile / giffgaff）及 8 元保号副卡设计：按设定天数自动循环使用指定 SIM 卡发送保号短信，发信前原子推进下次计划时间绝不重复扣费，并在发信后向转发通道推送回执。",
                    fontSize = 12.sp,
                    color = TextSecondary
                )
            }
        }

        if (rules.isNotEmpty()) {
            item {
                FeatureCard {
                    Text("已配置的保号计划 (${rules.size})", fontSize = 15.sp, fontWeight = FontWeight.Bold)
                    rules.forEach { rule ->
                        Surface(
                            shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                    Text(
                                        "${rule.name} · SIM ${rule.simSlotIndex + 1} → ${rule.targetNumber}",
                                        fontSize = 13.5.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        "每 ${rule.intervalDays} 天 · 内容「${rule.content}」· 下次：${dateFmt.format(java.util.Date(rule.nextDueAtMs))}",
                                        fontSize = 11.5.sp,
                                        color = TextSecondary
                                    )
                                }
                                Switch(
                                    checked = rule.enabled,
                                    onCheckedChange = { checked ->
                                        val updated = rules.map { if (it.id == rule.id) it.copy(enabled = checked) else it }
                                        rules = updated
                                        org.fossify.messages.messaging.KeepNumberScheduler.saveRules(context, updated)
                                    },
                                    colors = SwitchDefaults.colors(checkedTrackColor = BrandGreen)
                                )
                                TextButton(onClick = {
                                    val updated = rules.filterNot { it.id == rule.id }
                                    rules = updated
                                    org.fossify.messages.messaging.KeepNumberScheduler.saveRules(context, updated)
                                }) {
                                    Text("删除", color = GatewayRed, fontSize = 12.sp)
                                }
                            }
                        }
                    }
                }
            }
        }

        item {
            FeatureCard {
                Text("新增循环保号计划", fontSize = 15.sp, fontWeight = FontWeight.Bold)
                OutlinedTextField(
                    value = taskName,
                    onValueChange = { taskName = it },
                    label = { Text("计划备注名称") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = targetNumber,
                    onValueChange = { targetNumber = it.trim() },
                    label = { Text("目标号码（如 10086 或境外保号号码）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = content,
                    onValueChange = { content = it },
                    label = { Text("发送短信内容") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Text("选择发信卡槽", fontSize = 12.5.sp, color = TextSecondary)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(0 to "固定 SIM 1", 1 to "固定 SIM 2").forEach { (slot, label) ->
                        androidx.compose.material3.FilterChip(
                            selected = simSlot == slot,
                            onClick = { simSlot = slot },
                            label = { Text(label, fontSize = 12.sp) }
                        )
                    }
                }
                Text("选择自动循环周期", fontSize = 12.5.sp, color = TextSecondary)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(30, 60, 90, 180).forEach { days ->
                        androidx.compose.material3.FilterChip(
                            selected = intervalDays == days,
                            onClick = { intervalDays = days },
                            label = { Text("每${days}天", fontSize = 12.sp) }
                        )
                    }
                }
                Button(
                    onClick = {
                        if (targetNumber.isBlank() || content.isBlank()) {
                            Toast.makeText(context, "请填写目标号码与短信内容", Toast.LENGTH_SHORT).show()
                            return@Button
                        }
                        val multiCfg = MultiForwardConfig(context)
                        val ownNumbers = listOf(multiCfg.simOneNumber, multiCfg.simTwoNumber).filter(String::isNotBlank)
                        if (org.fossify.messages.forwarding.SmsDirectBillingPolicy.isSelfNumber(targetNumber.trim(), ownNumbers)) {
                            Toast.makeText(context, "禁止填写本机号码作为保号发信目标，以防自收自发循环", Toast.LENGTH_LONG).show()
                            return@Button
                        }
                        val newRule = org.fossify.messages.messaging.KeepNumberRule(
                            name = taskName.ifBlank { "保号计划" },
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
                ) {
                    Text("+ 添加保号计划")
                }
            }
        }

        item { Spacer(Modifier.height(LocalGatewayBottomPadding.current)) }
    }
}
