package org.fossify.messages.helpers

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.TrafficStats
import android.os.SystemClock
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import android.telephony.SubscriptionInfo
import org.fossify.messages.extensions.subscriptionManagerCompat
import org.fossify.messages.forwarding.HeartbeatConfig
import org.fossify.messages.forwarding.MultiChannelForwardWorker
import org.fossify.messages.forwarding.MultiForwardConfig
import org.fossify.messages.forwarding.TemplateDataRetriever
import org.fossify.messages.forwarding.repository.ChannelRepository
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

class HeartbeatWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val config = HeartbeatConfig(applicationContext)
        if (!config.enabled) return@withContext Result.success()

        val multiConfig = MultiForwardConfig(applicationContext)
        val allEnabledInstances = ChannelRepository.getInstance(applicationContext).getEnabledInstances()
        val instances = if (config.hasChannelSelection) {
            allEnabledInstances.filter { it.id in config.channelInstanceIds }
        } else {
            allEnabledInstances.filter {
                it.channelType != org.fossify.messages.forwarding.ForwardingChannels.SMS_DIRECT
            }
        }
        val instanceTypes = allEnabledInstances.mapTo(mutableSetOf()) { it.channelType }
        val legacyChannels = if (config.hasChannelSelection) {
            emptySet()
        } else {
            multiConfig.enabledChannelIds()
                .filterNotTo(mutableSetOf()) {
                    it in instanceTypes || it == org.fossify.messages.forwarding.ForwardingChannels.SMS_DIRECT
                }
        }
        if (instances.isEmpty() && legacyChannels.isEmpty()) return@withContext Result.success()

        val now = System.currentTimeMillis()

        val reportBody = buildReport(applicationContext, multiConfig, now)
        val uniqueId = "heartbeat-${now / 60_000L}"

        instances.forEach { instance ->
            MultiChannelForwardWorker.enqueueSingle(
                context = applicationContext,
                sender = "设备心跳",
                body = reportBody,
                receivedAt = now,
                subscriptionId = -1,
                uniqueId = "$uniqueId-${instance.id}",
                targetChannel = instance.channelType,
                targetInstanceId = instance.id,
                allowedChannels = setOf(instance.id),
                isTest = false,
                bodyAlreadyRendered = true
            )
        }
        legacyChannels.forEach { target ->
            MultiChannelForwardWorker.enqueueSingle(
                context = applicationContext,
                sender = "设备心跳",
                body = reportBody,
                receivedAt = now,
                subscriptionId = -1,
                uniqueId = "$uniqueId-$target",
                targetChannel = target,
                allowedChannels = setOf(target),
                isTest = false,
                bodyAlreadyRendered = true
            )
        }
        config.lastReportTime = now // Last enqueue attempt, not a delivery acknowledgement.
        Log.i(TAG, "Heartbeat report enqueued to ${instances.size + legacyChannels.size} channel targets")
        Result.success()
    }

    companion object {
    fun buildReport(context: Context, multiConfig: MultiForwardConfig, now: Long): String {
        val timeFormatted = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date(now))
        val batteryInfo = TemplateDataRetriever.getBatteryInfo(context)
        val networkInfo = getNetworkStatus(context)
        val trafficInfo = getTrafficStatus()
        val uptimeInfo = getUptimeString()
        val deviceName = TemplateDataRetriever.getDeviceName()

        val simCards: List<SubscriptionInfo> = runCatching {
            try {
                context.subscriptionManagerCompat().activeSubscriptionInfoList.orEmpty()
            } catch (_: SecurityException) {
                emptyList()
            }
        }.getOrDefault(emptyList())

        fun formatSimSlot(slotIndex: Int, customName: String): String {
            val card = simCards.firstOrNull { it.simSlotIndex == slotIndex }
            return if (card != null) {
                val carrier = card.carrierName?.toString()?.takeIf { it.isNotBlank() }
                    ?: card.displayName?.toString().orEmpty()
                val custom = customName.trim()
                val label = if (custom.isNotBlank() && !custom.equals("SIM ${slotIndex + 1}", ignoreCase = true)) {
                    "$custom ($carrier)"
                } else {
                    carrier.ifBlank { "已激活" }
                }
                "SIM ${slotIndex + 1} · $label"
            } else if (customName.isNotBlank() && !customName.equals("SIM ${slotIndex + 1}", ignoreCase = true)) {
                "$customName (未检测到卡)"
            } else {
                "未插卡 / 离线"
            }
        }

        val sim1Desc = formatSimSlot(0, multiConfig.simOneLabel)
        val sim2Desc = formatSimSlot(1, multiConfig.simTwoLabel)

        val template = HeartbeatConfig(context).customTemplate
        if (template.isNotBlank()) {
            val values = mapOf("DEVICE_NAME" to deviceName, "BATTERY" to batteryInfo,
                "NETWORK" to networkInfo, "TRAFFIC" to trafficInfo, "SIM1" to sim1Desc,
                "SIM2" to sim2Desc, "UPTIME" to uptimeInfo, "TIME" to timeFormatted)
            return Regex("\\{\\{([a-zA-Z0-9_]+)\\}\\}").replace(template) { match ->
                values[match.groupValues[1].uppercase(Locale.ROOT)] ?: match.value
            }
        }
        return buildString {
            appendLine("🟢 【设备定时报活】")
            appendLine("📱 设备机型：$deviceName")
            appendLine("🔋 电池状态：$batteryInfo")
            appendLine("📶 网络环境：$networkInfo")
            appendLine("📊 整机累计流量：$trafficInfo")
            appendLine("💳 卡槽一：$sim1Desc")
            appendLine("💳 卡槽二：$sim2Desc")
            appendLine("⏱️ 开机时间：$uptimeInfo")
            appendLine("🕒 报活时间：$timeFormatted")
        }.trim()
    }

    private fun getNetworkStatus(context: Context): String = runCatching {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return "未知网络"
        val activeNetwork = cm.activeNetwork ?: return "无网络连接"
        val caps = cm.getNetworkCapabilities(activeNetwork) ?: return "无网络连接"
        when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi (已连接)"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "移动数据 (已连接)"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "以太网 (已连接)"
            else -> "已连接"
        }
    }.getOrDefault("未知网络")

    private fun getUptimeString(): String {
        val uptimeMillis = SystemClock.elapsedRealtime()
        val days = TimeUnit.MILLISECONDS.toDays(uptimeMillis)
        val hours = TimeUnit.MILLISECONDS.toHours(uptimeMillis) % 24
        val minutes = TimeUnit.MILLISECONDS.toMinutes(uptimeMillis) % 60
        return if (days > 0) "${days}天 ${hours}小时 ${minutes}分" else "${hours}小时 ${minutes}分"
    }

    private fun getTrafficStatus(): String {
        val received = TrafficStats.getTotalRxBytes()
        val sent = TrafficStats.getTotalTxBytes()
        if (received == TrafficStats.UNSUPPORTED.toLong() || sent == TrafficStats.UNSUPPORTED.toLong()) {
            return "设备不支持统计"
        }
        return "接收 ${formatBytes(received)} · 发送 ${formatBytes(sent)}"
    }

    private fun formatBytes(bytes: Long): String {
        if (bytes < 1024L) return "$bytes B"
        val units = arrayOf("KB", "MB", "GB", "TB")
        var value = bytes.toDouble() / 1024.0
        var unitIndex = 0
        while (value >= 1024.0 && unitIndex < units.lastIndex) {
            value /= 1024.0
            unitIndex++
        }
        return String.format(Locale.getDefault(), "%.1f %s", value, units[unitIndex])
    }

        private const val TAG = "HeartbeatWorker"
        private const val WORK_NAME = "heartbeat_periodic_work"
        private const val SCHEDULE_PREFS = "heartbeat_worker_schedule"
        private const val KEY_LAST_INTERVAL_HOURS = "last_interval_hours"

        fun sync(context: Context, forceUpdate: Boolean = false) {
            val appContext = context.applicationContext
            val config = HeartbeatConfig(appContext)
            val workManager = WorkManager.getInstance(appContext)
            val prefs = appContext.getSharedPreferences(SCHEDULE_PREFS, Context.MODE_PRIVATE)

            if (!config.enabled) {
                prefs.edit().remove(KEY_LAST_INTERVAL_HOURS).apply()
                workManager.cancelUniqueWork(WORK_NAME)
                return
            }

            val interval = config.intervalHours.coerceIn(1, 48).toLong()
            val prevInterval = prefs.getLong(KEY_LAST_INTERVAL_HOURS, -1L)
            val intervalActuallyChanged = prevInterval != -1L && prevInterval != interval
            prefs.edit().putLong(KEY_LAST_INTERVAL_HOURS, interval).apply()

            val request = PeriodicWorkRequestBuilder<HeartbeatWorker>(interval, TimeUnit.HOURS)
                .setInitialDelay(interval, TimeUnit.HOURS)
                .build()

            workManager.enqueueUniquePeriodicWork(
                WORK_NAME,
                if (intervalActuallyChanged) ExistingPeriodicWorkPolicy.UPDATE else ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        }
    }
}
