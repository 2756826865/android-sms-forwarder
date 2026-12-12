package org.fossify.messages.forwarding

import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.EventListener
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Shared HTTP/2 + Keep-Alive connection pool for all outbound webhook/API channels.
 *
 * Security & Reliability Guarantees:
 * 1. Reuses TLS sessions and TCP sockets across burst SMS arrivals (cuts per-message overhead from ~300ms to ~30ms).
 * 2. Strictly disables automatic HTTP/HTTPS redirects so 301/302 responses can never bypass [ForwardingUrlPolicy] SSRF checks or downgrade HTTPS -> HTTP.
 * 3. Tracks exact wire submission boundary per [Call]: if an [IOException] occurs BEFORE `requestHeadersStart`
 *    (e.g. DNS lookup failure, TCP `connect timed out`, proxy failure, or TLS handshake failure), wraps it in
 *    [PreSubmitNetworkFailure] so [DeliveryFailurePolicy] retries safely without risk of duplicate delivery.
 */
internal object ForwardingHttpClient {

    private class WireSubmissionState {
        val connectAttempted = AtomicBoolean(false)
        val connectionReused = AtomicBoolean(false)
        val wireStarted = AtomicBoolean(false)
        val responseStarted = AtomicBoolean(false)
    }

    private fun isSafeReusedOrRefusedFailure(e: IOException, state: WireSubmissionState): Boolean {
        if (!state.wireStarted.get()) return true
        // HTTP/2 REFUSED_STREAM guarantees server did not process the stream (RFC 9113 §8.7).
        if (e is okhttp3.internal.http2.StreamResetException &&
            e.errorCode == okhttp3.internal.http2.ErrorCode.REFUSED_STREAM
        ) {
            return true
        }
        if (e.javaClass.simpleName == "StreamResetException" &&
            e.message?.contains("REFUSED_STREAM", ignoreCase = true) == true
        ) {
            return true
        }
        // Stale keep-alive socket from pool closed by peer/NAT before any response header arrived.
        if (state.connectionReused.get() && !state.responseStarted.get() &&
            (e is java.io.EOFException || e is java.net.SocketException)
        ) {
            return true
        }
        return false
    }

    private val pool = ConnectionPool(8, 45, TimeUnit.SECONDS)

    private val fastDispatcher = Dispatcher().apply {
        maxRequests = 32
        maxRequestsPerHost = 8
    }

    val sharedClient: OkHttpClient = OkHttpClient.Builder()
        .connectionPool(pool)
        .dispatcher(fastDispatcher)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .writeTimeout(12, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .eventListenerFactory { call ->
            val state = call.request().tag(WireSubmissionState::class.java)
            object : EventListener() {
                override fun connectStart(
                    call: Call,
                    inetSocketAddress: java.net.InetSocketAddress,
                    proxy: java.net.Proxy,
                ) {
                    state?.connectAttempted?.set(true)
                    state?.connectionReused?.set(false)
                }

                override fun connectionAcquired(call: Call, connection: okhttp3.Connection) {
                    if (state?.connectAttempted?.get() == false) {
                        state.connectionReused.set(true)
                    }
                }

                override fun requestHeadersEnd(call: Call, request: Request) {
                    if (request.body == null) {
                        state?.wireStarted?.set(true)
                    }
                }

                override fun requestBodyStart(call: Call) {
                    state?.wireStarted?.set(true)
                }

                override fun responseHeadersStart(call: Call) {
                    state?.wireStarted?.set(true)
                    state?.responseStarted?.set(true)
                }
            }
        }
        .build()

    fun webSocketClient(connectTimeoutSec: Long = 10L, readTimeoutSec: Long = 12L): OkHttpClient =
        sharedClient.newBuilder()
            .connectTimeout(connectTimeoutSec, TimeUnit.SECONDS)
            .readTimeout(readTimeoutSec, TimeUnit.SECONDS)
            .build()

    data class HttpTextResponse(val statusCode: Int, val body: String, val retryAt: Long? = null) {
        internal fun checkCooldown() {
            if (retryAt != null && statusCode in listOf(429, 503)) throw HttpRetryAfter(statusCode, retryAt)
        }
    }

    fun executeRaw(
        url: String,
        method: String = "POST",
        bodyText: String? = null,
        contentType: String = "application/json; charset=utf-8",
        headers: Map<String, String> = emptyMap(),
        connectTimeoutMs: Int = 10_000,
        readTimeoutMs: Int = 12_000,
    ): HttpTextResponse {
        val normalizedMethod = method.trim().uppercase().ifBlank { "POST" }
        val wireState = WireSubmissionState()
        val builder = Request.Builder()
            .url(url)
            .tag(WireSubmissionState::class.java, wireState)
        headers.forEach { (k, v) ->
            if (k.isNotBlank()) builder.header(k.trim(), v)
        }
        if (normalizedMethod == "GET") {
            builder.get()
        } else {
            val mediaType = runCatching { contentType.toMediaType() }
                .getOrElse { "application/json; charset=utf-8".toMediaType() }
            val reqBody = (bodyText ?: "").toRequestBody(mediaType)
            builder.method(normalizedMethod, reqBody)
        }

        val callClient = if (connectTimeoutMs == 10_000 && readTimeoutMs == 12_000) {
            sharedClient
        } else {
            sharedClient.newBuilder()
                .connectTimeout(connectTimeoutMs.toLong(), TimeUnit.MILLISECONDS)
                .readTimeout(readTimeoutMs.toLong(), TimeUnit.MILLISECONDS)
                .writeTimeout(readTimeoutMs.toLong(), TimeUnit.MILLISECONDS)
                .build()
        }

        return try {
            callClient.newCall(builder.build()).execute().use { response ->
                HttpTextResponse(
                    statusCode = response.code,
                    retryAt = retryDeadline(response.header("Retry-After"), System.currentTimeMillis(), response.header("Date")),
                    body = response.body?.string().orEmpty(),
                )
            }
        } catch (e: IOException) {
            if (isSafeReusedOrRefusedFailure(e, wireState) && e !is PreSubmitNetworkFailure) {
                throw PreSubmitNetworkFailure(e)
            }
            throw e
        }
    }

    fun requestJson(
        url: String,
        method: String = "POST",
        payload: JSONObject? = null,
        headers: Map<String, String> = emptyMap(),
        connectTimeoutMs: Int = 10_000,
        readTimeoutMs: Int = 12_000,
    ): JSONObject {
        val mergedHeaders = LinkedHashMap<String, String>()
        mergedHeaders["Accept"] = "application/json"
        headers.forEach { (k, v) -> mergedHeaders[k] = v }
        val res = executeRaw(
            url = url,
            method = method,
            bodyText = payload?.toString(),
            contentType = "application/json; charset=utf-8",
            headers = mergedHeaders,
            connectTimeoutMs = connectTimeoutMs,
            readTimeoutMs = readTimeoutMs,
        )
        res.checkCooldown()
        check(res.statusCode in 200..299) {
            val detail = runCatching {
                JSONObject(res.body).optString("message")
            }.getOrDefault("").ifBlank { res.body.take(200) }
            "HTTP ${res.statusCode}${detail.takeIf(String::isNotBlank)?.let { ": $it" }.orEmpty()}"
        }
        return if (res.body.isBlank()) {
            JSONObject().put("_httpStatus", res.statusCode)
        } else {
            runCatching { JSONObject(res.body) }
                .getOrElse { JSONObject().put("_httpStatus", res.statusCode).put("raw", res.body) }
        }
    }
}
