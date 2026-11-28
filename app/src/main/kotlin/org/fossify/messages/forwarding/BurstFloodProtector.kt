package org.fossify.messages.forwarding

import android.content.Context
import android.content.SharedPreferences
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import org.fossify.messages.autofill.VerificationCodeExtractor
import org.fossify.messages.forwarding.repository.ChannelRepository
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Protects downstream webhook/bot accounts (DingTalk / Feishu / WeCom / Bark / PushPlus) from rate-limit bans
 * during malicious SMS bombing attacks, WITHOUT dropping a single message locally!
 *
 * Behavior when `burstProtectionEnabled == true`:
 * - Tracks arrival timestamps of incoming SMS within a 30-second sliding window.
 * - Normal traffic (<= `burstThresholdCount`, default 8 messages / 30s) is forwarded at **0ms zero delay** as usual!
 * - Once traffic exceeds `burstThresholdCount` within 30s, subsequent burst messages are folded into an in-memory +
 *   disk-backed digest buffer and flushed once every 15 seconds as a single consolidated summary card!
 */
object BurstFloodProtector {
    private const val WINDOW_MS = 30_000L
    private const val FLUSH_DELAY_SECONDS = 15L
    private const val STALE_DIGEST_MAX_AGE_MS = 5 * 60_000L
    private const val EXPIRED_DIGEST_MAX_AGE_MS = 24 * 60 * 60_000L
    private const val WORK_FLUSH = "burst-flood-digest-flush"
    private const val MAX_BUFFERED_ITEMS = 100
    private const val PREFS_NAME = "burst_flood_digest"
    private const val KEY_ITEMS = "pending_items"
    private const val KEY_OVERFLOW = "overflow_count"
    const val TARGET_ALL = "ALL"

    data class BufferedSmsItem(
        val sender: String,
        val body: String,
        val receivedAt: Long,
        val code: String?,
        val targetKeys: Set<String> = setOf(TARGET_ALL),
    ) {
        fun toJson(): JSONObject = JSONObject()
            .put("sender", sender)
            .put("body", body)
            .put("receivedAt", receivedAt)
            .put("code", code.orEmpty())
            .put("targets", JSONArray(targetKeys.toList()))

        companion object {
            fun fromJson(obj: JSONObject): BufferedSmsItem {
                val parsedTargets = buildSet {
                    val arr = obj.optJSONArray("targets")
                    if (arr != null) {
                        for (i in 0 until arr.length()) {
                            arr.optString(i).trim().takeIf(String::isNotBlank)?.let(::add)
                        }
                    }
                }.ifEmpty { setOf(TARGET_ALL) }
                return BufferedSmsItem(
                    sender = obj.optString("sender"),
                    body = obj.optString("body"),
                    receivedAt = obj.optLong("receivedAt", 0L),
                    code = obj.optString("code").takeIf(String::isNotBlank),
                    targetKeys = parsedTargets,
                )
            }
        }
    }

    private val lock = Any()
    private val recentTimestamps = ArrayDeque<Long>()
    private val pendingDigest = ArrayList<BufferedSmsItem>()
    private var overflowCount = 0
    private var loadedFromDisk = false

    internal fun resetForTesting(prefs: SharedPreferences? = null) = synchronized(lock) {
        recentTimestamps.clear()
        pendingDigest.clear()
        overflowCount = 0
        loadedFromDisk = false
        prefs?.edit()?.clear()?.commit()
    }

    private fun ensureLoadedLocked(prefs: SharedPreferences?) {
        if (loadedFromDisk || prefs == null) return
        loadedFromDisk = true
        if (pendingDigest.isNotEmpty()) return
        runCatching {
            val raw = prefs.getString(KEY_ITEMS, "[]").orEmpty()
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                if (pendingDigest.size >= MAX_BUFFERED_ITEMS) break
                arr.optJSONObject(i)?.let { pendingDigest.add(BufferedSmsItem.fromJson(it)) }
            }
            overflowCount = prefs.getInt(KEY_OVERFLOW, 0).coerceAtLeast(0)
        }
    }

    private fun persistLocked(prefs: SharedPreferences?) {
        if (prefs == null) return
        runCatching {
            val arr = JSONArray()
            pendingDigest.forEach { arr.put(it.toJson()) }
            prefs.edit()
                .putString(KEY_ITEMS, arr.toString())
                .putInt(KEY_OVERFLOW, overflowCount)
                .commit()
        }
    }

    fun hasPendingItems(context: Context): Boolean {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return synchronized(lock) {
            ensureLoadedLocked(prefs)
            pendingDigest.isNotEmpty()
        }
    }

    /**
     * Resolves the network channel/instance target keys permitted for this SMS:
     * - When rules are enabled (`ruleDecision != null`): returns the exact `instance:<id>` / `legacy:<channelType>`
     *   network targets authorized by `ruleDecision` (empty if DND blocked, 0 rules matched, or only `SMS_DIRECT` matched).
     * - When rules are disabled (`ruleDecision == null`): returns `setOf("ALL")` if at least one network channel/instance
     *   is enabled, or `emptySet()` if zero network channels are enabled (e.g. `SMS_DIRECT`-only setup).
     */
    fun resolvePermittedNetworkTargetKeys(
        context: Context,
        ruleDecision: ForwardingRuleDecision? = null,
    ): Set<String> {
        val appContext = context.applicationContext
        val defaultNetworkTargets = resolveActiveNetworkTargetKeys(appContext)
        if (ruleDecision == null) {
            return if (defaultNetworkTargets.isEmpty()) emptySet() else setOf(TARGET_ALL)
        }
        if (ruleDecision.isDndBlocked || ruleDecision.targets.isEmpty()) {
            return emptySet()
        }
        val multiCfg = MultiForwardConfig(appContext)
        val allInstances = runCatching {
            ChannelRepository.getInstance(appContext).getInstances()
        }.getOrElse { multiCfg.channelInstances() }
            .filterNot { it.id.startsWith("catalog:") }
        val instancesById = allInstances.associateBy { it.id }
        val managedLegacyTypes = multiCfg.managedLegacyChannelTypes()
        val pushPlusCfg = runCatching { PushPlusConfig(appContext) }.getOrNull()

        return buildSet {
            for (target in ruleDecision.targets) {
                if (target.instanceId.isNotBlank()) {
                    val inst = instancesById[target.instanceId] ?: continue
                    if (!inst.enabled || inst.channelType == ForwardingChannels.SMS_DIRECT) continue
                    if (inst.channelType == ForwardingChannels.CHANNEL_GROUP) {
                        val mode = inst.optString("executionMode", GroupExecutionPolicy.ALL)
                        val memberIds = runCatching {
                            val arr = JSONObject(inst.configJson).optJSONArray("members")
                            buildList {
                                if (arr != null) {
                                    for (i in 0 until arr.length()) {
                                        arr.optString(i).trim().takeIf(String::isNotBlank)?.let(::add)
                                    }
                                }
                            }
                        }.getOrDefault(emptyList())
                        val validNetworkMembers = memberIds.mapNotNull { instancesById[it] }
                            .filter { it.enabled && it.hasDispatchConfiguration() && it.channelType != ForwardingChannels.SMS_DIRECT && it.channelType != ForwardingChannels.CHANNEL_GROUP }
                        if (validNetworkMembers.isNotEmpty()) {
                            if (mode == GroupExecutionPolicy.ALL) {
                                validNetworkMembers.forEach { add("instance:${it.id}") }
                            } else {
                                add("instance:${inst.id}")
                            }
                        }
                    } else if (inst.hasDispatchConfiguration() && inst.channelType in ForwardingChannels.networkChannels) {
                        add("instance:${inst.id}")
                    }
                } else if (target.channelType.isNotBlank() && target.channelType != ForwardingChannels.SMS_DIRECT) {
                    val ch = target.channelType
                    val matchingInstances = allInstances.filter {
                        it.enabled && it.hasDispatchConfiguration() && it.channelType == ch
                    }
                    if (matchingInstances.isNotEmpty()) {
                        matchingInstances.forEach { add("instance:${it.id}") }
                    } else if (ch !in managedLegacyTypes) {
                        if (ch == ForwardingChannels.CHANNEL_GROUP && multiCfg.channelGroupEnabled) {
                            multiCfg.channelGroupMembers()
                                .filter { it in ForwardingChannels.networkChannels && it !in managedLegacyTypes }
                                .forEach { add("legacy:$it") }
                        } else if (ch == ForwardingChannels.PUSHPLUS &&
                            (multiCfg.pushPlusEnabled || pushPlusCfg?.enabled == true)
                        ) {
                            add("legacy:$ch")
                        } else if (ch in ForwardingChannels.networkChannels && multiCfg.isChannelEnabled(ch)) {
                            add("legacy:$ch")
                        }
                    }
                }
            }
        }
    }

    private fun resolveActiveNetworkTargetKeys(appContext: Context): Set<String> {
        val multiCfg = MultiForwardConfig(appContext)
        val enabledInstances = runCatching {
            ChannelRepository.getInstance(appContext).getEnabledInstances()
        }.getOrDefault(emptyList())
            .filter {
                it.channelType != ForwardingChannels.SMS_DIRECT &&
                    it.channelType != ForwardingChannels.CHANNEL_GROUP &&
                    !it.id.startsWith("catalog:")
            }
        val managedTypes = multiCfg.managedLegacyChannelTypes()
        val instanceTypes = enabledInstances.mapTo(mutableSetOf()) { it.channelType } + managedTypes
        val pushPlusEnabled = runCatching { PushPlusConfig(appContext).enabled }.getOrDefault(false)
        val legacyRaw = multiCfg.enabledChannelIds() +
            if (pushPlusEnabled) setOf(ForwardingChannels.PUSHPLUS) else emptySet()
        val expandedLegacy = buildSet {
            legacyRaw.forEach { ch ->
                if (ch == ForwardingChannels.CHANNEL_GROUP) {
                    multiCfg.channelGroupMembers().forEach { add(it) }
                } else {
                    add(ch)
                }
            }
        }.filterNot {
            it in instanceTypes ||
                it == ForwardingChannels.SMS_DIRECT ||
                it == ForwardingChannels.CHANNEL_GROUP
        }
        return buildSet {
            enabledInstances.forEach { add("instance:${it.id}") }
            expandedLegacy.forEach { add("legacy:$it") }
        }
    }

    /**
     * Returns `true` if this incoming SMS was absorbed into the anti-bombing digest buffer (caller should skip
     * individual external dispatch and record skipped + proof); returns `false` for normal 0ms immediate dispatch!
     */
    fun interceptIfFlooding(
        context: Context,
        enabled: Boolean,
        thresholdIn30s: Int = 8,
        sender: String,
        body: String,
        receivedAt: Long,
        nowMs: Long = System.currentTimeMillis(),
        targetKeys: Set<String>? = null,
    ): Boolean {
        if (!enabled) return false
        if (ForwardingPauseController.isPaused(context, nowMs)) return false
        val appContext = context.applicationContext
        val resolvedTargets = targetKeys ?: resolvePermittedNetworkTargetKeys(appContext, null)
        if (resolvedTargets.isEmpty()) return false
        val prefs = runCatching { appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }.getOrNull()
        var hadStalePendingToFlush = false
        val buffered = synchronized(lock) {
            ensureLoadedLocked(prefs)
            if (pendingDigest.isNotEmpty() && pendingDigest.all {
                    it.receivedAt <= 0L || nowMs - it.receivedAt > STALE_DIGEST_MAX_AGE_MS
                }
            ) {
                // Drop ancient (>24h) unsendable remnants; schedule immediate flush for recent (>5m) stale items
                // without hijacking this fresh SMS into a 15s delay.
                pendingDigest.removeAll { it.receivedAt <= 0L || nowMs - it.receivedAt > EXPIRED_DIGEST_MAX_AGE_MS }
                if (pendingDigest.isEmpty()) overflowCount = 0
                persistLocked(prefs)
                hadStalePendingToFlush = pendingDigest.isNotEmpty()
            }
            recordArrivalAndBufferLocked(
                prefs = prefs,
                thresholdIn30s = thresholdIn30s,
                sender = sender,
                body = body,
                receivedAt = receivedAt,
                nowMs = nowMs,
                targetKeys = resolvedTargets,
            )
        }
        if (buffered) {
            scheduleFlushWork(appContext, ExistingWorkPolicy.KEEP)
        } else if (hadStalePendingToFlush) {
            scheduleImmediateFlushWork(appContext)
        }
        return buffered
    }

    internal fun recordArrivalAndBufferIfFlooding(
        prefs: SharedPreferences?,
        enabled: Boolean,
        thresholdIn30s: Int = 8,
        sender: String,
        body: String,
        receivedAt: Long,
        nowMs: Long = System.currentTimeMillis(),
        targetKeys: Set<String> = setOf(TARGET_ALL),
    ): Boolean {
        if (!enabled || targetKeys.isEmpty()) return false
        return synchronized(lock) {
            ensureLoadedLocked(prefs)
            recordArrivalAndBufferLocked(
                prefs = prefs,
                thresholdIn30s = thresholdIn30s,
                sender = sender,
                body = body,
                receivedAt = receivedAt,
                nowMs = nowMs,
                targetKeys = targetKeys,
            )
        }
    }

    private fun recordArrivalAndBufferLocked(
        prefs: SharedPreferences?,
        thresholdIn30s: Int,
        sender: String,
        body: String,
        receivedAt: Long,
        nowMs: Long,
        targetKeys: Set<String>,
    ): Boolean {
        val safeThreshold = thresholdIn30s.coerceIn(5, 50)
        while (recentTimestamps.isNotEmpty() && nowMs - recentTimestamps.peekFirst()!! > WINDOW_MS) {
            recentTimestamps.removeFirst()
        }
        recentTimestamps.addLast(nowMs)
        val hasFreshPending = pendingDigest.any {
            it.receivedAt > 0L && nowMs - it.receivedAt <= STALE_DIGEST_MAX_AGE_MS
        }
        return if (recentTimestamps.size <= safeThreshold && !hasFreshPending) {
            false
        } else {
            if (pendingDigest.size < MAX_BUFFERED_ITEMS) {
                pendingDigest.add(
                    BufferedSmsItem(
                        sender = sender,
                        body = body,
                        receivedAt = receivedAt,
                        code = VerificationCodeExtractor.extractCode(body),
                        targetKeys = targetKeys.ifEmpty { setOf(TARGET_ALL) },
                    )
                )
            } else {
                overflowCount += 1
            }
            persistLocked(prefs)
            true
        }
    }

    internal fun scheduleFlushWork(appContext: Context, policy: ExistingWorkPolicy) {
        runCatching {
            val req = OneTimeWorkRequestBuilder<BurstDigestFlushWorker>()
                .setInitialDelay(FLUSH_DELAY_SECONDS, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(appContext).enqueueUniqueWork(WORK_FLUSH, policy, req)
        }
    }

    fun scheduleImmediateFlushWork(appContext: Context) {
        runCatching {
            val req = OneTimeWorkRequestBuilder<BurstDigestFlushWorker>().build()
            WorkManager.getInstance(appContext.applicationContext)
                .enqueueUniqueWork(WORK_FLUSH, ExistingWorkPolicy.REPLACE, req)
        }
    }

    internal fun formatDigestSummary(
        items: List<BufferedSmsItem>,
        extraOverflow: Int = 0,
        enablePrivacyMask: Boolean = false,
        maskVerificationCode: Boolean = false,
    ): String? {
        if (items.isEmpty()) return null
        val totalCount = items.size + extraOverflow.coerceAtLeast(0)
        val fmt = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
        return buildString {
            appendLine("🌊 【防短信轰炸 · 聚合摘要（共 $totalCount 条）】")
            appendLine("检测到短时高频短信涌入，已自动折叠推送以保护机器人通道免受限流封禁（本机收件箱已完整保留全部原文）：")
            items.take(12).forEachIndexed { idx, item ->
                val displaySender = if (enablePrivacyMask) {
                    PrivacyDataMasker.mask(content = item.sender, maskVerificationCode = false)
                } else {
                    item.sender
                }
                val maskedBody = when {
                    enablePrivacyMask -> PrivacyDataMasker.mask(
                        content = item.body,
                        maskVerificationCode = maskVerificationCode,
                        verificationCode = item.code,
                    )
                    maskVerificationCode && !item.code.isNullOrBlank() -> item.body.replace(item.code, "****")
                    else -> item.body
                }
                val snippet = maskedBody.replace('\n', ' ').take(36)
                val codeTag = when {
                    item.code.isNullOrBlank() -> ""
                    maskVerificationCode -> " [码:****]"
                    else -> " [码:${item.code}]"
                }
                appendLine("${idx + 1}. [${fmt.format(Date(item.receivedAt))}] $displaySender$codeTag：$snippet")
            }
            if (totalCount > 12) {
                appendLine("…其余 ${totalCount - 12} 条请在手机收件箱查看")
            }
        }.trim()
    }

    internal fun drainDigestSummary(
        prefs: SharedPreferences? = null,
        maskVerificationCode: Boolean = false,
        enablePrivacyMask: Boolean = false,
    ): String? {
        val (snapshot, extraOverflow) = synchronized(lock) {
            ensureLoadedLocked(prefs)
            if (pendingDigest.isEmpty()) return null
            val copy = ArrayList(pendingDigest)
            val ovf = overflowCount
            pendingDigest.clear()
            overflowCount = 0
            persistLocked(prefs)
            copy to ovf
        }
        return formatDigestSummary(
            items = snapshot,
            extraOverflow = extraOverflow,
            enablePrivacyMask = enablePrivacyMask,
            maskVerificationCode = maskVerificationCode,
        )
    }

    fun flushNow(context: Context) {
        val appContext = context.applicationContext
        if (ForwardingPauseController.isPaused(appContext)) return
        val multiCfg = MultiForwardConfig(appContext)
        val enablePrivacy = multiCfg.enablePrivacyMask
        val maskOtp = enablePrivacy && multiCfg.maskVerificationCode
        val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        // Peek snapshot WITHOUT deleting persisted SharedPreferences yet.
        val (snapshot, extraOverflow) = synchronized(lock) {
            ensureLoadedLocked(prefs)
            if (pendingDigest.isEmpty()) return
            ArrayList(pendingDigest) to overflowCount
        }

        val defaultNetworkTargets = resolveActiveNetworkTargetKeys(appContext)
        val allInstancesById = runCatching {
            ChannelRepository.getInstance(appContext).getInstances()
        }.getOrElse { multiCfg.channelInstances() }
            .filterNot { it.id.startsWith("catalog:") }
            .associateBy { it.id }

        val targetToItems = LinkedHashMap<String, MutableList<BufferedSmsItem>>()
        for (item in snapshot) {
            val expandedKeys = buildSet {
                item.targetKeys.forEach { key ->
                    if (key == TARGET_ALL) {
                        addAll(defaultNetworkTargets)
                    } else {
                        add(key)
                    }
                }
            }
            for (key in expandedKeys) {
                targetToItems.getOrPut(key) { ArrayList() }.add(item)
            }
        }

        val now = System.currentTimeMillis()
        val firstAt = snapshot.first().receivedAt
        val lastAt = snapshot.last().receivedAt
        val digestId = "burst-digest-$firstAt-$lastAt-${snapshot.size}-$extraOverflow"
        val pushPlusCfg = runCatching { PushPlusConfig(appContext) }.getOrNull()

        for ((targetKey, itemsForTarget) in targetToItems) {
            val overflowForTarget = if (itemsForTarget.size == snapshot.size) extraOverflow else 0
            val summary = formatDigestSummary(
                items = itemsForTarget,
                extraOverflow = overflowForTarget,
                enablePrivacyMask = enablePrivacy,
                maskVerificationCode = maskOtp,
            ) ?: continue

            if (targetKey.startsWith("instance:")) {
                val instanceId = targetKey.removePrefix("instance:")
                val inst = allInstancesById[instanceId] ?: continue
                if (!inst.enabled || inst.channelType == ForwardingChannels.SMS_DIRECT) continue
                MultiChannelForwardWorker.enqueueSingle(
                    context = appContext,
                    sender = "防轰炸聚合守护",
                    body = summary,
                    receivedAt = now,
                    subscriptionId = -1,
                    uniqueId = "$digestId-${inst.id}",
                    targetChannel = inst.channelType,
                    allowedChannels = setOf(inst.id),
                    isTest = false,
                    targetInstanceId = inst.id,
                    bodyAlreadyRendered = true,
                )
            } else if (targetKey.startsWith("legacy:")) {
                val ch = targetKey.removePrefix("legacy:")
                if (ch == ForwardingChannels.SMS_DIRECT || ch == ForwardingChannels.CHANNEL_GROUP) continue
                if (ch == ForwardingChannels.PUSHPLUS &&
                    !multiCfg.pushPlusEnabled &&
                    pushPlusCfg?.enabled == true &&
                    ForwardingChannels.PUSHPLUS !in multiCfg.managedLegacyChannelTypes()
                ) {
                    PushPlusWorker.enqueue(
                        context = appContext,
                        sender = "防轰炸聚合守护",
                        body = summary,
                        receivedAt = now,
                        subscriptionId = -1,
                        uniqueId = "$digestId-pushplus",
                    )
                } else {
                    MultiChannelForwardWorker.enqueueSingle(
                        context = appContext,
                        sender = "防轰炸聚合守护",
                        body = summary,
                        receivedAt = now,
                        subscriptionId = -1,
                        uniqueId = "$digestId-$ch",
                        targetChannel = ch,
                        allowedChannels = setOf(ch),
                        isTest = false,
                        bodyAlreadyRendered = true,
                    )
                }
            }
        }

        // Only remove the flushed snapshot from memory and SharedPreferences AFTER enqueue succeeds!
        synchronized(lock) {
            var remainingToRemove = snapshot.size
            val iterator = pendingDigest.iterator()
            while (iterator.hasNext() && remainingToRemove > 0) {
                iterator.next()
                iterator.remove()
                remainingToRemove--
            }
            overflowCount = (overflowCount - extraOverflow).coerceAtLeast(0)
            persistLocked(prefs)
        }
    }
}

class BurstDigestFlushWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        BurstFloodProtector.flushNow(applicationContext)
        if (BurstFloodProtector.hasPendingItems(applicationContext)) {
            BurstFloodProtector.scheduleFlushWork(applicationContext, ExistingWorkPolicy.REPLACE)
        }
        return Result.success()
    }
}
