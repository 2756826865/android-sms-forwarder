package org.fossify.messages.remote

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.provider.CallLog
import org.fossify.messages.extensions.messagesDB
import org.fossify.messages.forwarding.MultiForwardConfig
import org.fossify.messages.forwarding.TemplateDataRetriever
import org.fossify.messages.messaging.SubscriptionResolver
import org.fossify.messages.services.SmsKeepAliveService
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Read-only remote query command parser & executor (`/状态`, `/查短信`, `/查来电`).
 *
 * Security & Billing Invariants:
 * 1. Executed ONLY AFTER passing the exact same sender whitelist, group whitelist, and `@mention` checks
 *    in [RemoteCommandProcessor].
 * 2. When the remote command originates from `RemoteSourceType.SMS`, reply length is strictly capped to <= 200 chars
 *    (at most 3 items) and rate-limited via `RemoteSmsCommandConfig` so a remote SMS query never triggers multi-part
 *    SMS spam!
 */
sealed class RemoteQueryAction {
    object DeviceStatus : RemoteQueryAction()
    data class RecentSms(val limit: Int, val keyword: String) : RemoteQueryAction()
    data class RecentCalls(val limit: Int) : RemoteQueryAction()
}

object RemoteQueryExecutor {

    val QUERY_PREFIXES = listOf(
        "/状态", "状态查询", "/status",
        "/查短信", "查短信", "/sms",
        "/查来电", "查来电", "/calls",
    )

    fun parseQuery(rawText: String, customPrefix: String = ""): RemoteQueryAction? {
        var stripped = RemoteSmsCommand.stripLeadingMentionBeforePrefix(rawText, customPrefix).trim()
        val cleanCustomPrefix = customPrefix.trim()
        if (cleanCustomPrefix.isNotEmpty() && stripped.startsWith(cleanCustomPrefix, ignoreCase = true)) {
            stripped = stripped.substring(cleanCustomPrefix.length).trim()
        }
        // Strip optional Telegram @bot suffix after command token
        val tokens = stripped.split(Regex("\\s+")).filter(String::isNotBlank)
        if (tokens.isEmpty()) return null
        val head = tokens[0].replace(Regex("@[A-Za-z0-9_]+$"), "")

        return when {
            head.equals("/状态", ignoreCase = true) ||
                head.equals("状态查询", ignoreCase = true) ||
                head.equals("/status", ignoreCase = true) -> {
                if (tokens.size > 1) null else RemoteQueryAction.DeviceStatus
            }

            head.equals("/查短信", ignoreCase = true) ||
                head.equals("查短信", ignoreCase = true) ||
                head.equals("/sms", ignoreCase = true) -> {
                val second = tokens.getOrNull(1).orEmpty()
                val parsedCount = second.toIntOrNull()
                val limit = (parsedCount ?: 5).coerceIn(1, 10)
                val keyword = if (parsedCount != null) {
                    tokens.drop(2).joinToString(" ").trim()
                } else {
                    tokens.drop(1).joinToString(" ").trim()
                }
                RemoteQueryAction.RecentSms(limit = limit, keyword = keyword)
            }

            head.equals("/查来电", ignoreCase = true) ||
                head.equals("查来电", ignoreCase = true) ||
                head.equals("/calls", ignoreCase = true) -> {
                val limit = (tokens.getOrNull(1)?.toIntOrNull() ?: 5).coerceIn(1, 10)
                RemoteQueryAction.RecentCalls(limit = limit)
            }

            else -> null
        }
    }

    fun execute(context: Context, action: RemoteQueryAction, compactForSms: Boolean): String {
        val appContext = context.applicationContext
        val full = when (action) {
            is RemoteQueryAction.DeviceStatus -> buildDeviceStatus(appContext)
            is RemoteQueryAction.RecentSms -> buildRecentSms(appContext, if (compactForSms) minOf(action.limit, 3) else action.limit, action.keyword)
            is RemoteQueryAction.RecentCalls -> buildRecentCalls(appContext, if (compactForSms) minOf(action.limit, 3) else action.limit)
        }
        return if (compactForSms && full.length > 130) {
            full.take(128) + "…"
        } else {
            full
        }
    }

    private fun buildDeviceStatus(context: Context): String {
        val batteryIntent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val pct = if (level >= 0 && scale > 0) "${(level * 100) / scale}%" else "未知"
        val plugged = (batteryIntent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        val tempTenths = batteryIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1) ?: -1
        val tempStr = if (tempTenths > 0) String.format(Locale.US, "%.1f℃", tempTenths / 10.0) else ""

        val multiCfg = MultiForwardConfig(context)
        val sims = runCatching { SubscriptionResolver.getActiveSubscriptionSnapshots(context) }.getOrDefault(emptyList())
        val simSummary = if (sims.isEmpty()) {
            "未检测到在位 SIM（或未授予电话状态权限）"
        } else {
            sims.joinToString("；") { snap ->
                val custom = multiCfg.customSimLabel(snap.simSlotIndex).takeIf(String::isNotBlank)?.let { "($it)" }.orEmpty()
                "SIM${snap.simSlotIndex + 1}$custom ${snap.carrierName}"
            }
        }
        val netType = runCatching { TemplateDataRetriever.getNetworkType(context) }.getOrDefault("未知")
        val ip = runCatching { TemplateDataRetriever.getIpAddress() }.getOrDefault("")
        val nowStr = SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault()).format(Date())
        val pausedUntil = org.fossify.messages.forwarding.ForwardingPauseController.pausedUntilMs(context)
        val pauseState = if (pausedUntil > System.currentTimeMillis()) {
            "暂停中（至 ${org.fossify.messages.forwarding.ForwardingPauseController.formatResumeTime(pausedUntil)}）"
        } else {
            "正常开启"
        }

        return buildString {
            appendLine("📊 【设备实时状态】")
            appendLine("🔋 电量：$pct（${if (plugged) "充电中⚡" else "未插电"}）${if (tempStr.isNotBlank()) " · $tempStr" else ""}")
            appendLine("📶 卡槽：$simSummary")
            appendLine("🌐 网络：$netType${if (ip.isNotBlank()) " ($ip)" else ""}")
            appendLine("🔄 自动转发：$pauseState")
            appendLine("🛡️ ${SmsKeepAliveService.observedStatus(context).substringBefore("；最近变化")}")
            append("🕒 查询时间：$nowStr")
        }
    }

    private fun buildRecentSms(context: Context, limit: Int, keyword: String): String {
        val messages = runCatching {
            val recycledIds = context.messagesDB.getAllRecycleBinMessages().mapTo(HashSet()) { it.id }
            val queryText = if (keyword.isBlank()) "%" else "%$keyword%"
            val fetched = context.messagesDB.getMessagesWithText(queryText, limit = (limit * 6).coerceIn(30, 200))
                .filter { !it.isScheduled && it.id !in recycledIds }
            val filtered = if (keyword.isBlank()) {
                fetched
            } else {
                val senderMatches = context.messagesDB.getMessagesWithText("%", limit = 120)
                    .filter {
                        !it.isScheduled && it.id !in recycledIds && (
                            it.senderPhoneNumber.contains(keyword, ignoreCase = true) ||
                                it.senderName.contains(keyword, ignoreCase = true)
                            )
                    }
                (fetched + senderMatches).distinctBy { it.id }.sortedByDescending { it.date }
            }
            filtered.take(limit)
        }.getOrDefault(emptyList())

        if (messages.isEmpty()) {
            return if (keyword.isBlank()) "📭 收件箱暂无短信记录" else "📭 未找到包含「$keyword」的短信记录"
        }

        val fmt = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
        return buildString {
            val headerKw = if (keyword.isNotBlank()) " · 关键词:$keyword" else ""
            appendLine("📩 【最近 ${messages.size} 条短信$headerKw】")
            messages.forEachIndexed { idx, msg ->
                val timeStr = fmt.format(Date(msg.date.toLong() * 1000L))
                val sender = msg.senderPhoneNumber.ifBlank { msg.senderName.ifBlank { "未知" } }
                val cleanBody = msg.body.replace('\n', ' ').take(90)
                appendLine("${idx + 1}. [$timeStr] $sender：$cleanBody")
            }
        }.trim()
    }

    private fun buildRecentCalls(context: Context, limit: Int): String {
        if (androidx.core.content.ContextCompat.checkSelfPermission(
                context,
                android.Manifest.permission.READ_CALL_LOG
            ) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            return "⚠️ 缺少通话记录权限（READ_CALL_LOG），无法远程查询来电"
        }
        val rows = mutableListOf<String>()
        val fmt = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
        runCatching {
            context.contentResolver.query(
                CallLog.Calls.CONTENT_URI,
                arrayOf(
                    CallLog.Calls.NUMBER,
                    CallLog.Calls.CACHED_NAME,
                    CallLog.Calls.TYPE,
                    CallLog.Calls.DATE,
                    CallLog.Calls.DURATION,
                ),
                null,
                null,
                "${CallLog.Calls.DATE} DESC"
            )?.use { cursor ->
                while (cursor.moveToNext() && rows.size < limit) {
                    val number = cursor.getString(0).orEmpty().ifBlank { "未知号码" }
                    val name = cursor.getString(1).orEmpty()
                    val type = cursor.getInt(2)
                    val dateMs = cursor.getLong(3)
                    val duration = cursor.getLong(4)
                    val typeLabel = when (type) {
                        CallLog.Calls.MISSED_TYPE -> "🔴未接"
                        CallLog.Calls.INCOMING_TYPE -> "🟢已接(${duration}s)"
                        CallLog.Calls.OUTGOING_TYPE -> "📤呼出(${duration}s)"
                        CallLog.Calls.REJECTED_TYPE -> "🚫拒接"
                        else -> "📞通话"
                    }
                    val who = if (name.isNotBlank() && name != number) "$name($number)" else number
                    rows += "${rows.size + 1}. [${fmt.format(Date(dateMs))}] $typeLabel $who"
                }
            }
        }
        if (rows.isEmpty()) return "📭 暂无最近通话记录"
        return "📞 【最近 ${rows.size} 条通话记录】\n" + rows.joinToString("\n")
    }
}
