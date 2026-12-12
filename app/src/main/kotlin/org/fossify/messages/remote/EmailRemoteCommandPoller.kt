package org.fossify.messages.remote

import android.content.Context
import android.util.Log
import java.io.BufferedInputStream
import java.io.BufferedWriter
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStreamWriter
import java.net.Socket
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import org.fossify.messages.BuildConfig
import org.fossify.messages.forwarding.MultiForwardConfig
import org.fossify.messages.remote.repository.RemoteSourceConnectionState
import org.fossify.messages.remote.repository.RemoteSourceRepository
import org.fossify.messages.remote.repository.RemoteSourceType

class EmailRemoteCommandPoller(
    private val context: Context,
    private val sourceInstanceId: String? = null,
    private val isCurrent: () -> Boolean = { true },
    isOffline: () -> Boolean = { false },
) {
    private val networkWakeup = ReconnectWakeup(isOffline)
    private val running = AtomicBoolean(false)
    private var loopThread: Thread? = null
    private val activeSocket = java.util.concurrent.atomic.AtomicReference<Socket?>()

    private data class ImapLiteral(
        val descriptor: String,
        val bytes: ByteArray,
    )

    private data class ImapCommandResponse(
        val protocolLines: List<String>,
        val literals: List<ImapLiteral>,
    ) {
        val lastLine: String? get() = protocolLines.lastOrNull()
    }

    fun start(intervalMs: Long = 60_000L, onStatus: (String) -> Unit = {}) {
        if (!running.compareAndSet(false, true)) return
        loopThread = Thread {
            onStatus("已启动邮箱 IMAP 轮询监听…")
            var consecutiveErrors = 0
            while (running.get() && isCurrent()) {
                try {
                    val processed = pollOnce(onStatus)
                    consecutiveErrors = 0
                    if (processed > 0) {
                        onStatus("已处理 $processed 条邮件指令")
                    }
                } catch (e: Throwable) {
                    consecutiveErrors++
                    val errMsg = "IMAP 轮询异常：${e.message ?: e.javaClass.simpleName}"
                    Log.e(TAG, "Email loop error", e)
                    onStatus(errMsg)
                }

                val sleepTime = if (consecutiveErrors > 0) {
                    val backoff = (intervalMs * (1L shl (consecutiveErrors.coerceAtMost(5) - 1))).coerceIn(intervalMs, 300_000L)
                    onStatus("连接异常，将在 ${backoff / 1000} 秒后重试 (第 $consecutiveErrors 次退避)")
                    backoff
                } else {
                    intervalMs
                }

                try {
                    networkWakeup.await(sleepTime)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }.apply {
            name = "email-remote-poller-${sourceInstanceId ?: "def"}"
            isDaemon = true
            start()
        }
    }

    fun onNetworkChanged() {
        if (!running.get()) return
        runCatching { activeSocket.getAndSet(null)?.close() }
        networkWakeup.signal()
    }

    fun stop() {
        running.set(false)
        networkWakeup.signal()
        loopThread?.interrupt()
        loopThread = null
        try {
            activeSocket.getAndSet(null)?.close()
        } catch (e: Throwable) {
            Log.w(TAG, "Error closing active socket on stop", e)
        }
    }

    fun pollOnce(onStatus: (String) -> Unit = {}): Int {
        val repo = RemoteSourceRepository.getInstance(context)
        val instance = sourceInstanceId?.let { repo.getSourceById(it) }
        if (instance == null || !instance.enabled) return 0

        val host = instance.optString("host")
        val port = instance.optInt("port", 0)
        val user = instance.optString("user")
        val pass = instance.optString("pass")
        if (host.isBlank() || user.isBlank() || pass.isBlank()) {
            if (isCurrent())
                repo.updateConnectionState(instance.id, RemoteSourceConnectionState.CONFIG_REQUIRED)
            return 0
        }

        var processedCount = 0
        val config = MultiForwardConfig(context)
        var socket: Socket? = null
        try {
            val security = instance.optString("security")
            val isSsl = if (security.isNotBlank()) {
                when (security.trim().lowercase()) {
                    "0", "ssl", "true" -> true
                    "1", "starttls", "false", "plain" -> false
                    else -> instance.optBoolean("ssl", true)
                }
            } else {
                instance.optBoolean("ssl", true)
            }
            val effectivePort = if (port > 0) port else if (isSsl) 993 else 143
            socket = createSocket(host, effectivePort, isSsl)
            activeSocket.set(socket)
            socket.use { s ->
                s.soTimeout = 15_000
                val rawIn = BufferedInputStream(s.inputStream, 8192)
                val writer = BufferedWriter(OutputStreamWriter(s.outputStream, StandardCharsets.UTF_8))

                // STARTTLS 分支已在 createSocket 中读取过明文 banner；TLS 握手后不会再发第二次。
                if (isSsl) {
                    readLineBytes(rawIn)
                }

                var tagId = 1
                fun send(cmd: String): ImapCommandResponse {
                    val tag = "A%04d".format(tagId++)
                    writer.write("$tag $cmd\r\n")
                    writer.flush()
                    return readTaggedImapResponse(rawIn, tag)
                }

                val loginResp = send("LOGIN ${quoteImap(user)} ${quoteImap(pass)}")
                if (!isTaggedOk(loginResp)) {
                    val err = "IMAP 登录失败：${loginResp.lastLine}"
                    config.appendEmailRemoteLog(err)
                    onStatus(err)
                    if (isCurrent())
                        repo.updateConnectionState(instance.id, RemoteSourceConnectionState.ERROR, errorMessage = err)
                    return 0
                }

                val idResp = send(
                    "ID (\"name\" \"SMS Forwarder\" \"version\" \"${BuildConfig.VERSION_NAME}\" " +
                        "\"vendor\" \"Fossify\" \"support-email\" \"noreply@localhost\")"
                )
                if (host.endsWith(".163.com", ignoreCase = true) ||
                    host.endsWith(".126.com", ignoreCase = true) ||
                    host.endsWith(".yeah.net", ignoreCase = true)
                ) {
                    val idAccepted = isTaggedOk(idResp)
                    if (!idAccepted) {
                        val err = "网易 IMAP ID 身份声明失败：${idResp.lastLine}"
                        config.appendEmailRemoteLog(err)
                        onStatus(err)
                    }
                }

                val selectResp = send("SELECT INBOX")
                check(isTaggedOk(selectResp)) { "IMAP SELECT INBOX 失败：${selectResp.lastLine}" }
                if (isCurrent())
                    repo.updateConnectionState(instance.id, RemoteSourceConnectionState.READY)
                onStatus("IMAP 连接就绪，正在检查收件箱…")
                val uidValidity = selectResp.protocolLines.asSequence()
                    .mapNotNull { UID_VALIDITY_REGEX.find(it)?.groupValues?.getOrNull(1) }
                    .firstOrNull()
                    .orEmpty()
                val searchResp = send("UID SEARCH UNSEEN")
                check(isTaggedOk(searchResp)) { "IMAP UID SEARCH 失败：${searchResp.lastLine}" }
                val unseenLine = searchResp.protocolLines.firstOrNull { it.startsWith("* SEARCH", ignoreCase = true) }.orEmpty()
                val messageUids = unseenLine.replaceFirst(Regex("^\\*\\s+SEARCH", RegexOption.IGNORE_CASE), "")
                    .trim().split("\\s+".toRegex()).filter(String::isNotBlank)

                val authorizedSenders = instance.authorizedUsers

                for (uid in messageUids) {
                    val checkedKey = "$host|$user|$uidValidity|$uid"
                    if (wasNonCommandChecked(checkedKey)) continue

                    val fetchResp = send(
                        "UID FETCH $uid (INTERNALDATE BODY.PEEK[HEADER.FIELDS " +
                            "(FROM SUBJECT MESSAGE-ID DATE CONTENT-TYPE CONTENT-TRANSFER-ENCODING)] BODY.PEEK[TEXT])"
                    )
                    check(isTaggedOk(fetchResp)) { "IMAP UID FETCH 失败：${fetchResp.lastLine}" }

                    val (headerRawText, bodyRawBytes) = extractHeaderAndBodySections(fetchResp)
                    val unfoldedHeaders = headerRawText.replace(Regex("\\r?\\n[ \\t]+"), " ")

                    val rawFrom = extractHeader(unfoldedHeaders, "From")
                    val decodedFrom = decodeMimeHeader(rawFrom)
                    val senderEmail = extractEmailAddress(decodedFrom)

                    val rawSubject = extractHeader(unfoldedHeaders, "Subject")
                    val decodedSubject = decodeMimeHeader(rawSubject)
                    val messageId = extractHeader(unfoldedHeaders, "Message-ID").ifBlank { "email-$uidValidity-$uid" }
                    val contentType = extractHeader(unfoldedHeaders, "Content-Type")
                    val transferEncoding = extractHeader(unfoldedHeaders, "Content-Transfer-Encoding").lowercase()
                    val protocolJoined = fetchResp.protocolLines.joinToString("\n")
                    val emailReceivedAt = parseEmailReceivedAt(protocolJoined, extractHeader(unfoldedHeaders, "Date"))

                    if (instance.whitelistEnabled) {
                        val isAuthorized = authorizedSenders.any { auth ->
                            val cleanAuth = auth.trim().lowercase()
                            senderEmail.isNotBlank() && senderEmail == cleanAuth
                        }
                        if (!isAuthorized) {
                            config.appendEmailRemoteLog("忽略未授权发件人 [$senderEmail]")
                            rememberNonCommandChecked(checkedKey)
                            continue
                        }
                    }

                    val customPrefix = instance.customCommandPrefix
                    val subjectCmd = RemoteSmsCommand.parse(decodedSubject, customPrefix)
                    val subjectQuery = if (subjectCmd == null) RemoteQueryExecutor.parseQuery(decodedSubject, customPrefix) else null
                    val bodyCandidate = if (subjectCmd == null && subjectQuery == null) {
                        extractBodyCommandLine(bodyRawBytes, contentType, transferEncoding, customPrefix)
                    } else {
                        null
                    }
                    val matchedRawContent = when {
                        subjectCmd != null || subjectQuery != null -> decodedSubject
                        bodyCandidate != null -> bodyCandidate
                        else -> null
                    }
                    if (matchedRawContent != null) {
                        when (handleEmailCommand(matchedRawContent, senderEmail, messageId, instance.id, emailReceivedAt)) {
                            is RemoteProcessResult.Success -> {
                                send("UID STORE $uid +FLAGS (\\Seen)")
                                processedCount++
                            }
                            is RemoteProcessResult.Ignored -> {
                                // Ignored (e.g. source disabled / out of window): NEVER mark +FLAGS (\Seen)!
                                rememberNonCommandChecked(checkedKey)
                            }
                            else -> {
                                rememberNonCommandChecked(checkedKey)
                            }
                        }
                    } else {
                        rememberNonCommandChecked(checkedKey)
                    }
                }

                send("LOGOUT")
            }
        } catch (e: Throwable) {
            Log.e(TAG, "Poll error", e)
            val err = "轮询失败：${e.message ?: e.javaClass.simpleName}"
            config.appendEmailRemoteLog(err)
            onStatus(err)
            if (isCurrent())
                repo.updateConnectionState(instance.id, RemoteSourceConnectionState.ERROR, errorMessage = err)
            throw e
        } finally {
            if (socket != null) {
                activeSocket.compareAndSet(socket, null)
            }
        }
        return processedCount
    }

    /**
     * Byte-accurate RFC 3501 IMAP response reader:
     * - Respects `{N}` literal byte counts so payload lines starting with `A0005 OK` can NEVER terminate framing early;
     * - Matches tagged `OK` / `NO` / `BAD` case-insensitively on protocol lines only.
     */
    private fun readTaggedImapResponse(input: InputStream, tag: String): ImapCommandResponse {
        val protocolLines = mutableListOf<String>()
        val literals = mutableListOf<ImapLiteral>()
        val tagPattern = Regex("^${Regex.escape(tag)}\\s+(?:OK|NO|BAD)(?:\\s|$).*", RegexOption.IGNORE_CASE)

        while (true) {
            val lineBytes = readLineBytes(input) ?: break
            var seg = String(lineBytes, StandardCharsets.ISO_8859_1)
            protocolLines.add(seg)
            if (tagPattern.matches(seg)) {
                break
            }
            while (true) {
                val litMatch = LITERAL_COUNT_REGEX.find(seg) ?: break
                val byteCount = litMatch.groupValues[1].toIntOrNull() ?: break
                check(byteCount in 0..MAX_IMAP_LITERAL_BYTES) {
                    "IMAP literal size $byteCount exceeds safety limit"
                }
                val litBytes = readExactBytes(input, byteCount)
                literals.add(ImapLiteral(descriptor = seg, bytes = litBytes))
                val contBytes = readLineBytes(input) ?: break
                seg = String(contBytes, StandardCharsets.ISO_8859_1)
                protocolLines.add(seg)
            }
        }
        return ImapCommandResponse(protocolLines = protocolLines, literals = literals)
    }

    private fun readLineBytes(input: InputStream): ByteArray? {
        val out = ByteArrayOutputStream(128)
        while (true) {
            val b = input.read()
            if (b < 0) {
                return if (out.size() == 0) null else out.toByteArray()
            }
            if (b == '\n'.code) {
                val arr = out.toByteArray()
                return if (arr.isNotEmpty() && arr.last() == '\r'.code.toByte()) {
                    arr.copyOf(arr.size - 1)
                } else {
                    arr
                }
            }
            out.write(b)
            check(out.size() <= MAX_IMAP_LINE_BYTES) { "IMAP protocol line too long" }
        }
    }

    private fun readExactBytes(input: InputStream, count: Int): ByteArray {
        if (count == 0) return ByteArray(0)
        val buf = ByteArray(count)
        var offset = 0
        while (offset < count) {
            val n = input.read(buf, offset, count - offset)
            if (n < 0) throw EOFException("Unexpected EOF while reading $count-byte IMAP literal (read $offset)")
            offset += n
        }
        return buf
    }

    /**
     * Extracts `BODY[HEADER.FIELDS ...]` and `BODY[TEXT]` regardless of the order returned by the IMAP server.
     */
    private fun extractHeaderAndBodySections(resp: ImapCommandResponse): Pair<String, ByteArray> {
        var headerBytes = resp.literals
            .firstOrNull { it.descriptor.contains("BODY[HEADER", ignoreCase = true) }
            ?.bytes
        var textBytes = resp.literals
            .firstOrNull { it.descriptor.contains("BODY[TEXT]", ignoreCase = true) }
            ?.bytes

        if (headerBytes == null || textBytes == null) {
            val joinedProtocol = resp.protocolLines.joinToString("\n")
            if (headerBytes == null) {
                val inlineHdr = INLINE_QUOTED_HEADER_REGEX.find(joinedProtocol)?.groupValues?.getOrNull(1)
                if (inlineHdr != null) {
                    headerBytes = unescapeImapQuoted(inlineHdr).toByteArray(StandardCharsets.ISO_8859_1)
                }
            }
            if (textBytes == null) {
                val inlineTxt = INLINE_QUOTED_TEXT_REGEX.find(joinedProtocol)?.groupValues?.getOrNull(1)
                if (inlineTxt != null) {
                    textBytes = unescapeImapQuoted(inlineTxt).toByteArray(StandardCharsets.ISO_8859_1)
                }
            }
        }

        val headerText = if (headerBytes != null) {
            String(headerBytes, StandardCharsets.UTF_8)
        } else {
            resp.protocolLines.dropLast(1).joinToString("\n")
        }
        return headerText to (textBytes ?: ByteArray(0))
    }

    private fun unescapeImapQuoted(value: String): String =
        value.replace("\\\"", "\"").replace("\\\\", "\\")

    private fun handleEmailCommand(
        rawContent: String,
        sender: String,
        messageId: String,
        activeInstanceId: String,
        emailReceivedAt: Long,
    ): RemoteProcessResult {
        if (!isCurrent()) return RemoteProcessResult.Ignored("poller stopped")
        val config = MultiForwardConfig(context)
        val envelope = RemoteCommandEnvelope(
            sourceType = RemoteSourceType.EMAIL,
            sourceInstanceId = activeInstanceId,
            sourceMessageKey = messageId.ifBlank { "email-$sender-${System.currentTimeMillis()}" },
            senderId = sender,
            rawContent = rawContent,
            receivedAt = emailReceivedAt
        )

        val result = RemoteCommandProcessor.process(context, envelope)
        when (result) {
            is RemoteProcessResult.Success -> {
                config.appendEmailRemoteLog("收到指令并加入队列 -> ${result.target} (发件人: $sender)")
            }
            is RemoteProcessResult.Duplicate -> {
                config.appendEmailRemoteLog("抑制重复指令 (发件人: $sender)")
            }
            is RemoteProcessResult.Rejected -> {
                config.appendEmailRemoteLog("指令被拒绝：${result.detail.ifBlank { result.reason }} (发件人: $sender)")
            }
            is RemoteProcessResult.Ignored -> {}
        }
        return result
    }

    private fun extractHeader(text: String, name: String): String {
        val pattern = "(?i)^${Regex.escape(name)}:\\s*(.+)$".toRegex(RegexOption.MULTILINE)
        return pattern.find(text)?.groupValues?.getOrNull(1)?.trim().orEmpty()
    }

    private fun isTaggedOk(resp: ImapCommandResponse): Boolean =
        resp.lastLine?.matches(Regex("A\\d{4}\\s+OK(?:\\s|$).*", RegexOption.IGNORE_CASE)) == true

    private fun extractEmailAddress(raw: String): String {
        val bracketMatch = "<([^>]+)>".toRegex().find(raw)
        if (bracketMatch != null) {
            return bracketMatch.groupValues[1].trim().lowercase()
        }
        val directMatch = "([a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\\.[a-zA-Z]{2,})".toRegex().find(raw)
        if (directMatch != null) {
            return directMatch.groupValues[1].trim().lowercase()
        }
        return raw.trim().lowercase()
    }

    private fun resolveCharset(contentTypeOrName: String): Charset {
        val rawName = if (contentTypeOrName.contains("charset", ignoreCase = true)) {
            Regex("""charset\s*=\s*"?([^";\s]+)"?""", RegexOption.IGNORE_CASE)
                .find(contentTypeOrName)
                ?.groupValues
                ?.getOrNull(1)
                ?.trim()
                .orEmpty()
        } else {
            contentTypeOrName.trim().trim('"')
        }
        if (rawName.isEmpty()) return Charsets.UTF_8
        val normalized = when (rawName.lowercase()) {
            "gb2312", "gbk", "cp936", "ms936", "x-euc-cn" -> "GBK"
            "gb18030" -> "GB18030"
            "utf8", "utf-8" -> "UTF-8"
            else -> rawName
        }
        return runCatching { Charset.forName(normalized) }.getOrDefault(Charsets.UTF_8)
    }

    private fun decodeMimeHeader(raw: String): String = runCatching {
        // Collapse RFC 2047 whitespace between adjacent encoded-words before decoding
        val collapsed = raw.replace(Regex("""(\?=)\s+(=\?)"""), "$1$2")
        val pattern = """=\?([a-zA-Z0-9_-]+)\?([bBqQ])\?([^?]+)\?=""".toRegex()
        pattern.replace(collapsed) { match ->
            val charset = resolveCharset(match.groupValues[1])
            val encoding = match.groupValues[2].uppercase()
            val encodedText = match.groupValues[3]
            if (encoding == "B") {
                val bytes = android.util.Base64.decode(encodedText, android.util.Base64.DEFAULT)
                String(bytes, charset)
            } else if (encoding == "Q") {
                val bytes = decodeQuotedPrintableBytes(encodedText.replace('_', ' ').toByteArray(StandardCharsets.ISO_8859_1), softLineBreaks = false)
                String(bytes, charset)
            } else {
                match.value
            }
        }
    }.getOrDefault(raw)

    private fun createSocket(host: String, port: Int, useSsl: Boolean): Socket {
        return if (useSsl) {
            (SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(host, port).apply {
                (this as? SSLSocket)?.let { configureTls(it) }
            }
        } else {
            val plainSocket = Socket(host, port).apply { soTimeout = 15_000 }
            try {
                val rawIn = plainSocket.inputStream
                val writer = BufferedWriter(OutputStreamWriter(plainSocket.outputStream, StandardCharsets.UTF_8))
                val banner = readLineBytes(rawIn)?.let { String(it, StandardCharsets.ISO_8859_1) }
                check(banner?.startsWith("* OK", ignoreCase = true) == true) {
                    "IMAP 服务器未返回有效欢迎消息"
                }
                writer.write("A0000 STARTTLS\r\n")
                writer.flush()
                val startTlsResp = readTaggedImapResponse(rawIn, "A0000")
                val accepted = startTlsResp.lastLine?.matches(Regex("A0000\\s+OK(?:\\s|$).*", RegexOption.IGNORE_CASE)) == true
                check(accepted) { "IMAP 服务器不支持 STARTTLS，已拒绝明文登录" }

                (SSLSocketFactory.getDefault() as SSLSocketFactory)
                    .createSocket(plainSocket, host, port, true)
                    .let { it as SSLSocket }
                    .also(::configureTls)
            } catch (error: Throwable) {
                runCatching { plainSocket.close() }
                throw error
            }
        }
    }

    private fun configureTls(socket: SSLSocket) {
        socket.sslParameters = socket.sslParameters.apply {
            endpointIdentificationAlgorithm = "HTTPS"
        }
        socket.startHandshake()
    }

    private fun quoteImap(value: String): String = buildString {
        append('"')
        value.forEach { char ->
            if (char == '\\' || char == '"') append('\\')
            append(char)
        }
        append('"')
    }

    private fun wasNonCommandChecked(key: String): Boolean {
        return context.getSharedPreferences(PREFS_CHECKED_MAIL, Context.MODE_PRIVATE)
            .getStringSet(KEY_CHECKED_NON_COMMANDS, emptySet())
            ?.contains(key) == true
    }

    private fun extractBodyCommandLine(
        rawBodyBytes: ByteArray,
        contentType: String,
        transferEncoding: String,
        customPrefix: String,
    ): String? {
        if (rawBodyBytes.isEmpty()) return null
        val defaultCharset = resolveCharset(contentType)
        val boundary = Regex("""boundary\s*=\s*"?([^";\s]+)"?""", RegexOption.IGNORE_CASE)
            .find(contentType)
            ?.groupValues
            ?.getOrNull(1)
        val candidateTexts = if (!boundary.isNullOrBlank()) {
            extractMultipartPlainBodies(rawBodyBytes, boundary, defaultCharset)
        } else {
            listOf(decodeMimeBody(rawBodyBytes, transferEncoding, defaultCharset))
        }
        for (decodedBody in candidateTexts) {
            val matchedLine = decodedBody.lineSequence()
                .map { it.trim() }
                .firstOrNull { line ->
                    line.isNotBlank() && (
                        RemoteSmsCommand.parse(line, customPrefix) != null ||
                            RemoteQueryExecutor.parseQuery(line, customPrefix) != null
                        )
                }
            if (matchedLine != null) return matchedLine
        }
        return null
    }

    private fun extractMultipartPlainBodies(rawMultipartBytes: ByteArray, boundary: String, fallbackCharset: Charset): List<String> {
        // Use ISO-8859-1 1:1 byte preservation while splitting MIME parts so GBK/GB18030 raw bytes remain intact!
        val rawLatin1 = String(rawMultipartBytes, StandardCharsets.ISO_8859_1)
        val delimiter = "--$boundary"
        return rawLatin1.split(delimiter)
            .drop(1)
            .filterNot { it.trimStart().startsWith("--") }
            .mapNotNull { part ->
                val crlfSplit = part.indexOf("\r\n\r\n")
                val lfSplit = part.indexOf("\n\n")
                val (splitIdx, sepLen) = when {
                    crlfSplit >= 0 && (lfSplit < 0 || crlfSplit < lfSplit) -> crlfSplit to 4
                    lfSplit >= 0 -> lfSplit to 2
                    else -> return@mapNotNull null
                }
                val partHeaders = part.substring(0, splitIdx).replace(Regex("\\r?\\n[ \\t]+"), " ")
                val partTypeRaw = extractHeader(partHeaders, "Content-Type")
                val partTypeLower = partTypeRaw.lowercase()
                if (partTypeLower.isNotBlank() && !partTypeLower.contains("text/plain")) return@mapNotNull null
                val partCharset = if (partTypeRaw.contains("charset", ignoreCase = true)) {
                    resolveCharset(partTypeRaw)
                } else {
                    fallbackCharset
                }
                val partEncoding = extractHeader(partHeaders, "Content-Transfer-Encoding").lowercase()
                val partBodyBytes = part.substring(splitIdx + sepLen).trim('\r', '\n')
                    .toByteArray(StandardCharsets.ISO_8859_1)
                decodeMimeBody(partBodyBytes, partEncoding, partCharset)
            }
    }

    private fun decodeQuotedPrintableBytes(raw: ByteArray, softLineBreaks: Boolean): ByteArray {
        val out = ByteArrayOutputStream(raw.size)
        var i = 0
        while (i < raw.size) {
            val b = raw[i].toInt() and 0xFF
            if (b == '='.code) {
                if (softLineBreaks && i + 1 < raw.size && raw[i + 1] == '\n'.code.toByte()) {
                    i += 2
                    continue
                }
                if (softLineBreaks && i + 2 < raw.size &&
                    raw[i + 1] == '\r'.code.toByte() && raw[i + 2] == '\n'.code.toByte()
                ) {
                    i += 3
                    continue
                }
                if (i + 2 < raw.size) {
                    val h1 = Character.digit(raw[i + 1].toInt().toChar(), 16)
                    val h2 = Character.digit(raw[i + 2].toInt().toChar(), 16)
                    if (h1 >= 0 && h2 >= 0) {
                        out.write((h1 shl 4) or h2)
                        i += 3
                        continue
                    }
                }
            }
            out.write(b)
            i++
        }
        return out.toByteArray()
    }

    private fun decodeMimeBody(rawBytes: ByteArray, transferEncoding: String, charset: Charset): String {
        return when {
            transferEncoding.contains("base64") -> runCatching {
                val compactAscii = String(rawBytes, StandardCharsets.ISO_8859_1)
                    .filterNot { it == '\r' || it == '\n' || it == ' ' || it == '\t' }
                String(android.util.Base64.decode(compactAscii, android.util.Base64.DEFAULT), charset)
            }.getOrElse { String(rawBytes, charset) }
            transferEncoding.contains("quoted-printable") -> runCatching {
                String(decodeQuotedPrintableBytes(rawBytes, softLineBreaks = true), charset)
            }.getOrElse { String(rawBytes, charset) }
            else -> String(rawBytes, charset)
        }
    }

    private fun parseEmailReceivedAt(rawFetchText: String, dateHeader: String): Long {
        val internalMatch = INTERNAL_DATE_REGEX.find(rawFetchText)?.groupValues?.getOrNull(1)
        if (!internalMatch.isNullOrBlank()) {
            val parsed = runCatching {
                java.text.SimpleDateFormat("dd-MMM-yyyy HH:mm:ss Z", java.util.Locale.US)
                    .parse(internalMatch)?.time
            }.getOrNull()
            if (parsed != null && parsed > 0L) return parsed
        }
        if (dateHeader.isNotBlank()) {
            val patterns = listOf(
                "EEE, d MMM yyyy HH:mm:ss Z",
                "d MMM yyyy HH:mm:ss Z"
            )
            for (pat in patterns) {
                val parsed = runCatching {
                    java.text.SimpleDateFormat(pat, java.util.Locale.US).parse(dateHeader.trim())?.time
                }.getOrNull()
                if (parsed != null && parsed > 0L) return parsed
            }
        }
        return System.currentTimeMillis()
    }

    private fun rememberNonCommandChecked(key: String) {
        val prefs = context.getSharedPreferences(PREFS_CHECKED_MAIL, Context.MODE_PRIVATE)
        val checked = prefs.getStringSet(KEY_CHECKED_NON_COMMANDS, emptySet())
            ?.toMutableSet()
            ?: mutableSetOf()
        checked.add(key)
        if (checked.size > MAX_CHECKED_NON_COMMANDS) {
            checked.sortedWith(
                compareBy<String> { it.substringBeforeLast('|') }
                    .thenBy { it.substringAfterLast('|').toLongOrNull() ?: 0L }
            ).take(checked.size - MAX_CHECKED_NON_COMMANDS).forEach(checked::remove)
        }
        prefs.edit().putStringSet(KEY_CHECKED_NON_COMMANDS, checked).apply()
    }

    companion object {
        private const val TAG = "EmailRemotePoller"
        private const val PREFS_CHECKED_MAIL = "email_remote_checked_mail"
        private const val KEY_CHECKED_NON_COMMANDS = "non_command_uids"
        private const val MAX_CHECKED_NON_COMMANDS = 500
        private const val MAX_IMAP_LINE_BYTES = 65_536
        private const val MAX_IMAP_LITERAL_BYTES = 4 * 1024 * 1024
        private val LITERAL_COUNT_REGEX = Regex("""\{(\d+)\+?\}\s*$""")
        private val INLINE_QUOTED_HEADER_REGEX = Regex("""BODY\[HEADER[^\]]*\]\s+"((?:\\.|[^"\\])*)"""", RegexOption.IGNORE_CASE)
        private val INLINE_QUOTED_TEXT_REGEX = Regex("""BODY\[TEXT\]\s+"((?:\\.|[^"\\])*)"""", RegexOption.IGNORE_CASE)
        private val UID_VALIDITY_REGEX = "\\[UIDVALIDITY\\s+(\\d+)]".toRegex(RegexOption.IGNORE_CASE)
        private val INTERNAL_DATE_REGEX = "INTERNALDATE\\s+\"([^\"]+)\"".toRegex(RegexOption.IGNORE_CASE)
    }
}
