package org.fossify.messages.remote

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import androidx.core.content.ContextCompat
import org.fossify.messages.autofill.VerificationCodeExtractor
import org.fossify.messages.extensions.config
import org.fossify.messages.extensions.messagesDB
import org.fossify.messages.forwarding.MultiForwardConfig
import org.fossify.messages.forwarding.SmsDirectBillingPolicy
import org.fossify.messages.forwarding.SmsDirectSendGuard
import org.fossify.messages.messaging.MessagingUtils
import org.fossify.messages.messaging.SimResolutionRequest
import org.fossify.messages.messaging.SubscriptionResolver
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.ArrayDeque
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Optional embedded LAN / Tailscale HTTP API server (`LocalHttpApiServer`) for NAS / Synology / HomeAssistant / OpenWrt
 * zero-cloud direct integration.
 *
 * Strict Security & Carrier Billing Invariants:
 * 1. Disabled by default (`localHttpApiEnabled = false`).
 * 2. Refuses to start unless a non-trivial Bearer Token (>= 8 chars) is configured; verifies token with constant-time
 *    `MessageDigest.isEqual` on EVERY request.
 * 3. Accepts connections ONLY from loopback, RFC1918 private LAN (`10/8`, `172.16/12`, `192.168/16`), Tailscale/WireGuard
 *    CGNAT (`100.64.0.0/10` on non-cellular interfaces), or IPv6 loopback/link-local/ULA (`fc00::/7`).
 * 4. `POST /api/sms/send` enforces sliding-window rate limits (max 10/min, 40/hour) + [SmsDirectBillingPolicy.isSelfNumber]
 *    loop guard + outbound echo guard so misconfigured scripts can never cause runaway SMS billing!
 */
object LocalHttpApiServer {
    private const val TAG = "LocalHttpApiServer"
    private const val MAX_SEND_PER_MINUTE = 10
    private const val MAX_SEND_PER_HOUR = 40
    private const val MAX_HEADER_BYTES = 8_192
    private const val MAX_BODY_BYTES = 65_536

    internal data class ParsedHttpRequest(
        val method: String,
        val fullTarget: String,
        val headers: Map<String, String>,
        val bodyText: String,
        val errorStatus: Int = 0,
        val errorMessage: String = "",
    )

    private val running = AtomicBoolean(false)
    @Volatile private var boundPort: Int = -1
    @Volatile private var serverSocket: ServerSocket? = null
    private val sendTimestamps = ArrayDeque<Long>()
    private val rateLock = Any()
    private val workerPool = ThreadPoolExecutor(
        0,
        8,
        30L,
        TimeUnit.SECONDS,
        ArrayBlockingQueue(16),
        { r -> Thread(r, "local-http-api-worker").apply { isDaemon = true } },
        ThreadPoolExecutor.AbortPolicy()
    )

    fun isRunning(): Boolean = running.get() && serverSocket?.isClosed == false

    @Synchronized
    fun syncWithConfig(context: Context) {
        val appContext = context.applicationContext
        val cfg = MultiForwardConfig(appContext)
        val enabled = cfg.localHttpApiEnabled
        val port = cfg.localHttpApiPort
        val token = cfg.localHttpApiToken().trim()
        if (!enabled || token.length < 8) {
            stop()
            return
        }
        if (isRunning() && boundPort == port) return
        stop()
        startInternal(appContext, port)
    }

    @Synchronized
    fun stop() {
        running.set(false)
        boundPort = -1
        runCatching { serverSocket?.close() }
        serverSocket = null
    }

    internal fun isAllowedPeerAddress(addr: InetAddress?): Boolean {
        if (addr == null) return false
        if (addr is Inet6Address) {
            val raw = addr.address
            // Unwrap IPv4-mapped IPv6 ::ffff:a.b.c.d so IPv4 private/public checks cannot be bypassed
            val isIpv4Mapped = raw.size == 16 &&
                (0 until 10).all { raw[it] == 0.toByte() } &&
                raw[10] == 0xFF.toByte() &&
                raw[11] == 0xFF.toByte()
            if (isIpv4Mapped) {
                val ipv4 = runCatching { InetAddress.getByAddress(raw.copyOfRange(12, 16)) }.getOrNull()
                return isAllowedPeerAddress(ipv4)
            }
            if (addr.isLoopbackAddress || addr.isLinkLocalAddress || addr.isSiteLocalAddress) return true
            val firstByte = raw[0].toInt() and 0xFF
            // IPv6 Unique Local Address fc00::/7
            return (firstByte and 0xFE) == 0xFC
        }
        if (addr.isLoopbackAddress || addr.isSiteLocalAddress || addr.isLinkLocalAddress) return true
        if (addr is Inet4Address) {
            val b = addr.address
            val b0 = b[0].toInt() and 0xFF
            val b1 = b[1].toInt() and 0xFF
            // Tailscale / WireGuard CGNAT 100.64.0.0/10
            if (b0 == 100 && b1 in 64..127) return true
        }
        return false
    }

    private fun isCellularLocalInterface(localAddr: InetAddress?): Boolean {
        if (localAddr == null || localAddr.isLoopbackAddress) return false
        val ifaceName = runCatching {
            NetworkInterface.getByInetAddress(localAddr)?.name?.lowercase().orEmpty()
        }.getOrDefault("")
        if (ifaceName.isEmpty()) return false
        return ifaceName.startsWith("rmnet") ||
            ifaceName.startsWith("ccmni") ||
            ifaceName.startsWith("pdp") ||
            ifaceName.startsWith("wwan") ||
            ifaceName.startsWith("clat") ||
            ifaceName.startsWith("ril")
    }

    internal fun verifyBearerToken(expectedToken: String, authHeader: String?, headerToken: String?): Boolean {
        val cleanExpected = expectedToken.trim()
        if (cleanExpected.length < 8) return false
        val candidate = when {
            !authHeader.isNullOrBlank() && authHeader.startsWith("Bearer ", ignoreCase = true) ->
                authHeader.substring(7).trim()
            !headerToken.isNullOrBlank() -> headerToken.trim()
            else -> return false
        }
        return MessageDigest.isEqual(
            cleanExpected.toByteArray(StandardCharsets.UTF_8),
            candidate.toByteArray(StandardCharsets.UTF_8)
        )
    }

    /**
     * Reads HTTP/1.1 request line + headers + exact UTF-8 byte body (`Content-Length` is in bytes, NOT UTF-16 chars!).
     */
    internal fun readHttpRequest(rawInput: InputStream): ParsedHttpRequest? {
        val input = if (rawInput is BufferedInputStream) rawInput else BufferedInputStream(rawInput, 8192)
        val headerBuf = ByteArrayOutputStream(512)
        var state = 0 // 0=init, 1=\r, 2=\r\n, 3=\r\n\r
        var prevLf = false
        while (true) {
            val b = input.read()
            if (b < 0) {
                if (headerBuf.size() == 0) return null
                break
            }
            headerBuf.write(b)
            if (headerBuf.size() > MAX_HEADER_BYTES) {
                return ParsedHttpRequest("", "", emptyMap(), "", 431, "Request headers too large")
            }
            when (b) {
                '\r'.code -> state = if (state == 2) 3 else 1
                '\n'.code -> {
                    if (state == 3 || prevLf) break
                    state = if (state == 1) 2 else 0
                }
                else -> state = 0
            }
            prevLf = (b == '\n'.code)
        }

        val headerText = String(headerBuf.toByteArray(), StandardCharsets.ISO_8859_1)
        val lines = headerText.split("\r\n", "\n")
        val requestLine = lines.firstOrNull()?.trim().orEmpty()
        if (requestLine.isEmpty()) return null
        val parts = requestLine.split(' ').filter(String::isNotEmpty)
        if (parts.size < 2) {
            return ParsedHttpRequest("", "", emptyMap(), "", 400, "Malformed request line")
        }
        val method = parts[0].uppercase()
        val fullTarget = parts[1]
        val headers = LinkedHashMap<String, String>()
        for (i in 1 until lines.size) {
            val line = lines[i]
            if (line.isEmpty()) break
            val sep = line.indexOf(':')
            if (sep > 0) {
                val k = line.substring(0, sep).trim().lowercase()
                val v = line.substring(sep + 1).trim()
                headers[k] = v
            }
        }

        val transferEncoding = headers["transfer-encoding"].orEmpty().lowercase()
        if (transferEncoding.contains("chunked")) {
            return ParsedHttpRequest(method, fullTarget, headers, "", 411, "Chunked transfer-encoding not supported; send Content-Length")
        }

        val contentLengthHeader = headers["content-length"]
        val contentLength = if (contentLengthHeader == null) {
            0
        } else {
            val parsed = contentLengthHeader.toIntOrNull()
                ?: return ParsedHttpRequest(method, fullTarget, headers, "", 400, "Invalid Content-Length")
            if (parsed < 0) return ParsedHttpRequest(method, fullTarget, headers, "", 400, "Invalid Content-Length")
            if (parsed > MAX_BODY_BYTES) return ParsedHttpRequest(method, fullTarget, headers, "", 413, "Payload too large")
            parsed
        }

        val bodyText = if (contentLength > 0) {
            val bodyBytes = ByteArray(contentLength)
            var readTotal = 0
            while (readTotal < contentLength) {
                val n = input.read(bodyBytes, readTotal, contentLength - readTotal)
                if (n < 0) {
                    return ParsedHttpRequest(method, fullTarget, headers, "", 400, "Incomplete request body")
                }
                readTotal += n
            }
            String(bodyBytes, StandardCharsets.UTF_8)
        } else {
            ""
        }
        return ParsedHttpRequest(method, fullTarget, headers, bodyText)
    }

    private fun startInternal(appContext: Context, port: Int) {
        try {
            val srv = ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(port))
            }
            serverSocket = srv
            boundPort = port
            running.set(true)
            Thread({
                while (running.get() && !srv.isClosed) {
                    val client = try {
                        srv.accept()
                    } catch (_: Exception) {
                        break
                    }
                    if (!isAllowedPeerAddress(client.inetAddress) || isCellularLocalInterface(client.localAddress)) {
                        runCatching { client.close() }
                        continue
                    }
                    try {
                        workerPool.execute {
                            handleClient(appContext, client)
                        }
                    } catch (_: RejectedExecutionException) {
                        runCatching { client.close() }
                    }
                }
            }, "local-http-api-accept").apply {
                isDaemon = true
                start()
            }
            Log.i(TAG, "Local HTTP API listening on LAN/Tailscale port $port")
        } catch (e: Exception) {
            running.set(false)
            boundPort = -1
            Log.w(TAG, "Failed to bind Local HTTP API port $port: ${e.javaClass.simpleName}")
        }
    }

    private fun handleClient(context: Context, socket: Socket) {
        socket.use { sock ->
            sock.soTimeout = 8_000
            if (!isAllowedPeerAddress(sock.inetAddress) || isCellularLocalInterface(sock.localAddress)) {
                writeJson(sock, 403, JSONObject().put("ok", false).put("error", "LAN/Tailscale private network only"))
                return
            }
            val parsed = runCatching { readHttpRequest(sock.getInputStream()) }.getOrNull() ?: return
            if (parsed.errorStatus != 0) {
                writeJson(sock, parsed.errorStatus, JSONObject().put("ok", false).put("error", parsed.errorMessage))
                return
            }
            val expectedToken = MultiForwardConfig(context).localHttpApiToken()
            if (!verifyBearerToken(expectedToken, parsed.headers["authorization"], parsed.headers["x-api-token"])) {
                writeJson(sock, 401, JSONObject().put("ok", false).put("error", "Unauthorized"))
                return
            }

            val path = parsed.fullTarget.substringBefore('?')
            val queryStr = parsed.fullTarget.substringAfter('?', "")
            val queryParams = parseQueryParams(queryStr)

            when {
                parsed.method == "GET" && path == "/api/status" -> {
                    val summary = RemoteQueryExecutor.execute(context, RemoteQueryAction.DeviceStatus, compactForSms = false)
                    writeJson(sock, 200, JSONObject().put("ok", true).put("summary", summary).put("time", System.currentTimeMillis()))
                }

                parsed.method == "GET" && path == "/api/sms" -> {
                    val limit = (queryParams["limit"]?.toIntOrNull() ?: 10).coerceIn(1, 50)
                    val q = queryParams["q"].orEmpty().trim()
                    val items = JSONArray()
                    val list = runCatching {
                        val recycledIds = context.messagesDB.getAllRecycleBinMessages().mapTo(HashSet()) { it.id }
                        val queryPattern = if (q.isBlank()) "%" else "%$q%"
                        context.messagesDB.getMessagesWithText(queryPattern, limit = (limit * 4).coerceIn(40, 200))
                            .filter { !it.isScheduled && it.id !in recycledIds }
                            .sortedByDescending { it.date }
                            .take(limit)
                    }.getOrDefault(emptyList())
                    list.forEach { msg ->
                        items.put(
                            JSONObject()
                                .put("id", msg.id)
                                .put("sender", msg.senderPhoneNumber.ifBlank { msg.senderName })
                                .put("body", msg.body)
                                .put("code", VerificationCodeExtractor.extractCode(msg.body).orEmpty())
                                .put("timestamp", msg.date.toLong() * 1000L)
                        )
                    }
                    writeJson(sock, 200, JSONObject().put("ok", true).put("count", items.length()).put("items", items))
                }

                parsed.method == "POST" && path == "/api/sms/send" -> {
                    handleSendSms(context, sock, parsed.bodyText)
                }

                else -> {
                    writeJson(sock, 404, JSONObject().put("ok", false).put("error", "Unknown endpoint: ${parsed.method} $path"))
                }
            }
        }
    }

    private fun handleSendSms(context: Context, sock: Socket, bodyText: String) {
        val json = runCatching { JSONObject(bodyText) }.getOrNull()
        if (json == null) {
            writeJson(sock, 400, JSONObject().put("ok", false).put("error", "Invalid JSON body"))
            return
        }
        val rawTo = json.optString("to", json.optString("phone")).trim()
        val to = rawTo.replace(" ", "").replace("-", "")
        val content = json.optString("content", json.optString("text")).trim()
        val simSlot = json.optInt("sim", 0) // 1 = SIM1, 2 = SIM2, 0 = default
        val validPhone = to.length in 3..24 &&
            to.all { it.isDigit() || it == '+' } &&
            to.indexOf('+', startIndex = 1) == -1 &&
            to.any { it.isDigit() }
        if (!validPhone || content.isBlank() || content.length > 500) {
            writeJson(sock, 400, JSONObject().put("ok", false).put("error", "Invalid recipient or content"))
            return
        }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) {
            writeJson(sock, 403, JSONObject().put("ok", false).put("error", "SEND_SMS permission not granted"))
            return
        }
        val multiCfg = MultiForwardConfig(context)
        val ownNumbers = runCatching {
            buildSet {
                add(multiCfg.simOneNumber)
                add(multiCfg.simTwoNumber)
                SubscriptionResolver.getActiveSubscriptionSnapshots(context).forEach { add(it.number) }
            }
        }.getOrDefault(emptySet())
        if (SmsDirectBillingPolicy.isSelfNumber(to, ownNumbers)) {
            writeJson(sock, 403, JSONObject().put("ok", false).put("error", "Blocked self-number SMS loop"))
            return
        }

        val simRes = SubscriptionResolver.resolve(
            context,
            SimResolutionRequest(
                explicitSlotIndex = if (simSlot in 1..2) simSlot - 1 else null,
                configuredMode = when (simSlot) {
                    1 -> SubscriptionResolver.MODE_SIM1
                    2 -> SubscriptionResolver.MODE_SIM2
                    else -> SubscriptionResolver.MODE_DEFAULT
                },
                allowFallback = simSlot !in 1..2,
            )
        )
        if (!simRes.isSuccessful || simRes.resolvedSubscriptionId < 0) {
            writeJson(sock, 503, JSONObject().put("ok", false).put("error", "Requested SIM unavailable: ${simRes.errorReason}"))
            return
        }

        val now = System.currentTimeMillis()
        val allowedByRate = synchronized(rateLock) {
            while (sendTimestamps.isNotEmpty() && now - sendTimestamps.peekFirst()!! > 3_600_000L) {
                sendTimestamps.removeFirst()
            }
            val lastMinute = sendTimestamps.count { now - it <= 60_000L }
            if (lastMinute >= MAX_SEND_PER_MINUTE || sendTimestamps.size >= MAX_SEND_PER_HOUR) {
                false
            } else {
                sendTimestamps.addLast(now)
                true
            }
        }
        if (!allowedByRate) {
            writeJson(sock, 429, JSONObject().put("ok", false).put("error", "Rate limit exceeded"))
            return
        }

        runCatching {
            SmsDirectSendGuard.recordOutboundContent(content, "local-http-api")
            MessagingUtils(context).sendSmsMessage(
                text = content,
                addresses = setOf(to),
                subId = simRes.resolvedSubscriptionId,
                requireDeliveryReport = context.config.enableDeliveryReports,
            )
            writeJson(sock, 200, JSONObject().put("ok", true).put("to", to).put("subId", simRes.resolvedSubscriptionId))
        }.onFailure { err ->
            writeJson(sock, 500, JSONObject().put("ok", false).put("error", err.message ?: err.javaClass.simpleName))
        }
    }

    private fun parseQueryParams(query: String): Map<String, String> {
        if (query.isBlank()) return emptyMap()
        return buildMap {
            query.split('&').forEach { pair ->
                val idx = pair.indexOf('=')
                if (idx > 0) {
                    val k = runCatching { URLDecoder.decode(pair.substring(0, idx), "UTF-8") }.getOrDefault("")
                    val v = runCatching { URLDecoder.decode(pair.substring(idx + 1), "UTF-8") }.getOrDefault("")
                    if (k.isNotEmpty()) put(k, v)
                }
            }
        }
    }

    private fun writeJson(sock: Socket, status: Int, payload: JSONObject) {
        val statusText = when (status) {
            200 -> "OK"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            403 -> "Forbidden"
            404 -> "Not Found"
            411 -> "Length Required"
            413 -> "Payload Too Large"
            429 -> "Too Many Requests"
            431 -> "Request Header Fields Too Large"
            503 -> "Service Unavailable"
            else -> "Error"
        }
        val bytes = payload.toString().toByteArray(StandardCharsets.UTF_8)
        val header = "HTTP/1.1 $status $statusText\r\n" +
            "Content-Type: application/json; charset=utf-8\r\n" +
            "Content-Length: ${bytes.size}\r\n" +
            "Connection: close\r\n\r\n"
        runCatching {
            val out = sock.getOutputStream()
            out.write(header.toByteArray(StandardCharsets.UTF_8))
            out.write(bytes)
            out.flush()
        }
    }
}
