package org.fossify.messages.remote

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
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
import java.net.SocketTimeoutException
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
 *    SHA-256 `MessageDigest.isEqual` BEFORE reading request body on EVERY request.
 * 3. Accepts connections ONLY from loopback, RFC1918 private LAN (`10/8`, `172.16/12`, `192.168/16`), Tailscale/WireGuard
 *    CGNAT (`100.64.0.0/10` on non-cellular interfaces), or IPv6 loopback/link-local/ULA (`fc00::/7`), blocking all
 *    cellular interfaces (including 464XLAT `v4-*`, Unisoc `seth_w*`, `ccmni*`, `rmnet*`, and `TRANSPORT_CELLULAR`).
 * 4. `POST /api/sms/send` enforces sliding-window rate limits (max 10/min, 40/hour) + [SmsDirectBillingPolicy.isSelfNumber]
 *    loop guard + outbound echo guard so misconfigured scripts can never cause runaway SMS billing!
 */
object LocalHttpApiServer {
    private const val TAG = "LocalHttpApiServer"
    private const val MAX_SEND_PER_MINUTE = 10
    private const val MAX_SEND_PER_HOUR = 40
    private const val MAX_HEADER_BYTES = 8_192
    private const val MAX_BODY_BYTES = 65_536
    private const val REQUEST_DEADLINE_MS = 8_000L

    internal data class ParsedHttpRequest(
        val method: String,
        val fullTarget: String,
        val headers: Map<String, String>,
        val bodyText: String,
        val errorStatus: Int = 0,
        val errorMessage: String = "",
    )

    internal data class ParsedHttpHeaderPhase(
        val request: ParsedHttpRequest,
        val contentLength: Int,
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

    private fun unwrapIpv4Mapped(addr: InetAddress): InetAddress {
        if (addr is Inet6Address) {
            val raw = addr.address
            val isIpv4Mapped = raw.size == 16 &&
                (0 until 10).all { raw[it] == 0.toByte() } &&
                raw[10] == 0xFF.toByte() &&
                raw[11] == 0xFF.toByte()
            if (isIpv4Mapped) {
                return runCatching { InetAddress.getByAddress(raw.copyOfRange(12, 16)) }.getOrDefault(addr)
            }
        }
        return addr
    }

    internal fun isAllowedPeerAddress(addr: InetAddress?): Boolean {
        if (addr == null) return false
        val unwrapped = unwrapIpv4Mapped(addr)
        if (unwrapped is Inet6Address) {
            if (unwrapped.isLoopbackAddress || unwrapped.isLinkLocalAddress || unwrapped.isSiteLocalAddress) return true
            val firstByte = unwrapped.address[0].toInt() and 0xFF
            // IPv6 Unique Local Address fc00::/7
            return (firstByte and 0xFE) == 0xFC
        }
        if (unwrapped.isLoopbackAddress || unwrapped.isSiteLocalAddress || unwrapped.isLinkLocalAddress) return true
        if (unwrapped is Inet4Address) {
            val b = unwrapped.address
            val b0 = b[0].toInt() and 0xFF
            val b1 = b[1].toInt() and 0xFF
            // Tailscale / WireGuard CGNAT 100.64.0.0/10
            if (b0 == 100 && b1 in 64..127) return true
        }
        return false
    }

    internal fun isCellularInterfaceName(rawName: String): Boolean {
        val name = rawName.trim().lowercase()
        if (name.isEmpty()) return false
        return name.startsWith("v4-") ||
            name.startsWith("seth_w") ||
            name.startsWith("ccmni") ||
            name.startsWith("rmnet") ||
            name.startsWith("pdp") ||
            name.startsWith("wwan") ||
            name.startsWith("clat") ||
            name.startsWith("ril") ||
            name.startsWith("ims")
    }

    /**
     * Avoid static references to [android.net.LinkProperties] / [android.net.LinkAddress] in DEX
     * method signatures because `org.fossify:mmslib` bundles legacy Android 4.x stubs of those
     * classes that R8 otherwise treats as program classes, triggering ART `VerifyError` in release builds.
     */
    private fun linkPropertiesMatchReflective(lp: Any, targetAddr: InetAddress, ifaceName: String): Boolean {
        val lpClass = lp.javaClass
        val lpIface = runCatching {
            (lpClass.getMethod("getInterfaceName").invoke(lp) as? String)?.trim().orEmpty()
        }.getOrDefault("")

        fun extractLinkAddresses(): List<InetAddress> = runCatching {
            val rawAddrs = lpClass.getMethod("getLinkAddresses").invoke(lp) as? Iterable<*> ?: return@runCatching emptyList()
            rawAddrs.mapNotNull { linkAddr ->
                if (linkAddr == null) null
                else (linkAddr.javaClass.getMethod("getAddress").invoke(linkAddr) as? InetAddress)?.let(::unwrapIpv4Mapped)
            }
        }.getOrDefault(emptyList())

        if (lpIface.isNotEmpty()) {
            if (ifaceName.isNotEmpty() && lpIface.equals(ifaceName, ignoreCase = true)) {
                return true
            }
            if (isCellularInterfaceName(lpIface) && extractLinkAddresses().any { it == targetAddr }) {
                return true
            }
        }
        if (extractLinkAddresses().any { it == targetAddr }) {
            return true
        }
        val stacked = runCatching {
            (lpClass.getMethod("getStackedLinks").invoke(lp) as? Iterable<*>)
                ?.filterNotNull()
                .orEmpty()
        }.getOrDefault(emptyList())
        return stacked.any { linkPropertiesMatchReflective(it, targetAddr, ifaceName) }
    }

    private fun isCellularLocalInterface(context: Context?, localAddr: InetAddress?): Boolean {
        if (localAddr == null || localAddr.isLoopbackAddress) return false
        val normalizedAddr = unwrapIpv4Mapped(localAddr)
        if (normalizedAddr.isLoopbackAddress) return false
        val ifaceName = runCatching {
            (NetworkInterface.getByInetAddress(normalizedAddr) ?: NetworkInterface.getByInetAddress(localAddr))
                ?.name?.lowercase().orEmpty()
        }.getOrDefault("")
        if (isCellularInterfaceName(ifaceName)) return true

        val cm = runCatching { context?.getSystemService(ConnectivityManager::class.java) }.getOrNull()
        if (cm != null) {
            val getLpMethod = runCatching {
                ConnectivityManager::class.java.getMethod("getLinkProperties", android.net.Network::class.java)
            }.getOrNull()
            val isCellularTransport = runCatching {
                @Suppress("DEPRECATION")
                cm.allNetworks.any { net ->
                    val caps = cm.getNetworkCapabilities(net) ?: return@any false
                    if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) return@any false
                    val lp = getLpMethod?.invoke(cm, net) ?: return@any false
                    linkPropertiesMatchReflective(lp, normalizedAddr, ifaceName)
                }
            }.getOrDefault(false)
            if (isCellularTransport) return true
        }
        return false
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
        if (candidate.isEmpty()) return false
        val sha256 = MessageDigest.getInstance("SHA-256")
        val expectedDigest = sha256.digest(cleanExpected.toByteArray(StandardCharsets.UTF_8))
        val candidateDigest = MessageDigest.getInstance("SHA-256")
            .digest(candidate.toByteArray(StandardCharsets.UTF_8))
        return MessageDigest.isEqual(expectedDigest, candidateDigest)
    }

    private fun applyRemainingSocketTimeout(sock: Socket?, deadlineNano: Long): Boolean {
        val remainingNs = deadlineNano - System.nanoTime()
        if (remainingNs <= 0L) return false
        if (sock != null) {
            val remainingMs = TimeUnit.NANOSECONDS.toMillis(remainingNs).coerceIn(1L, REQUEST_DEADLINE_MS).toInt()
            sock.soTimeout = remainingMs
        }
        return true
    }

    internal fun readHttpHeaders(
        input: BufferedInputStream,
        deadlineNano: Long,
        sock: Socket? = null,
    ): ParsedHttpHeaderPhase? {
        val headerBuf = ByteArrayOutputStream(512)
        var state = 0 // 0=init, 1=\r, 2=\r\n, 3=\r\n\r
        var prevLf = false
        while (true) {
            if (!applyRemainingSocketTimeout(sock, deadlineNano)) {
                return ParsedHttpHeaderPhase(
                    ParsedHttpRequest("", "", emptyMap(), "", 408, "Request timeout"),
                    0
                )
            }
            val b = try {
                input.read()
            } catch (_: SocketTimeoutException) {
                return ParsedHttpHeaderPhase(
                    ParsedHttpRequest("", "", emptyMap(), "", 408, "Request timeout"),
                    0
                )
            }
            if (b < 0) {
                if (headerBuf.size() == 0) return null
                break
            }
            headerBuf.write(b)
            if (headerBuf.size() > MAX_HEADER_BYTES) {
                return ParsedHttpHeaderPhase(
                    ParsedHttpRequest("", "", emptyMap(), "", 431, "Request headers too large"),
                    0
                )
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
            return ParsedHttpHeaderPhase(
                ParsedHttpRequest("", "", emptyMap(), "", 400, "Malformed request line"),
                0
            )
        }
        val method = parts[0].uppercase()
        val fullTarget = parts[1]
        val headers = LinkedHashMap<String, String>()
        for (i in 1 until lines.size) {
            val line = lines[i]
            if (line.isEmpty()) break
            val sep = line.indexOf(':')
            if (sep <= 0) {
                return ParsedHttpHeaderPhase(
                    ParsedHttpRequest(method, fullTarget, headers, "", 400, "Malformed header line"),
                    0
                )
            }
            val k = line.substring(0, sep).trim().lowercase()
            val v = line.substring(sep + 1).trim()
            if ((k == "content-length" || k == "transfer-encoding") && headers.containsKey(k)) {
                return ParsedHttpHeaderPhase(
                    ParsedHttpRequest(method, fullTarget, headers, "", 400, "Duplicate $k header"),
                    0
                )
            }
            headers[k] = v
        }

        val hasTransferEncoding = headers.containsKey("transfer-encoding")
        val contentLengthHeader = headers["content-length"]
        if (hasTransferEncoding && contentLengthHeader != null) {
            return ParsedHttpHeaderPhase(
                ParsedHttpRequest(method, fullTarget, headers, "", 400, "Conflicting Transfer-Encoding and Content-Length"),
                0
            )
        }
        val transferEncoding = headers["transfer-encoding"].orEmpty().lowercase()
        if (transferEncoding.isNotBlank()) {
            val code = if (transferEncoding.contains("chunked")) 411 else 400
            return ParsedHttpHeaderPhase(
                ParsedHttpRequest(method, fullTarget, headers, "", code, "Transfer-Encoding not supported; send Content-Length"),
                0
            )
        }

        val contentLength = if (contentLengthHeader == null) {
            0
        } else {
            val parsed = contentLengthHeader.toIntOrNull()
                ?: return ParsedHttpHeaderPhase(
                    ParsedHttpRequest(method, fullTarget, headers, "", 400, "Invalid Content-Length"),
                    0
                )
            if (parsed < 0) {
                return ParsedHttpHeaderPhase(
                    ParsedHttpRequest(method, fullTarget, headers, "", 400, "Invalid Content-Length"),
                    0
                )
            }
            if (parsed > MAX_BODY_BYTES) {
                return ParsedHttpHeaderPhase(
                    ParsedHttpRequest(method, fullTarget, headers, "", 413, "Payload too large"),
                    0
                )
            }
            parsed
        }

        return ParsedHttpHeaderPhase(
            ParsedHttpRequest(method, fullTarget, headers, ""),
            contentLength
        )
    }

    internal fun readHttpBody(
        input: BufferedInputStream,
        headerRequest: ParsedHttpRequest,
        contentLength: Int,
        deadlineNano: Long,
        sock: Socket? = null,
    ): ParsedHttpRequest {
        if (contentLength <= 0) return headerRequest
        val bodyBytes = ByteArray(contentLength)
        var readTotal = 0
        while (readTotal < contentLength) {
            if (!applyRemainingSocketTimeout(sock, deadlineNano)) {
                return headerRequest.copy(errorStatus = 408, errorMessage = "Request body timeout")
            }
            val n = try {
                input.read(bodyBytes, readTotal, contentLength - readTotal)
            } catch (_: SocketTimeoutException) {
                return headerRequest.copy(errorStatus = 408, errorMessage = "Request body timeout")
            }
            if (n < 0) {
                return headerRequest.copy(errorStatus = 400, errorMessage = "Incomplete request body")
            }
            readTotal += n
        }
        return headerRequest.copy(bodyText = String(bodyBytes, StandardCharsets.UTF_8))
    }

    /**
     * Reads HTTP/1.1 request line + headers + exact UTF-8 byte body (`Content-Length` is in bytes, NOT UTF-16 chars!).
     */
    internal fun readHttpRequest(rawInput: InputStream, timeoutMs: Long = REQUEST_DEADLINE_MS): ParsedHttpRequest? {
        val input = if (rawInput is BufferedInputStream) rawInput else BufferedInputStream(rawInput, 8192)
        val deadlineNano = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs.coerceAtLeast(1L))
        val headerPhase = readHttpHeaders(input, deadlineNano, null) ?: return null
        if (headerPhase.request.errorStatus != 0 || headerPhase.contentLength <= 0) {
            return headerPhase.request
        }
        return readHttpBody(input, headerPhase.request, headerPhase.contentLength, deadlineNano, null)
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
                    if (!isAllowedPeerAddress(client.inetAddress) || isCellularLocalInterface(appContext, client.localAddress)) {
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
            val deadlineNano = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(REQUEST_DEADLINE_MS)
            sock.soTimeout = REQUEST_DEADLINE_MS.toInt()
            if (!isAllowedPeerAddress(sock.inetAddress) || isCellularLocalInterface(context, sock.localAddress)) {
                writeJson(sock, 403, JSONObject().put("ok", false).put("error", "LAN/Tailscale private network only"))
                return
            }
            val bufferedIn = runCatching { BufferedInputStream(sock.getInputStream(), 8192) }.getOrNull() ?: return
            val headerPhase = runCatching { readHttpHeaders(bufferedIn, deadlineNano, sock) }.getOrNull() ?: return
            val headerReq = headerPhase.request
            if (headerReq.errorStatus != 0) {
                writeJson(sock, headerReq.errorStatus, JSONObject().put("ok", false).put("error", headerReq.errorMessage))
                return
            }

            // Authenticate BEFORE reading request body to prevent unauthenticated Slowloris body holds
            val expectedToken = MultiForwardConfig(context).localHttpApiToken()
            if (!verifyBearerToken(expectedToken, headerReq.headers["authorization"], headerReq.headers["x-api-token"])) {
                writeJson(sock, 401, JSONObject().put("ok", false).put("error", "Unauthorized"))
                return
            }

            val parsed = runCatching {
                readHttpBody(bufferedIn, headerReq, headerPhase.contentLength, deadlineNano, sock)
            }.getOrNull() ?: return
            if (parsed.errorStatus != 0) {
                writeJson(sock, parsed.errorStatus, JSONObject().put("ok", false).put("error", parsed.errorMessage))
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
        val simSlot = if (json.has("simSlot")) json.optInt("simSlot", 0) else json.optInt("sim", 0) // 1 = SIM1, 2 = SIM2, 0 = default
        val asciiDigitCount = to.count { it in '0'..'9' }
        val validPhone = to.length in 3..24 &&
            asciiDigitCount >= 3 &&
            to.all { (it in '0'..'9') || it == '+' } &&
            to.indexOf('+', startIndex = 1) == -1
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
            408 -> "Request Timeout"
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
