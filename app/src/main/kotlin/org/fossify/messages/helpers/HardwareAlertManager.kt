package org.fossify.messages.helpers

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.provider.Settings
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import org.fossify.messages.forwarding.ForwardingChannels
import org.fossify.messages.forwarding.MultiChannelForwardWorker
import org.fossify.messages.forwarding.MultiForwardConfig
import org.fossify.messages.forwarding.PushPlusConfig
import org.fossify.messages.forwarding.repository.ChannelRepository
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Unattended backup-phone hardware guardian:
 * 1. AC/USB power disconnect alert (3-minute debounce to ignore brief PD charger renegotiation pulses) + power-restored notice.
 * 2. SIM card absent / out-of-service alert (5-minute debounce, strictly ignoring Airplane Mode and never-inserted SIM slots).
 *
 * Billing Safety Invariant: Hardware alerts NEVER auto-dispatch to paid `SMS_DIRECT` unless the user explicitly selected
 * an `SMS_DIRECT` instance for power alerts (and SIM-absent alerts always exclude `SMS_DIRECT` completely).
 */
object HardwareAlertManager {
    private const val PREFS_NAME = "hardware_alert_state"
    private const val KEY_POWER_ALERTED = "power_disconnected_alerted"
    private const val KEY_KNOWN_SIM_SLOTS = "known_present_sim_slots"
    private const val KEY_SIM_LAST_ALERT_PREFIX = "sim_alert_at_slot_"
    private const val WORK_POWER_VERIFY = "hardware-power-disconnect-verify"
    private const val WORK_SIM_VERIFY = "hardware-sim-health-verify"
    private const val POWER_DEBOUNCE_MINUTES = 3L
    private const val SIM_DEBOUNCE_MINUTES = 5L
    private const val SIM_ALERT_COOLDOWN_MS = 6 * 3600_000L

    fun onPowerDisconnected(context: Context, scheduleVerifyIfNeeded: Boolean = false) {
        val appContext = context.applicationContext
        if (!Config(appContext).enablePowerDisconnectReminder) return
        val req = OneTimeWorkRequestBuilder<PowerDisconnectVerifyWorker>()
            .setInitialDelay(POWER_DEBOUNCE_MINUTES, TimeUnit.MINUTES)
            .build()
        val policy = if (scheduleVerifyIfNeeded) ExistingWorkPolicy.KEEP else ExistingWorkPolicy.REPLACE
        WorkManager.getInstance(appContext)
            .enqueueUniqueWork(WORK_POWER_VERIFY, policy, req)
    }

    fun onPowerConnected(context: Context) {
        val appContext = context.applicationContext
        WorkManager.getInstance(appContext).cancelUniqueWork(WORK_POWER_VERIFY)
        val statePrefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val wasAlerted = statePrefs.getBoolean(KEY_POWER_ALERTED, false)
        if (!wasAlerted) return
        statePrefs.edit().putBoolean(KEY_POWER_ALERTED, false).commit()
        if (!Config(appContext).enablePowerDisconnectReminder) return
        val level = readBatteryPercent(appContext)
        val nowStr = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())
        val devLine = Config(appContext).lowBatteryDeviceName.takeIf(String::isNotBlank)?.let { "设备名称：$it\n" }.orEmpty()
        val body = "🔌 【供电已恢复】\n${devLine}外接电源已重新连接，当前电量：${if (level >= 0) "$level%" else "未知"}\n时间：$nowStr"
        dispatchHardwareAlert(appContext, "供电恢复提醒", body, "power-restored", allowExplicitSmsDirect = true)
    }

    fun onSimStateChanged(context: Context) {
        val appContext = context.applicationContext
        val cfg = Config(appContext)
        if (!cfg.enableSimHealthAlert) return
        refreshKnownPresentSlots(appContext)
        val req = OneTimeWorkRequestBuilder<SimHealthVerifyWorker>()
            .setInitialDelay(SIM_DEBOUNCE_MINUTES, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(appContext)
            .enqueueUniqueWork(WORK_SIM_VERIFY, ExistingWorkPolicy.KEEP, req)
    }

    fun refreshKnownPresentSlots(context: Context): Set<Int> {
        val appContext = context.applicationContext
        val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val existing = prefs.getStringSet(KEY_KNOWN_SIM_SLOTS, emptySet()).orEmpty()
            .mapNotNull { it.toIntOrNull() }
            .toMutableSet()
        val currentlyPresent = detectPresentSimSlots(appContext)
        if (currentlyPresent.isNotEmpty() && !existing.containsAll(currentlyPresent)) {
            existing.addAll(currentlyPresent)
            prefs.edit().putStringSet(KEY_KNOWN_SIM_SLOTS, existing.map(Int::toString).toSet()).apply()
        }
        return existing
    }

    fun resetKnownSimBaselineToCurrent(context: Context) {
        val appContext = context.applicationContext
        val current = detectPresentSimSlots(appContext)
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .apply {
                putStringSet(KEY_KNOWN_SIM_SLOTS, current.map(Int::toString).toSet())
                for (slot in 0..3) {
                    remove("$KEY_SIM_LAST_ALERT_PREFIX$slot")
                }
            }
            .apply()
    }

    internal fun evaluatePowerAlertDecision(
        enabled: Boolean,
        isPlugged: Boolean,
        alreadyAlerted: Boolean,
    ): String = when {
        !enabled -> "DISABLED"
        isPlugged && alreadyAlerted -> "CLEAR_ALERTED"
        isPlugged -> "OK_PLUGGED"
        alreadyAlerted -> "ALREADY_ALERTED"
        else -> "SEND_DISCONNECT_ALERT"
    }

    internal fun evaluateSimSlotAlertDecision(
        enabled: Boolean,
        isAirplaneMode: Boolean,
        knownPresentSlots: Set<Int>,
        slotIndex: Int,
        isSlotCurrentlyHealthy: Boolean,
        lastAlertAtMs: Long,
        nowMs: Long,
    ): String {
        if (!enabled || isAirplaneMode) return "SKIP"
        if (slotIndex !in knownPresentSlots) return "SKIP_EMPTY_SLOT"
        if (isSlotCurrentlyHealthy) {
            return if (lastAlertAtMs > 0L) "CLEAR_RECOVERY" else "HEALTHY"
        }
        if (lastAlertAtMs > 0L && nowMs - lastAlertAtMs < SIM_ALERT_COOLDOWN_MS) {
            return "COOLDOWN"
        }
        return "SEND_SIM_ALERT"
    }

    fun runPeriodicChecks(context: Context) {
        val appContext = context.applicationContext
        val cfg = Config(appContext)
        if (cfg.enablePowerDisconnectReminder) {
            val plugged = isPowerPlugged(appContext)
            if (!plugged) {
                onPowerDisconnected(appContext, scheduleVerifyIfNeeded = true)
            } else {
                onPowerConnected(appContext)
            }
        }
        if (cfg.enableSimHealthAlert) {
            onSimStateChanged(appContext)
        }
    }

    internal fun checkAndDispatchPowerNow(context: Context) {
        val appContext = context.applicationContext
        val cfg = Config(appContext)
        val statePrefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val plugged = isPowerPlugged(appContext)
        val alerted = statePrefs.getBoolean(KEY_POWER_ALERTED, false)
        when (evaluatePowerAlertDecision(cfg.enablePowerDisconnectReminder, plugged, alerted)) {
            "CLEAR_ALERTED" -> statePrefs.edit().putBoolean(KEY_POWER_ALERTED, false).commit()
            "SEND_DISCONNECT_ALERT" -> {
                val level = readBatteryPercent(appContext)
                val nowStr = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())
                val devLine = cfg.lowBatteryDeviceName.takeIf(String::isNotBlank)?.let { "设备名称：$it\n" }.orEmpty()
                val body = "⚠️ 【断电告警】\n${devLine}备用机外接电源已断开超过 ${POWER_DEBOUNCE_MINUTES} 分钟！\n当前剩余电量：${if (level >= 0) "$level%" else "未知"}\n时间：$nowStr"
                if (dispatchHardwareAlert(appContext, "断电告警", body, "power-disconnect", allowExplicitSmsDirect = true)) {
                    statePrefs.edit().putBoolean(KEY_POWER_ALERTED, true).commit()
                }
            }
        }
    }

    internal fun checkAndDispatchSimHealthNow(context: Context) {
        val appContext = context.applicationContext
        val cfg = Config(appContext)
        if (!cfg.enableSimHealthAlert) return
        val airplane = runCatching {
            Settings.Global.getInt(appContext.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1
        }.getOrDefault(false)
        val statePrefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val knownSlots = refreshKnownPresentSlots(appContext)
        if (knownSlots.isEmpty()) return
        val healthySlots = detectHealthySimSlots(appContext)
        val multiCfg = MultiForwardConfig(appContext)
        val now = System.currentTimeMillis()

        for (slot in knownSlots.sorted()) {
            val key = "$KEY_SIM_LAST_ALERT_PREFIX$slot"
            val lastAlert = statePrefs.getLong(key, 0L)
            val isHealthy = slot in healthySlots
            when (evaluateSimSlotAlertDecision(true, airplane, knownSlots, slot, isHealthy, lastAlert, now)) {
                "CLEAR_RECOVERY" -> statePrefs.edit().remove(key).apply()
                "SEND_SIM_ALERT" -> {
                    val customLabel = multiCfg.customSimLabel(slot).takeIf(String::isNotBlank)?.let { "（$it）" }.orEmpty()
                    val devLine = cfg.lowBatteryDeviceName.takeIf(String::isNotBlank)?.let { "设备名称：$it\n" }.orEmpty()
                    val nowStr = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date(now))
                    val body = "📵 【SIM 卡异常告警】\n${devLine}检测到卡槽 SIM${slot + 1}$customLabel 已掉卡或持续无服务，当前无法正常接收短信/来电，请及时检查卡槽或话费状态！\n时间：$nowStr"
                    if (dispatchHardwareAlert(appContext, "SIM卡异常告警", body, "sim-health-slot$slot", allowExplicitSmsDirect = false)) {
                        statePrefs.edit().putLong(key, now).commit()
                    }
                }
            }
        }
    }

    private fun isPowerPlugged(context: Context): Boolean {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val plugged = intent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        return plugged != 0
    }

    private fun readBatteryPercent(context: Context): Int {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return -1
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        return if (level >= 0 && scale > 0) ((level.toLong() * 100L) / scale).toInt() else -1
    }

    private fun detectPresentSimSlots(context: Context): Set<Int> {
        val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager ?: return emptySet()
        val result = mutableSetOf<Int>()
        val slotCount = runCatching { maxOf(tm.activeModemCount, 2).coerceAtMost(4) }.getOrDefault(2)
        for (slot in 0 until slotCount) {
            val simState = runCatching { tm.getSimState(slot) }.getOrDefault(TelephonyManager.SIM_STATE_UNKNOWN)
            if (simState == TelephonyManager.SIM_STATE_READY) {
                result += slot
            }
        }
        if (result.isEmpty() &&
            androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.READ_PHONE_STATE) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            runCatching {
                val sm = context.getSystemService(SubscriptionManager::class.java)
                sm?.activeSubscriptionInfoList?.forEach { info ->
                    if (info.simSlotIndex in 0 until slotCount) result += info.simSlotIndex
                }
            }
        }
        return result
    }

    private fun detectHealthySimSlots(context: Context): Set<Int> {
        val present = detectPresentSimSlots(context)
        if (present.isEmpty()) return emptySet()
        if (androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.READ_PHONE_STATE) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            return present
        }
        val sm = context.getSystemService(SubscriptionManager::class.java) ?: return present
        val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager ?: return present
        val healthy = mutableSetOf<Int>()
        for (slot in present) {
            val subInfo = runCatching { sm.activeSubscriptionInfoList?.firstOrNull { it.simSlotIndex == slot } }.getOrNull()
            if (subInfo == null) continue
            val subTm = runCatching { tm.createForSubscriptionId(subInfo.subscriptionId) }.getOrDefault(tm)
            val ss = runCatching { subTm.serviceState }.getOrNull()
            // Treat voice IN_SERVICE or data-only PS registration (isRegistered on Android R+) as healthy SIM
            val dataRegistered = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R && ss != null) {
                ss.networkRegistrationInfoList.any { reg -> reg.isRegistered }
            } else {
                false
            }
            if (ss == null || ss.state == android.telephony.ServiceState.STATE_IN_SERVICE || dataRegistered) {
                healthy += slot
            }
        }
        return healthy
    }

    private fun dispatchHardwareAlert(
        context: Context,
        senderTitle: String,
        body: String,
        prefix: String,
        allowExplicitSmsDirect: Boolean,
    ): Boolean {
        val cfg = Config(context)
        val allEnabledInstances = ChannelRepository.getInstance(context).getEnabledInstances()
            .filterNot { it.id.startsWith("catalog:") }
        val selectedInstances = when {
            cfg.hasLowBatteryInstanceSelection -> {
                allEnabledInstances.filter { inst ->
                    inst.id in cfg.lowBatteryChannelInstanceIds &&
                        (allowExplicitSmsDirect || inst.channelType != ForwardingChannels.SMS_DIRECT)
                }
            }
            cfg.lowBatteryChannels.isNotEmpty() -> {
                allEnabledInstances.filter { inst ->
                    inst.channelType in cfg.lowBatteryChannels && inst.channelType != ForwardingChannels.SMS_DIRECT
                }
            }
            else -> {
                allEnabledInstances.filter { it.channelType != ForwardingChannels.SMS_DIRECT }
            }
        }
        val instanceTypes = allEnabledInstances.mapTo(mutableSetOf()) { it.channelType }
        val multiCfg = MultiForwardConfig(context)
        val legacyChannels = if (cfg.hasLowBatteryInstanceSelection) {
            emptySet()
        } else {
            val base = if (cfg.lowBatteryChannels.isNotEmpty()) {
                multiCfg.enabledChannelIds().intersect(cfg.lowBatteryChannels)
            } else {
                multiCfg.enabledChannelIds()
            }
            base.filterNotTo(mutableSetOf()) {
                it in instanceTypes || it == ForwardingChannels.SMS_DIRECT
            }.also { set ->
                if (ForwardingChannels.PUSHPLUS !in instanceTypes && PushPlusConfig(context).enabled &&
                    (cfg.lowBatteryChannels.isEmpty() || ForwardingChannels.PUSHPLUS in cfg.lowBatteryChannels)
                ) {
                    set += ForwardingChannels.PUSHPLUS
                }
            }
        }
        if (selectedInstances.isEmpty() && legacyChannels.isEmpty()) return false
        val now = System.currentTimeMillis()
        val eventId = "$prefix-${UUID.randomUUID()}"
        selectedInstances.forEach { instance ->
            MultiChannelForwardWorker.enqueueSingle(
                context = context,
                sender = senderTitle,
                body = body,
                receivedAt = now,
                subscriptionId = -1,
                uniqueId = "$eventId-${instance.id}",
                targetChannel = instance.channelType,
                allowedChannels = setOf(instance.id),
                isTest = false,
                targetInstanceId = instance.id,
                bodyAlreadyRendered = true,
            )
        }
        legacyChannels.forEach { ch ->
            MultiChannelForwardWorker.enqueueSingle(
                context = context,
                sender = senderTitle,
                body = body,
                receivedAt = now,
                subscriptionId = -1,
                uniqueId = "$eventId-$ch",
                targetChannel = ch,
                allowedChannels = setOf(ch),
                isTest = false,
                bodyAlreadyRendered = true,
            )
        }
        return true
    }
}

class PowerDisconnectVerifyWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        HardwareAlertManager.checkAndDispatchPowerNow(applicationContext)
        return Result.success()
    }
}

class SimHealthVerifyWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        HardwareAlertManager.checkAndDispatchSimHealthNow(applicationContext)
        return Result.success()
    }
}
