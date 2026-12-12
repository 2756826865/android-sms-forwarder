package org.fossify.messages.observability.bundle

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.fossify.messages.compatibility.CompatibilityManager
import org.fossify.messages.extensions.getMessagesDB
import org.fossify.messages.observability.crash.CrashDiagnosticsHandler
import org.fossify.messages.observability.log.RingBufferLogManager
import org.fossify.messages.observability.perf.PerformanceTracker
import org.fossify.messages.security.audit.SecurityAuditManager
import org.fossify.messages.security.crypto.KeyStoreHelper
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

data class DiagnosticBundleResult(
    val exportTimestamp: Long,
    val isEncrypted: Boolean,
    val bundleContent: String,
    val checksumSha256: String,
    val summaryItemCount: Int
)

/**
 * 加密诊断包生成器 (用于一键导出运维与排障数据)
 */
object DiagnosticBundleGenerator {

    suspend fun generateBundle(
        context: Context,
        encryptWithKeyStore: Boolean = false
    ): DiagnosticBundleResult = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val timeFmt = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", java.util.Locale.US)
        val db = context.getMessagesDB()

        val root = JSONObject().apply {
            put("bundleVersion", "1.3.3")
            put("format", if (encryptWithKeyStore) "keystore_encrypted" else "plain_text_json")
            put("generatedAt", now)
            put("generatedTime", timeFmt.format(java.util.Date(now)))
        }

        // Read-only checks: never request permissions, change roles or send test messages.
        val collectionStatus = JSONObject()
        root.put("collectionStatus", collectionStatus)
        fun collectionError(section: String, error: Throwable) {
            collectionStatus.put(section, JSONObject().put("status", "collection_failed")
                .put("errorType", error.javaClass.simpleName))
        }
        root.put("application", JSONObject().apply {
            put("packageName", context.packageName)
            put("versionName", org.fossify.messages.BuildConfig.VERSION_NAME)
            put("versionCode", org.fossify.messages.BuildConfig.VERSION_CODE)
        })
        val permissions = JSONObject()
        listOf("READ_SMS", "RECEIVE_SMS", "SEND_SMS", "READ_PHONE_STATE",
            "READ_CONTACTS", "RECEIVE_MMS", "RECEIVE_WAP_PUSH").forEach { name ->
            permissions.put(name, context.checkSelfPermission("android.permission.$name") ==
                android.content.pm.PackageManager.PERMISSION_GRANTED)
        }
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            permissions.put("POST_NOTIFICATIONS", context.checkSelfPermission("android.permission.POST_NOTIFICATIONS") ==
                android.content.pm.PackageManager.PERMISSION_GRANTED)
        }
        root.put("permissions", permissions)
        root.put("smsRole", JSONObject().apply {
            try {
                val holder = android.provider.Telephony.Sms.getDefaultSmsPackage(context)
                put("defaultPackage", holder ?: JSONObject.NULL)
                put("isDefault", holder == context.packageName)
                put("status", if (holder == null) "unknown" else "observed")
            } catch (e: Exception) {
                put("status", "collection_failed")
                put("errorType", e.javaClass.simpleName)
            }
            put("vendorRestrictions", "not_verified")
        })

        // 1. 设备画像与兼容状态
        val profile = CompatibilityManager.deviceProfile
        val oemObj = JSONObject().apply {
            put("brand", profile.brand.name)
            put("manufacturer", profile.manufacturer)
            put("model", profile.model)
            put("romName", profile.romName)
            put("romVersion", profile.romVersion.ifBlank { "unknown" })
            put("androidVersion", android.os.Build.VERSION.RELEASE)
            put("apiLevel", profile.apiLevel)
            put("isBatteryOptimized", !CompatibilityManager.backgroundCompat.isBatteryOptimizationIgnored(context))
        }
        root.put("deviceProfile", oemObj)

        // 2. 性能遥测数据
        val perfMap = PerformanceTracker.getAllSummaries()
        val perfObj = JSONObject()
        perfMap.forEach { (name, summary) ->
            perfObj.put(name, JSONObject().apply {
                put("count", summary.count)
                put("avgMs", "%.2f".format(summary.avgDurationMs))
                put("minMs", summary.minDurationMs)
                put("maxMs", summary.maxDurationMs)
            })
        }
        root.put("performanceMetrics", perfObj)
        root.put("performanceScope", "Only explicitly instrumented operations in the current process; not all SMS or channel activity")

        // 3. 自愈审计记录
        val recoveryRecords = runCatching { db.RecoveryRecordDao().queryLatest(50) }
            .onFailure { collectionError("recoveryAudit", it) }.getOrDefault(emptyList())
        val recArr = JSONArray()
        recoveryRecords.forEach { rec ->
            recArr.put(JSONObject().apply {
                put("scanTime", rec.scanTime)
                put("triggerSource", rec.triggerSource)
                put("objectType", rec.objectType)
                put("actionTaken", rec.actionTaken)
                put("details", RingBufferLogManager.maskSensitiveContent(rec.detailMessage.orEmpty()))
            })
        }
        root.put("recoveryAudit", recArr)

        // 4. Outbox 队列深度
        val outboxObj = JSONObject().apply {
            put("pendingCount", runCatching { db.OutboxTaskDao().getPendingTaskCount() }
                .onFailure { collectionError("outboxStatus.pendingCount", it) }.getOrNull() ?: JSONObject.NULL)
            put("retryCount", runCatching { db.OutboxTaskDao().getRetryTaskCount() }
                .onFailure { collectionError("outboxStatus.retryCount", it) }.getOrNull() ?: JSONObject.NULL)
            put("failedCount", runCatching { db.OutboxTaskDao().getFailedTaskCount() }
                .onFailure { collectionError("outboxStatus.failedCount", it) }.getOrNull() ?: JSONObject.NULL)
        }
        root.put("outboxStatus", outboxObj)

        // 4b. 网关运行态与功能开关快照（不含任何 Token/密码明文）
        runCatching {
            val mf = org.fossify.messages.forwarding.MultiForwardConfig(context)
            val channelRepo = org.fossify.messages.forwarding.repository.ChannelRepository.getInstance(context)
            val ruleRepo = org.fossify.messages.forwarding.repository.RuleRepository.getInstance(context)
            val remoteRepo = org.fossify.messages.remote.repository.RemoteSourceRepository.getInstance(context)
            val instances = channelRepo.instancesFlow.value.filter { !it.id.startsWith("catalog:") }
            val rules = ruleRepo.rulesFlow.value
            val sources = remoteRepo.sourcesFlow.value
            root.put("gatewayState", JSONObject().apply {
                put("keepAliveServiceEnabled", mf.keepAliveServiceEnabled)
                val stats = org.fossify.messages.services.BackgroundActivityStats.current.value
                put("processServiceStartCommands", stats.serviceStarts)
                put("processSmsServiceReuses", stats.reusedReceipts)
                put("processSmsRecoveryScans", stats.recoveryScans)
                put("processEmptyAlertChecks", stats.emptyAlertChecks)
                put("processSmsNotificationEvents", JSONObject().apply {
                    for (event in org.fossify.messages.services.SmsNotificationStats.entries) {
                        put(event.name, event.count.value)
                    }
                })
                put("keepAliveObservedStatus", org.fossify.messages.services.SmsKeepAliveService.observedStatus(context))
                put("notificationListenerEnabled", org.fossify.messages.services.NotificationForwardListenerService.isNotificationAccessGranted(context))
                put("forwardingPaused", org.fossify.messages.forwarding.ForwardingPauseController.isPaused(context))
                put("channelCount", instances.size)
                put("enabledChannelCount", instances.count { it.enabled })
                put("channels", JSONArray().apply {
                    instances.forEach { inst ->
                        put(JSONObject()
                            .put("id", inst.id)
                            .put("type", inst.channelType)
                            .put("name", inst.name)
                            .put("enabled", inst.enabled)
                            .put("configured", inst.hasDispatchConfiguration()))
                    }
                })
                put("rulesEnabled", ruleRepo.isRulesEnabled())
                put("rulesScope", ruleRepo.getScope())
                put("ruleCount", rules.size)
                put("lastRuleDecision", RingBufferLogManager.maskSensitiveContent(ruleRepo.getLastDecision()))
                put("remoteSourceCount", sources.size)
                put("remoteSources", JSONArray().apply {
                    sources.forEach { src ->
                        put(JSONObject()
                            .put("id", src.id)
                            .put("type", src.type.name)
                            .put("enabled", src.enabled)
                            .put("state", src.connectionState.name))
                    }
                })
                put("localHttpApiRunning", org.fossify.messages.remote.LocalHttpApiServer.isRunning())
                put("burstProtectionEnabled", mf.burstProtectionEnabled)
                put("networkFailoverSmsDirectEnabled", mf.smsDirectNetworkFailoverEnabled)
                put("keepNumberActiveCount", org.fossify.messages.messaging.KeepNumberScheduler.getRules(context).count { it.enabled })
            })
        }.onFailure { collectionError("gatewayState", it) }

        // 5. 内存环形日志 (全量 1000 条时间顺序脱敏日志，包含线程与异常详情)
        val logs = RingBufferLogManager.getAllLogsChronological(1000)
        val logsArr = JSONArray()
        logs.forEach { log ->
            logsArr.put(JSONObject()
                .put("timestamp", log.timestamp)
                .put("time", timeFmt.format(java.util.Date(log.timestamp)))
                .put("level", log.level.name)
                .put("thread", log.threadName)
                .put("tag", log.tag)
                .put("message", log.message)
                .apply {
                    if (!log.throwableDetails.isNullOrBlank()) {
                        put("throwable", log.throwableDetails)
                    }
                })
        }
        root.put("recentLogs", logsArr)

        // 5b. 当前应用进程自身系统 Logcat 缓冲（免权限读取本 PID 最近 500 行底层日志，脱敏输出）
        val processLogcatArr = JSONArray()
        runCatching {
            val pid = android.os.Process.myPid().toString()
            val proc = ProcessBuilder("logcat", "-d", "--pid=$pid", "-v", "threadtime", "-t", "500")
                .redirectErrorStream(true)
                .start()
            val ring = ArrayDeque<String>(500)
            val ringLock = Any()
            val readerThread = Thread({
                runCatching {
                    proc.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                        var scanned = 0
                        while (scanned < 8_000) {
                            val line = reader.readLine() ?: break
                            scanned++
                            if (line.contains("Unrecognized Option", ignoreCase = true)) continue
                            synchronized(ringLock) {
                                if (ring.size >= 500) ring.removeFirst()
                                ring.addLast(line)
                            }
                        }
                    }
                }
            }, "diag-logcat-reader").apply {
                isDaemon = true
                start()
            }
            try {
                val finished = proc.waitFor(2, java.util.concurrent.TimeUnit.SECONDS)
                if (!finished) {
                    proc.destroyForcibly()
                }
                readerThread.join(500L)
            } finally {
                if (proc.isAlive) {
                    proc.destroyForcibly()
                }
            }
            val recentLines = synchronized(ringLock) { ring.toList() }
            recentLines.forEach { line ->
                processLogcatArr.put(RingBufferLogManager.maskSensitiveContent(line))
            }
        }.onFailure { collectionError("processLogcat", it) }
        root.put("processLogcat", processLogcatArr)

        // 6. 安全审计事件 (脱敏摘要)
        val securityEvents = SecurityAuditManager.getRecentAuditEvents(30)
        val secArr = JSONArray()
        securityEvents.forEach { sec ->
            secArr.put(JSONObject().put("timestamp", sec.timestamp)
                .put("eventType", sec.eventType.name).put("targetHash", sec.targetKeyHash))
        }
        root.put("securityAuditEvents", secArr)

        // 7. 最近崩溃快照 (如果有)
        CrashDiagnosticsHandler.getLastCrashSnapshot(context)?.let { crash ->
            val crashObj = JSONObject().apply {
                put("timestamp", crash.timestamp)
                put("exceptionClass", crash.exceptionClass)
                put("exceptionMessage", RingBufferLogManager.maskSensitiveContent(crash.exceptionMessage))
                put("stackTraceSummary", RingBufferLogManager.maskSensitiveContent(crash.stackTraceSummary))
            }
            root.put("lastCrash", crashObj)
        }

        listOf("performanceMetrics" to "process_memory_no_samples",
            "recentLogs" to "process_memory_no_events", "securityAuditEvents" to "process_memory_no_events",
            "recoveryAudit" to "no_records").forEach { (section, emptyReason) ->
            if (!collectionStatus.has(section)) {
                val value = root.get(section)
                val empty = when (value) {
                    is JSONObject -> value.length() == 0
                    is JSONArray -> value.length() == 0
                    else -> false
                }
                collectionStatus.put(section, JSONObject().put("status", if (empty) emptyReason else "collected"))
            }
        }
        root.put("sendLogs", SendLogCollector.collect(context))
        val plainJson = root.toString(2)
        val checksum = calculateSha256(plainJson)

        var encryptedSuccess = false
        val finalContent = if (encryptWithKeyStore) {
            runCatching { KeyStoreHelper.encrypt(plainJson) }
                .onSuccess { encryptedSuccess = it.isNotEmpty() }
                .getOrNull()
                ?.takeIf(String::isNotEmpty)
                ?: plainJson
        } else {
            plainJson
        }

        DiagnosticBundleResult(
            exportTimestamp = now,
            isEncrypted = encryptWithKeyStore && encryptedSuccess,
            bundleContent = finalContent,
            checksumSha256 = checksum,
            summaryItemCount = recoveryRecords.size + logs.size + securityEvents.size
        )
    }

    private fun calculateSha256(text: String): String {
        return try {
            val md = MessageDigest.getInstance("SHA-256")
            md.digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        } catch (e: Exception) {
            "unknown_checksum"
        }
    }
}
