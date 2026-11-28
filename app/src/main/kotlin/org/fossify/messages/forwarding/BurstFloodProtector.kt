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
    private const val WORK_FLUSH = "burst-flood-digest-flush"
    private const val MAX_BUFFERED_ITEMS = 100
    private const val PREFS_NAME = "burst_flood_digest"
    private const val KEY_ITEMS = "pending_items"
    private const val KEY_OVERFLOW = "overflow_count"

    data class BufferedSmsItem(
        val sender: String,
        val body: String,
        val receivedAt: Long,
        val code: String?,
    ) {
        fun toJson(): JSONObject = JSONObject()
            .put("sender", sender)
            .put("body", body)
            .put("receivedAt", receivedAt)
            .put("code", code.orEmpty())

        companion object {
            fun fromJson(obj: JSONObject): BufferedSmsItem = BufferedSmsItem(
                sender = obj.optString("sender"),
                body = obj.optString("body"),
                receivedAt = obj.optLong("receivedAt", 0L),
                code = obj.optString("code").takeIf(String::isNotBlank),
            )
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

    internal fun hasPendingItems(context: Context): Boolean {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return synchronized(lock) {
            ensureLoadedLocked(prefs)
            pendingDigest.isNotEmpty()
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
    ): Boolean {
        if (!enabled) return false
        if (ForwardingPauseController.isPaused(context, nowMs)) return false
        val appContext = context.applicationContext
        val prefs = runCatching { appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }.getOrNull()
        val buffered = recordArrivalAndBufferIfFlooding(
            prefs = prefs,
            enabled = true,
            thresholdIn30s = thresholdIn30s,
            sender = sender,
            body = body,
            receivedAt = receivedAt,
            nowMs = nowMs,
        )
        if (buffered) {
            scheduleFlushWork(appContext, ExistingWorkPolicy.KEEP)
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
    ): Boolean {
        if (!enabled) return false
        val safeThreshold = thresholdIn30s.coerceIn(5, 50)
        return synchronized(lock) {
            ensureLoadedLocked(prefs)
            while (recentTimestamps.isNotEmpty() && nowMs - recentTimestamps.peekFirst()!! > WINDOW_MS) {
                recentTimestamps.removeFirst()
            }
            recentTimestamps.addLast(nowMs)
            if (recentTimestamps.size <= safeThreshold && pendingDigest.isEmpty()) {
                false
            } else {
                if (pendingDigest.size < MAX_BUFFERED_ITEMS) {
                    pendingDigest.add(
                        BufferedSmsItem(
                            sender = sender,
                            body = body,
                            receivedAt = receivedAt,
                            code = VerificationCodeExtractor.extractCode(body),
                        )
                    )
                } else {
                    overflowCount += 1
                }
                persistLocked(prefs)
                true
            }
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

    internal fun drainDigestSummary(
        prefs: SharedPreferences? = null,
        maskVerificationCode: Boolean = false,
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
        val totalCount = snapshot.size + extraOverflow
        val fmt = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
        return buildString {
            appendLine("🌊 【防短信轰炸 · 聚合摘要（共 $totalCount 条）】")
            appendLine("检测到短时高频短信涌入，已自动折叠推送以保护机器人通道免受限流封禁（本机收件箱已完整保留全部原文）：")
            snapshot.take(12).forEachIndexed { idx, item ->
                val rawBody = if (maskVerificationCode && !item.code.isNullOrBlank()) {
                    item.body.replace(item.code, "****")
                } else {
                    item.body
                }
                val snippet = rawBody.replace('\n', ' ').take(36)
                val codeTag = when {
                    item.code.isNullOrBlank() -> ""
                    maskVerificationCode -> " [码:****]"
                    else -> " [码:${item.code}]"
                }
                appendLine("${idx + 1}. [${fmt.format(Date(item.receivedAt))}] ${item.sender}$codeTag：$snippet")
            }
            if (totalCount > 12) {
                appendLine("…其余 ${totalCount - 12} 条请在手机收件箱查看")
            }
        }.trim()
    }

    fun flushNow(context: Context) {
        val appContext = context.applicationContext
        if (ForwardingPauseController.isPaused(appContext)) return
        val multiCfg = MultiForwardConfig(appContext)
        val maskOtp = multiCfg.enablePrivacyMask && multiCfg.maskVerificationCode
        val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val summary = drainDigestSummary(prefs = prefs, maskVerificationCode = maskOtp) ?: return
        val enabledInstances = ChannelRepository.getInstance(appContext).getEnabledInstances()
            .filter {
                it.channelType != ForwardingChannels.SMS_DIRECT &&
                    it.channelType != ForwardingChannels.CHANNEL_GROUP &&
                    !it.id.startsWith("catalog:")
            }
        val instanceTypes = enabledInstances.mapTo(mutableSetOf()) { it.channelType }
        val legacyRaw = multiCfg.enabledChannelIds()
        val expandedLegacy = buildSet {
            legacyRaw.forEach { ch ->
                if (ch == ForwardingChannels.CHANNEL_GROUP) {
                    multiCfg.channelGroupMembers().forEach { add(it) }
                } else {
                    add(ch)
                }
            }
        }.filterNot { it in instanceTypes || it == ForwardingChannels.SMS_DIRECT || it == ForwardingChannels.CHANNEL_GROUP }

        val now = System.currentTimeMillis()
        val digestId = "burst-digest-${UUID.randomUUID()}"
        enabledInstances.forEach { inst ->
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
        }
        expandedLegacy.forEach { ch ->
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
