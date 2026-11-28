package org.fossify.messages.ui.compose.diagnostics

import android.content.Intent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import org.fossify.messages.R
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import org.fossify.messages.activities.RecycleBinConversationsActivity
import org.fossify.messages.extensions.config

@Composable
fun DeveloperSettingsCard() {
    val context = LocalContext.current
    val config = context.config
    var codePopup by remember { mutableStateOf(config.showVerificationCodePopup) }
    var liveIsland by remember { mutableStateOf(config.enableLiveIsland) }
    var recycleEnabled by remember { mutableStateOf(config.useRecycleBin) }
    var density by remember { mutableStateOf(config.homeListDensity) }
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                codePopup = config.showVerificationCodePopup
                liveIsland = config.enableLiveIsland
                recycleEnabled = config.useRecycleBin
                density = config.homeListDensity
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    var editingList by remember { mutableStateOf<String?>(null) }
    var draft by remember { mutableStateOf("") }
    fun editList(kind: String) {
        editingList = kind
        draft = when (kind) { "关键词" -> config.blockedKeywords; "黑名单" -> config.blacklistedNumbers; else -> config.whitelistedNumbers }.joinToString("\n")
    }
    OperationsSection("显示与拦截设置") {
        run {
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Text("灵动岛", Modifier.weight(1f))
                Switch(liveIsland, onCheckedChange = { liveIsland = it; config.enableLiveIsland = it })
            }
            Text("系统支持和相关权限仍需在设备设置中满足。", style = MaterialTheme.typography.bodySmall)
            val popupLabel = stringResource(R.string.settings_verification_code_popup)
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Text(popupLabel, Modifier.weight(1f))
                Switch(codePopup, onCheckedChange = {
                    codePopup = it
                    config.showVerificationCodePopup = it
                }, modifier = Modifier.semantics { contentDescription = popupLabel })
            }
            Text(
                stringResource(R.string.settings_verification_code_popup_summary),
                style = MaterialTheme.typography.bodySmall,
            )
            Text("会话显示密度（两版共用）：$density 行", style = MaterialTheme.typography.bodyMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf(4, 6, 8, 10).forEach { n -> FilterChip(selected = density == n, onClick = { density = n; config.homeListDensity = n }, label = { Text("$n") }) }
            }
            Text("应用短信拦截：关键词、号码黑名单与白名单共用经典版配置。系统来电拦截仍由系统管理。", style = MaterialTheme.typography.bodySmall)
            listOf("关键词", "黑名单", "白名单").forEach { kind ->
                OutlinedButton(onClick = { editList(kind) }, modifier = Modifier.fillMaxWidth()) { Text("管理$kind") }
            }
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Text("启用短信回收站", Modifier.weight(1f))
                Switch(recycleEnabled, onCheckedChange = { recycleEnabled = it; config.useRecycleBin = it })
            }
            OutlinedButton(
                onClick = {
                    context.startActivity(Intent(context, RecycleBinConversationsActivity::class.java))
                },
                modifier = Modifier.fillMaxWidth()
            ) { Text("查看回收站") }
            OutlinedButton(
                onClick = {
                    context.startActivity(Intent(context, org.fossify.messages.activities.SettingsActivity::class.java))
                },
                modifier = Modifier.fillMaxWidth()
            ) { Text("打开系统兼容与经典版更多设置") }
        }
    }
    if (editingList != null) AlertDialog(
            shape = androidx.compose.foundation.shape.RoundedCornerShape(22.dp),
            containerColor = androidx.compose.material3.MaterialTheme.colorScheme.surface,
            titleContentColor = androidx.compose.material3.MaterialTheme.colorScheme.onSurface,
            textContentColor = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant,
        onDismissRequest = { editingList = null },
        title = { Text("管理${editingList}") },
        text = { Column { Text("每行一项；留空并保存将清空此名单。")
            OutlinedTextField(shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp), value = draft, onValueChange = { draft = it }, modifier = Modifier.heightIn(max = 280.dp), label = { Text("名单内容") }) } },
        confirmButton = { TextButton(onClick = {
            val values = draft.lines().map(String::trim).filter(String::isNotBlank).toSet()
            when (editingList) { "关键词" -> config.blockedKeywords = values; "黑名单" -> config.blacklistedNumbers = values; else -> config.whitelistedNumbers = values }
            editingList = null
        }) { Text("保存") } }, dismissButton = { TextButton(onClick = { editingList = null }) { Text("取消") } })
}
