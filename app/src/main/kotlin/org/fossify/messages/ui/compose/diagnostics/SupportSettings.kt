package org.fossify.messages.ui.compose.diagnostics

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fossify.messages.observability.bundle.DiagnosticBundleGenerator

/**
 * Shared plain-text full log export & About dialogs host, invoked directly from Settings rows.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SupportDialogsHost(
    logsOpen: Boolean,
    onDismissLogs: () -> Unit,
    aboutOpen: Boolean,
    onDismissAbout: () -> Unit,
    onOverlayChanged: (Boolean) -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    LaunchedEffect(logsOpen, aboutOpen) { onOverlayChanged(logsOpen || aboutOpen) }
    DisposableEffect(Unit) { onDispose { onOverlayChanged(false) } }

    var content by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    fun failed(msg: String = "操作失败，请重试") {
        Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
    }

    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val snapshot = content
        if (uri != null && snapshot != null) {
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        checkNotNull(context.contentResolver.openOutputStream(uri, "wt"))
                            .bufferedWriter(Charsets.UTF_8)
                            .use { it.write(snapshot) }
                    }
                    Toast.makeText(context, "完整明文日志已保存", Toast.LENGTH_SHORT).show()
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    failed()
                }
            }
        }
    }

    val shareLogs: () -> Unit = {
        content?.let { snapshot ->
            scope.launch {
                try {
                    val file = withContext(Dispatchers.IO) {
                        val directory = java.io.File(context.cacheDir, "diagnostics").apply { mkdirs() }
                        val cutoff = System.currentTimeMillis() - 24 * 3600_000L
                        directory.listFiles()?.forEach { if (it.lastModified() < cutoff) it.delete() }
                        java.io.File.createTempFile("sms-forwarder-full-log-", ".json", directory).apply {
                            writeText(snapshot, Charsets.UTF_8)
                        }
                    }
                    val uri = androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.provider", file)
                    context.startActivity(
                        Intent.createChooser(
                            Intent(Intent.ACTION_SEND).apply {
                                type = "application/json"
                                putExtra(Intent.EXTRA_STREAM, uri)
                                clipData = ClipData.newRawUri("SMS Forwarder 明文运行日志", uri)
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            },
                            "分享完整明文日志"
                        )
                    )
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    failed()
                }
            }
        }
    }

    LaunchedEffect(logsOpen) {
        if (logsOpen) {
            busy = true
            content = null
            error = null
            try {
                val bundle = withContext(Dispatchers.IO) {
                    DiagnosticBundleGenerator.generateBundle(context, encryptWithKeyStore = false)
                }
                content = bundle.bundleContent
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                error = "日志汇总失败，请关闭后重试。"
            } finally {
                busy = false
            }
        }
    }

    if (logsOpen) {
        AlertDialog(
            modifier = Modifier.navigationBarsPadding(),
            shape = RoundedCornerShape(22.dp),
            containerColor = MaterialTheme.colorScheme.surface,
            onDismissRequest = onDismissLogs,
            title = {
                Text("📄 完整明文运行日志", fontWeight = FontWeight.Bold, fontSize = 17.sp)
            },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "100% 明文 UTF-8 JSON 格式导出，包含：设备与保活权限状态、通道/规则/远控运行摘要、最多 2000 条通道转发流水、500 条短信发信操作、全量 1000 条内存环形日志、本进程最近 500 行系统 Logcat 与崩溃堆栈（自动隐藏密钥与短信原文）。",
                        fontSize = 11.5.sp,
                        lineHeight = 16.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (busy) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.padding(vertical = 12.dp)
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                            Text("正在采集完整运行日志与进程 Logcat…", fontSize = 12.5.sp)
                        }
                    }
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }
                    content?.let { snapshot ->
                        Text(
                            text = "已生成明文日志：共 ${snapshot.length} 字符",
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        OutlinedTextField(
                            shape = RoundedCornerShape(14.dp),
                            value = snapshot.take(12_000) + if (snapshot.length > 12_000) "\n…（预览仅展示前 12,000 字，保存或分享将导出 100% 完整明文内容）" else "",
                            onValueChange = {},
                            readOnly = true,
                            textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, fontSize = 10.5.sp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 160.dp, max = 260.dp),
                            label = { Text("明文内容实时预览") }
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = {
                                    runCatching {
                                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                        val truncated = snapshot.length > 250_000
                                        val clipText = if (truncated) snapshot.take(250_000) else snapshot
                                        cm.setPrimaryClip(ClipData.newPlainText("SMS_Forwarder_Full_Log", clipText))
                                        Toast.makeText(
                                            context,
                                            if (truncated) "日志较长，已复制前 25 万字；完整 JSON 请点击保存文件或分享" else "明文日志已复制到剪贴板",
                                            if (truncated) Toast.LENGTH_LONG else Toast.LENGTH_SHORT
                                        ).show()
                                    }.onFailure {
                                        failed("日志体积较大，请点击保存或分享文件")
                                    }
                                },
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("复制明文", fontSize = 12.sp, maxLines = 1, softWrap = false)
                            }
                            OutlinedButton(
                                onClick = { save.launch("sms-forwarder-log-${System.currentTimeMillis()}.json") },
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("保存文件", fontSize = 12.sp, maxLines = 1, softWrap = false)
                            }
                        }
                        Button(
                            onClick = shareLogs,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("一键分享完整日志文件", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = onDismissLogs) {
                    Text("关闭")
                }
            }
        )
    }

    if (aboutOpen) {
        Dialog(onDismissRequest = onDismissAbout, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            if (org.fossify.messages.ui.compose.theme.LocalAppearance.current.material) {
                AboutScreenMaterial(
                    onBack = onDismissAbout,
                    onOpenLink = { url ->
                        try {
                            openSupportDestination(context, url)
                        } catch (_: Exception) {
                            failed()
                        }
                    }
                )
            } else {
                KsuSettingsPage("关于", onBack = onDismissAbout) { padding ->
                    Column(
                        Modifier
                            .fillMaxSize()
                            .padding(padding)
                            .padding(horizontal = 16.dp)
                            .verticalScroll(rememberScrollState()),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        Spacer(Modifier.height(36.dp))
                        val appIcon = remember(context) {
                            context.applicationInfo.loadIcon(context.packageManager).toBitmap(144, 144).asImageBitmap()
                        }
                        androidx.compose.foundation.Image(appIcon, contentDescription = null, modifier = Modifier.size(88.dp))
                        Text(
                            context.applicationInfo.loadLabel(context.packageManager).toString(),
                            style = MaterialTheme.typography.headlineMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        val info = remember(context) { context.packageManager.getPackageInfo(context.packageName, 0) }
                        Text(
                            "版本 v${info.versionName.orEmpty()}",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            "短信收发 · 多通道秒级转发 · 无人值守网关",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(12.dp))
                        Surface(
                            shape = RoundedCornerShape(20.dp),
                            color = MaterialTheme.colorScheme.surface,
                            border = BorderStroke(
                                1.dp,
                                if (org.fossify.messages.ui.compose.theme.LocalGatewayDark.current) {
                                    androidx.compose.ui.graphics.Color(0xFF2E3746)
                                } else {
                                    androidx.compose.ui.graphics.Color(0xFFCBD5E1)
                                }
                            ),
                            shadowElevation = 1.dp,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column {
                                val aboutLinks = listOf(
                                    "GitHub 开源仓库" to "https://github.com/2756826865/android-sms-forwarder",
                                    "版本更新日志" to "app:changelog",
                                    "使用与免责声明" to "app:notice",
                                    "开源许可协议" to "app:licenses",
                                    "开发者主页" to "https://www.coolapk.com/u/3270136",
                                )
                                aboutLinks.forEach { (label, url) ->
                                    top.yukonga.miuix.kmp.preference.ArrowPreference(
                                        title = label,
                                        onClick = {
                                            try {
                                                openSupportDestination(context, url)
                                            } catch (_: Exception) {
                                                failed()
                                            }
                                        }
                                    )
                                }
                                top.yukonga.miuix.kmp.preference.ArrowPreference(
                                    title = "加入 QQ 交流群",
                                    summary = "569321348（点击自动复制群号）",
                                    onClick = { openSupportDestination(context, "app:qq") }
                                )
                            }
                        }
                        Spacer(Modifier.height(24.dp))
                    }
                }
            }
        }
    }
}

/** Legacy standalone wrapper preserved for compatibility. */
@Composable
fun SupportSettings(onOverlayChanged: (Boolean) -> Unit = {}) {
    var logsOpen by remember { mutableStateOf(false) }
    var aboutOpen by remember { mutableStateOf(false) }
    SupportDialogsHost(
        logsOpen = logsOpen,
        onDismissLogs = { logsOpen = false },
        aboutOpen = aboutOpen,
        onDismissAbout = { aboutOpen = false },
        onOverlayChanged = onOverlayChanged
    )
    top.yukonga.miuix.kmp.basic.Card(Modifier.fillMaxWidth()) {
        top.yukonga.miuix.kmp.preference.ArrowPreference(
            title = "日志",
            startAction = {
                top.yukonga.miuix.kmp.basic.Icon(
                    Icons.Rounded.BugReport,
                    modifier = Modifier.padding(end = 6.dp),
                    contentDescription = null,
                    tint = top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme.primary
                )
            },
            onClick = { logsOpen = true }
        )
        top.yukonga.miuix.kmp.preference.ArrowPreference(
            title = "关于",
            startAction = {
                top.yukonga.miuix.kmp.basic.Icon(
                    Icons.Rounded.Info,
                    modifier = Modifier.padding(end = 6.dp),
                    contentDescription = null,
                    tint = top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme.primary
                )
            },
            onClick = { aboutOpen = true }
        )
    }
}
