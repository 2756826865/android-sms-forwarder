package org.fossify.messages.helpers

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import org.fossify.messages.R
import org.fossify.messages.forwarding.ForwardingChannels
import org.fossify.messages.forwarding.MultiChannelForwardWorker
import org.fossify.messages.forwarding.MultiForwardConfig
import org.fossify.messages.forwarding.PushPlusConfig
import org.fossify.messages.forwarding.repository.ChannelRepository
import java.util.UUID
import java.util.concurrent.TimeUnit

class LowBatteryCheckWorker(
    private val appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val config = Config(appContext)
        runCatching { HardwareAlertManager.runPeriodicChecks(appContext) }
        runCatching { ExpiredOtpCleaner.runIfDue(appContext) }

        if (!config.enableLowBatteryReminder) {
            return Result.success()
        }

        val batteryLevel = getBatteryLevel()
        if (batteryLevel == -1) {
            return Result.success()
        }
        val threshold = config.lowBatteryThreshold
        // Recovery must be observed even while all selected channels are unavailable.
        if (batteryLevel > threshold) {
            config.lowBatteryLastNotifiedLevel = -1
            return Result.success()
        }

        val selectedInstanceIds = config.lowBatteryChannelInstanceIds
        val allEnabledInstances = ChannelRepository.getInstance(appContext).getEnabledInstances()
            .filterNot { it.id.startsWith("catalog:") }
        val selectedChannels = config.lowBatteryChannels
        val selectedInstances = when {
            config.hasLowBatteryInstanceSelection -> {
                allEnabledInstances.filter { it.id in selectedInstanceIds }
            }
            selectedChannels.isNotEmpty() -> {
                allEnabledInstances.filter { it.channelType in selectedChannels }
            }
            else -> {
                allEnabledInstances.filter { it.channelType != ForwardingChannels.SMS_DIRECT }
            }
        }
        val instanceManagedTypes = allEnabledInstances.mapTo(mutableSetOf()) { it.channelType }
        val multiConfig = MultiForwardConfig(appContext)
        val baseLegacyChannels = if (selectedChannels.isNotEmpty()) {
            multiConfig.enabledChannelIds().intersect(selectedChannels)
        } else {
            multiConfig.enabledChannelIds().filterNotTo(mutableSetOf()) { it == ForwardingChannels.SMS_DIRECT }
        }
        val enabledMultiChannels = baseLegacyChannels
            .filterNotTo(mutableSetOf()) { it in instanceManagedTypes }
        val pushPlusEnabled = ForwardingChannels.PUSHPLUS !in instanceManagedTypes &&
            PushPlusConfig(appContext).enabled &&
            (selectedChannels.isEmpty() || ForwardingChannels.PUSHPLUS in selectedChannels)

        if (config.hasLowBatteryInstanceSelection && selectedInstances.isEmpty()) {
            return Result.success()
        }
        if (!config.hasLowBatteryInstanceSelection &&
            selectedInstances.isEmpty() &&
            enabledMultiChannels.isEmpty() &&
            !pushPlusEnabled
        ) {
            return Result.success()
        }

        val lastNotifiedLevel = config.lowBatteryLastNotifiedLevel

        if (batteryLevel <= threshold && lastNotifiedLevel == -1) {
            val title = appContext.getString(R.string.low_battery_alert_title)
            val body = appContext.getString(R.string.low_battery_alert_body, threshold, batteryLevel)
            val deviceName = config.lowBatteryDeviceName
            val content = if (deviceName.isBlank()) "$title\n$body" else {
                val deviceLine = appContext.getString(R.string.low_battery_device_name_line, deviceName)
                "$title\n$deviceLine\n$body"
            }

            try {
                // Claim before enqueue so a process death cannot enqueue the same alert twice.
                config.lowBatteryLastNotifiedLevel = batteryLevel
                // A new low-battery episode must not overwrite or collide with an older alert.
                // All destinations below share this event ID; WorkManager retries keep it unchanged.
                val uniqueId = "low-battery-$threshold-${UUID.randomUUID()}"
                val now = System.currentTimeMillis()
                selectedInstances.forEach { instance ->
                    MultiChannelForwardWorker.enqueueSingle(
                        context = appContext,
                        sender = appContext.getString(R.string.low_battery_system_sender),
                        body = content,
                        receivedAt = now,
                        subscriptionId = -1,
                        uniqueId = "$uniqueId-${instance.id}",
                        targetChannel = instance.channelType,
                        allowedChannels = setOf(instance.id),
                        isTest = false,
                        targetInstanceId = instance.id,
                        bodyAlreadyRendered = true
                    )
                }
                if (!config.hasLowBatteryInstanceSelection) {
                    val allSelectedLegacy = buildSet {
                        addAll(enabledMultiChannels)
                        if (pushPlusEnabled) add(ForwardingChannels.PUSHPLUS)
                    }
                    allSelectedLegacy.forEach { channel ->
                        MultiChannelForwardWorker.enqueueSingle(
                            context = appContext,
                            sender = appContext.getString(R.string.low_battery_system_sender),
                            body = content,
                            receivedAt = now,
                            subscriptionId = -1,
                            uniqueId = "$uniqueId-$channel",
                            targetChannel = channel,
                            allowedChannels = setOf(channel),
                            isTest = false,
                            bodyAlreadyRendered = true
                        )
                    }
                }
            } catch (_: Exception) {
                config.lowBatteryLastNotifiedLevel = -1
                return Result.retry()
            }
        }

        return Result.success()
    }

    private fun getBatteryLevel(): Int {
        val batteryIntent = appContext.registerReceiver(
            null,
            IntentFilter(Intent.ACTION_BATTERY_CHANGED),
        )

        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1

        if (level < 0 || scale <= 0 || level > scale) {
            return -1
        }

        return ((level.toLong() * 100) / scale).toInt()
    }

    companion object {
        const val UNIQUE_PERIODIC = "low-battery-check-periodic"

        fun sync(context: Context) {
            val config = Config(context)
            val anyPeriodicFeature = config.enableLowBatteryReminder ||
                config.enablePowerDisconnectReminder ||
                config.enableSimHealthAlert ||
                config.autoCleanExpiredOtpDays > 0
            if (anyPeriodicFeature) {
                schedule(context)
            } else {
                WorkManager.getInstance(context).cancelUniqueWork(UNIQUE_PERIODIC)
            }
        }

        private fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<LowBatteryCheckWorker>(
                15, TimeUnit.MINUTES,
            ).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                UNIQUE_PERIODIC,
                ExistingPeriodicWorkPolicy.KEEP,
                request,
            )
        }
    }
}
