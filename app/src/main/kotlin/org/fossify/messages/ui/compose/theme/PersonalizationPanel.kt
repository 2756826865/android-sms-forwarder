package org.fossify.messages.ui.compose.theme

import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import org.fossify.messages.R
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class Panel(val label: Int, val icon: ImageVector) {
    STYLE(R.string.personal_style, Icons.Rounded.Layers),
    WALLPAPER(R.string.personal_wallpaper, Icons.Rounded.Wallpaper),
    FONT(R.string.personal_font, Icons.Rounded.TextFields),
    THEMES(R.string.personal_library, Icons.Rounded.Palette),
    ICON(R.string.personal_icon, Icons.Rounded.Apps),
    CARDS(R.string.personal_cards, Icons.Rounded.Dashboard),
}

@Composable
internal fun PersonalizationPanel() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings = LocalAppearance.current
    val latest by rememberUpdatedState(settings)
    val update = LocalSetAppearance.current
    var dialog by rememberSaveable { mutableStateOf<Panel?>(null) }
    var pending by remember { mutableStateOf<Appearance?>(null) }
    var busy by remember { mutableStateOf(false) }
    var address by rememberSaveable { mutableStateOf("") }
    val styles = listOf(stringResource(R.string.personal_coui), "Miuix", "Material")
    val style = when {
        settings.coui -> styles[0]
        settings.material -> styles[2]
        else -> styles[1]
    }
    val fonts = mapOf("system" to stringResource(R.string.personal_system), "serif" to stringResource(R.string.personal_serif), "mono" to stringResource(R.string.personal_mono), "custom" to stringResource(R.string.personal_local))

    fun notifyUser(message: String) = Toast.makeText(context, message, Toast.LENGTH_SHORT).show()

    fun <T> load(task: () -> T, success: (T) -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                success(withContext(Dispatchers.IO) { task() })
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                notifyUser(context.getString(R.string.personal_error))
            } finally {
                busy = false
            }
        }
    }

    fun importAsset(uri: Uri?, asset: GatewayAsset) {
        if (uri == null) return
        load({ asset.install(context, uri) }) {
            val revision = System.currentTimeMillis()
            update(if (asset == GatewayAsset.FONT) latest.copy(font = "custom", fontRevision = revision)
                else latest.copy(wallpaper = revision))
        }
    }
    val image = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        importAsset(it, GatewayAsset.WALLPAPER)
    }
    val font = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        importAsset(it, GatewayAsset.FONT)
    }
    val openTheme = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) load({
            requireNotNull(context.contentResolver.openInputStream(uri)).use(ThemeExchange::read)
        }) { pending = it }
    }
    val saveTheme = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) load({
            requireNotNull(context.contentResolver.openOutputStream(uri, "wt")).bufferedWriter().use {
                it.write(ThemeExchange.export(settings))
            }
        }) { notifyUser(context.getString(R.string.personal_saved)) }
    }

    Surface(shape = RoundedCornerShape(26.dp), color = MaterialTheme.colorScheme.surface) {
        Column {
            Panel.entries.forEachIndexed { index, panel ->
                if (index > 0) HorizontalDivider(Modifier.padding(start = 54.dp), thickness = 0.5.dp)
                Row(
                    Modifier.fillMaxWidth().clickable(enabled = !busy) { dialog = panel }
                        .heightIn(min = 58.dp).padding(horizontal = 16.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(panel.icon, null, tint = MaterialTheme.colorScheme.onSurface)
                    Text(stringResource(panel.label), Modifier.weight(1f))
                    val summary = when (panel) {
                        Panel.STYLE -> style
                        Panel.WALLPAPER -> if (settings.wallpaper == 0L) stringResource(R.string.personal_none) else "${settings.wallpaperOpacity}%"
                        Panel.FONT -> fonts[settings.font]
                        Panel.CARDS -> stringResource(R.string.personal_arrange)
                        else -> null
                    }
                    if (summary != null) Text(
                        text = summary,
                        modifier = Modifier.widthIn(max = 128.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null)
                }
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }
    dialog?.let { panel ->
        AlertDialog(
            onDismissRequest = { if (!busy) dialog = null },
            title = { Text(stringResource(panel.label)) },
            confirmButton = { TextButton(enabled = !busy, onClick = { dialog = null }) { Text(stringResource(R.string.personal_done)) } },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    when (panel) {
                        Panel.STYLE -> styles.forEach { label ->
                            FilterChip(
                                selected = style == label,
                                onClick = { update(settings.copy(coui = label == styles[0], material = label == styles[2])) },
                                label = { Text(label) },
                            )
                        }
                        Panel.WALLPAPER -> {
                            if (settings.wallpaper != 0L) {
                                Box(Modifier.fillMaxWidth().height(120.dp)) { GatewayWallpaper() }
                                var opacity by remember { mutableFloatStateOf(settings.wallpaperOpacity.toFloat()) }
                                Text(stringResource(R.string.personal_opacity, opacity.toInt()))
                                Slider(value = opacity, onValueChange = { opacity = it }, valueRange = 5f..60f,
                                    onValueChangeFinished = { update(settings.copy(wallpaperOpacity = opacity.toInt())) })
                                TextButton(enabled = !busy, onClick = {
                                    update(settings.copy(wallpaper = 0L))
                                }) { Text(stringResource(R.string.personal_remove)) }
                            }
                            Button(enabled = !busy, onClick = { image.launch(arrayOf("image/*")) }) { Text(stringResource(R.string.personal_choose)) }
                        }
                        Panel.FONT -> {
                            fonts.forEach { (key, label) ->
                                if (key != "custom" || settings.fontRevision != 0L) {
                                    FilterChip(selected = settings.font == key,
                                        onClick = { update(settings.copy(font = key)) }, label = { Text(label) })
                                }
                            }
                            TextButton(enabled = !busy, onClick = { font.launch(arrayOf("*/*")) }) { Text(stringResource(R.string.personal_import_font)) }
                        }
                        Panel.ICON -> LauncherIcons { notifyUser(it) }
                        Panel.CARDS -> CardControls(settings, update)
                        Panel.THEMES -> {
                            Text(stringResource(R.string.personal_notice))
                            FlowRow {
                                TextButton(enabled = !busy, onClick = { openTheme.launch(arrayOf("*/*")) }) { Text(stringResource(R.string.personal_import)) }
                                TextButton(enabled = !busy, onClick = { saveTheme.launch("sms-theme.json") }) { Text(stringResource(R.string.personal_export)) }
                            }
                            OutlinedTextField(
                                value = address, onValueChange = { address = it }, singleLine = true,
                                label = { Text(stringResource(R.string.personal_url)) },
                                placeholder = { Text("https://raw.githubusercontent.com/…") },
                            )
                            FlowRow {
                                TextButton(enabled = !busy && address.isNotBlank(), onClick = {
                                    load({ ThemeExchange.download(address) }) { pending = it }
                                }) { Text(stringResource(R.string.personal_download)) }
                                TextButton(enabled = !busy && address.isNotBlank(), onClick = {
                                    runCatching {
                                        val uri = Uri.parse(ThemeExchange.githubUrl(address).toString())
                                        context.startActivity(Intent(Intent.ACTION_VIEW, uri))
                                    }.onFailure { notifyUser(context.getString(R.string.personal_bad_url)) }
                                }) { Text(stringResource(R.string.personal_browser)) }
                            }
                        }
                    }
                    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            },
        )
    }
    pending?.let { theme ->
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text(stringResource(R.string.personal_preview)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(resolveAppearanceSummary(theme))
                    Surface(color = Color(theme.keyColor), shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth().height(48.dp)) {}
                }
            },
            confirmButton = { TextButton(onClick = {
                update(theme.copy(wallpaper = settings.wallpaper, fontRevision = settings.fontRevision))
                pending = null
                dialog = null
            }) { Text(stringResource(R.string.personal_apply)) } },
            dismissButton = { TextButton(onClick = { pending = null }) { Text(stringResource(R.string.personal_cancel)) } },
        )
    }
}

@Composable
private fun CardControls(settings: Appearance, update: (Appearance) -> Unit) {
    settings.cardOrder.forEachIndexed { index, card ->
        val label = when (card) {
            DashboardCard.HEALTH -> stringResource(R.string.personal_health)
            DashboardCard.METRICS -> stringResource(R.string.personal_metrics)
            DashboardCard.HISTORY -> stringResource(R.string.personal_history)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f))
            fun move(to: Int) {
                val list = settings.cardOrder.toMutableList()
                list.add(to, list.removeAt(index))
                update(settings.copy(cardOrder = list))
            }
            IconButton(enabled = index > 0, onClick = { move(index - 1) }) {
                Icon(Icons.Rounded.KeyboardArrowUp, stringResource(R.string.personal_up, label))
            }
            IconButton(enabled = index < settings.cardOrder.lastIndex, onClick = { move(index + 1) }) {
                Icon(Icons.Rounded.KeyboardArrowDown, stringResource(R.string.personal_down, label))
            }
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.personal_badge), Modifier.weight(1f))
        Switch(checked = settings.showBadge, onCheckedChange = { update(settings.copy(showBadge = it)) })
    }
}

@Suppress("DEPRECATION")
@Composable
private fun LauncherIcons(notifyUser: (String) -> Unit) {
    val context = LocalContext.current.applicationContext
    val manager = context.packageManager
    val aliases = remember(context) {
        manager.getPackageInfo(context.packageName, PackageManager.GET_ACTIVITIES or PackageManager.MATCH_DISABLED_COMPONENTS)
            .activities.orEmpty().filter { it.name.contains(".activities.SplashActivity.") && it.targetActivity != null }
    }
    fun enabled(name: String): Boolean {
        val state = manager.getComponentEnabledSetting(ComponentName(context, name))
        return state == PackageManager.COMPONENT_ENABLED_STATE_ENABLED ||
            (state == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT && name.endsWith(".Green"))
    }
    var selected by remember { mutableStateOf(aliases.firstOrNull { enabled(it.name) }?.name) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        aliases.forEach { alias ->
            val bitmap = remember(alias) { alias.loadIcon(manager).toBitmap(96, 96).asImageBitmap() }
            FilterChip(
                selected = selected == alias.name,
                onClick = {
                    try {
                        manager.setComponentEnabledSetting(ComponentName(context, alias.name),
                            PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP)
                        selected = alias.name
                        aliases.filter { it.name != alias.name && enabled(it.name) }.forEach {
                            manager.setComponentEnabledSetting(ComponentName(context, it.name),
                                PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP)
                        }
                    } catch (_: RuntimeException) {
                        notifyUser(context.getString(R.string.personal_icon_error))
                    }
                },
                label = { Image(bitmap, alias.name.substringAfterLast('.'), Modifier.size(32.dp)) },
            )
        }
    }
}
