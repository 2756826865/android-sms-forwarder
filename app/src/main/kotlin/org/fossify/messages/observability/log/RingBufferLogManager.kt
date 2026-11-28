package org.fossify.messages.observability.log

import java.util.UUID

enum class LogLevel {
    DEBUG,
    INFO,
    WARN,
    ERROR,
    CRITICAL
}

data class LogEntry(
    val logId: String,
    val level: LogLevel,
    val tag: String,
    val message: String,
    val timestamp: Long = System.currentTimeMillis(),
    val threadName: String = Thread.currentThread().name,
    val throwableDetails: String? = null
)

/**
 * 内存环形日志缓冲区 (Ring Buffer)
 *
 * 核心特性：
 * 1. 固定容量 (默认 1000 条)，先进先出自动淘汰；
 * 2. 纯内存并发安全无锁队列，零磁盘 I/O 损耗与电量消耗；
 * 3. 敏感数据入库前自动脱敏。
 */
object RingBufferLogManager {

    private const val MAX_ENTRIES = 1000
    private val bufferLock = Any()
    private val buffer = ArrayDeque<LogEntry>(MAX_ENTRIES)

    private val TELEGRAM_BOT_REGEX = Regex("""bot\d{5,15}:[A-Za-z0-9_-]{20,}""")
    private val BARK_URL_SECRET_REGEX = Regex("""(https?://api\.day\.app/)(?!push(?:/|$|\?|\s|"|'))[^/\s"'?]+""")
    private val DISCORD_WEBHOOK_REGEX = Regex("""(/api/webhooks/\d+/)[^\s"'?]+""")
    private val FEISHU_WEBHOOK_REGEX = Regex("""(/open-apis/bot/v2/hook/)[^\s"'?]+""")
    private val WECOM_WEBHOOK_REGEX = Regex("""(/cgi-bin/webhook/send\?key=)[^&\s"']+""")
    private val AUTH_BEARER_REGEX = Regex("""(?i)(Authorization:\s*Bearer\s+)[^\s"',;]+""")
    private val JSON_SECRET_REGEX = Regex("""(?i)"((?:token|secret|password|appSecret|botToken|deviceKey|accessToken|access_token|clientSecret|qmsgKey|sendKey))"(\s*:\s*)"[^"]*"""")
    private val QUERY_SECRET_REGEX = Regex("""(?i)\b(token|secret|password|access_token|key|sign)=([^&\s"']+)""")

    private val MAINLAND_PHONE_REGEX = Regex("""(?<!\d)((?:\+?86[-\s]?)?1[3-9]\d)(\d{4})(\d{4})(?!\d)""")
    private val HK_MO_PHONE_REGEX = Regex("""(?<![+\d])(\+?(?:852|853)[-\s]?\d{2})[-\s]?\d{4}[-\s]?(\d{2})(?!\d)""")
    private val TW_PHONE_REGEX = Regex("""(?<![+\d])(\+?886[-\s]?0?\d{2})[-\s]?\d{3,4}[-\s]?(\d{3})(?!\d)""")
    private val INTL_E164_PHONE_REGEX = Regex("""(?<![A-Za-z0-9_+])\+([1-9]\d{6,14})(?!\d)""")
    private val INTL_SPACED_PHONE_REGEX = Regex("""(?<![A-Za-z0-9_+])\+([1-9]\d{0,2}(?:[-\s]\d{2,5}){2,4})(?!\d)""")

    private val OTP_PREFIX_REGEX = Regex(
        """(?i)(验证码|驗證碼|認證碼|校验码|校驗碼|动态码|動態碼|动态密码|動態密碼|确认码|確認碼|認証コード|確認コード|인증번호|확인코드|otp|passcode|verification\s+code)(?:[:：\s]|为|為|是|\bis\b)*[【\[\(「]?(\d{3}-\d{3}|\d{4,8})[】\]\)」]?(?!\d)"""
    )
    private val OTP_SUFFIX_REGEX = Regex(
        """(?i)(?<!\d)[【\[\(「]?(\d{3}-\d{3}|\d{4,8})[】\]\)」]?(\s*(?:is\s+your\s+(?:[\w-]+\s+){0,2}(?:code|otp|passcode)|(?:为|為|是)您的[^\r\n，。,.;；]{0,16}?(?:验证码|驗證碼|認證碼|校验码|校驗碼|动态码|動態碼|确认码|確認碼)))"""
    )

    fun d(tag: String, message: String) = log(LogLevel.DEBUG, tag, message)
    fun i(tag: String, message: String) = log(LogLevel.INFO, tag, message)
    fun w(tag: String, message: String, throwable: Throwable? = null) = log(LogLevel.WARN, tag, message, throwable)
    fun e(tag: String, message: String, throwable: Throwable? = null) = log(LogLevel.ERROR, tag, message, throwable)
    fun critical(tag: String, message: String, throwable: Throwable? = null) = log(LogLevel.CRITICAL, tag, message, throwable)

    private fun log(level: LogLevel, tag: String, message: String, throwable: Throwable? = null) {
        val entry = LogEntry(
            logId = "log-" + UUID.randomUUID().toString().take(8),
            level = level,
            tag = tag,
            message = maskSensitiveContent(message),
            timestamp = System.currentTimeMillis(),
            threadName = Thread.currentThread().name,
            throwableDetails = throwable?.let { "${it.javaClass.simpleName}: ${maskSensitiveContent(it.message.orEmpty())}" }
        )

        synchronized(bufferLock) {
            while (buffer.size >= MAX_ENTRIES) {
                buffer.removeFirst()
            }
            buffer.addLast(entry)
        }
    }

    fun getRecentLogs(limit: Int = 100): List<LogEntry> {
        val snapshot = synchronized(bufferLock) { buffer.toList() }
        return snapshot.takeLast(limit).reversed()
    }

    fun getAllLogsChronological(limit: Int = MAX_ENTRIES): List<LogEntry> {
        val snapshot = synchronized(bufferLock) { buffer.toList() }
        return snapshot.takeLast(limit)
    }

    fun getLogsByLevel(minLevel: LogLevel, limit: Int = 100): List<LogEntry> {
        val snapshot = synchronized(bufferLock) { buffer.toList() }
        return snapshot.filter { it.level.ordinal >= minLevel.ordinal }.takeLast(limit).reversed()
    }

    fun clear() {
        synchronized(bufferLock) {
            buffer.clear()
        }
    }

    fun size(): Int = synchronized(bufferLock) { buffer.size }

    fun maskSensitiveContent(content: String): String {
        if (content.isEmpty()) return content
        var masked = content
            .replace(TELEGRAM_BOT_REGEX, "bot[REDACTED]")
            .replace(BARK_URL_SECRET_REGEX) { "${it.groupValues[1]}[REDACTED]" }
            .replace(DISCORD_WEBHOOK_REGEX) { "${it.groupValues[1]}[REDACTED]" }
            .replace(FEISHU_WEBHOOK_REGEX) { "${it.groupValues[1]}[REDACTED]" }
            .replace(WECOM_WEBHOOK_REGEX) { "${it.groupValues[1]}[REDACTED]" }
            .replace(AUTH_BEARER_REGEX) { "${it.groupValues[1]}[REDACTED]" }
            .replace(JSON_SECRET_REGEX) { "\"${it.groupValues[1]}\"${it.groupValues[2]}\"[REDACTED]\"" }
            .replace(QUERY_SECRET_REGEX) { "${it.groupValues[1]}=[REDACTED]" }

        // 手机号码脱敏（大陆 +86/11位、港澳台 +852/+853/+886 及国际 E.164 号码；不误伤日期与 5-6 位错误码）
        masked = masked
            .replace(MAINLAND_PHONE_REGEX) { "${it.groupValues[1]}****${it.groupValues[3]}" }
            .replace(HK_MO_PHONE_REGEX) { "${it.groupValues[1]}****${it.groupValues[2]}" }
            .replace(TW_PHONE_REGEX) { "${it.groupValues[1]}****${it.groupValues[2]}" }
            .replace(INTL_E164_PHONE_REGEX) { match ->
                val digits = match.groupValues[1]
                "+${digits.take(3)}****${digits.takeLast(2)}"
            }
            .replace(INTL_SPACED_PHONE_REGEX) { match ->
                val digitsOnly = match.groupValues[1].filter(Char::isDigit)
                if (digitsOnly.length in 7..15) {
                    "+${digitsOnly.take(3)}****${digitsOnly.takeLast(2)}"
                } else {
                    match.value
                }
            }

        // 自然语言与多语种验证码脱敏（保留 errcode/status/port 等接口错误码以便排障）
        masked = masked
            .replace(OTP_PREFIX_REGEX) { "${it.groupValues[1]}: ******" }
            .replace(OTP_SUFFIX_REGEX) { "******${it.groupValues[2]}" }
        return masked
    }
}
