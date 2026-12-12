package org.fossify.messages.forwarding

import android.content.Context
import android.util.Log
import org.fossify.messages.remote.ReconnectWakeup
import org.fossify.messages.remote.RemoteCommandEnvelope
import org.fossify.messages.remote.RemoteCommandProcessor
import org.fossify.messages.remote.StreamReconnectBackoff
import org.fossify.messages.remote.repository.RemoteSourceConnectionState
import org.fossify.messages.remote.repository.RemoteSourceRepository
import org.fossify.messages.remote.repository.RemoteSourceType
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Collections
import java.util.LinkedHashMap
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Pure Kotlin RFC-compliant MQTT 3.1.1 protocol engine over `Socket` / `SSLSocket` (zero third-party APK bloat).
 *
 * Supports:
 * - Broker URLs: `tcp://host:1883`, `mqtt://host:1883`, `ssl://host:8883`, `mqtts://host:8883` (including underscore LAN hostnames)
 * - Username / Password authentication, Keep-Alive `PINGREQ`/`PINGRESP`, QoS 0, QoS 1 (`PUBLISH`/`PUBACK`), and inbound QoS 2 (`PUBREC`/`PUBREL`/`PUBCOMP`)
 * - Outbound SMS/Notification forwarding (`publishOnce`) with [PreSubmitNetworkFailure] classification prior to `PUBLISH` write
 * - Persistent bidirectional subscriber (`MqttRemoteClient`) for HomeAssistant / EMQX / NAS remote SMS & query commands!
 */
object MqttProtocol {
    data class Endpoint(val host: String, val port: Int, val tls: Boolean)

    fun parseBrokerUrl(rawUrl: String): Endpoint {
        val trimmed = rawUrl.trim()
        require(trimmed.isNotBlank()) { "MQTT Broker 地址不能为空" }
        val normalized = if ("://" in trimmed) trimmed else "tcp://$trimmed"
        val uri = runCatching { URI(normalized) }.getOrElse {
            throw IllegalArgumentException("MQTT Broker 地址格式非法：$trimmed")
        }
        val scheme = uri.scheme?.lowercase().orEmpty()
        val tls = when (scheme) {
            "ssl", "mqtts", "tls" -> true
            "tcp", "mqtt" -> false
            else -> throw IllegalArgumentException("MQTT 协议仅支持 tcp://, mqtt://, ssl://, mqtts://")
        }
        var host = uri.host?.trim().orEmpty()
        var parsedPort = uri.port
        // java.net.URI returns host == null when LAN hostname contains '_' (e.g. tcp://mqtt_broker:1883)
        if (host.isBlank()) {
            val rawAuth = uri.rawAuthority?.trim().orEmpty().substringAfterLast('@')
            if (rawAuth.startsWith("[")) {
                val closeIdx = rawAuth.indexOf(']')
                if (closeIdx > 1) {
                    host = rawAuth.substring(0, closeIdx + 1)
                    val portPart = rawAuth.substring(closeIdx + 1).removePrefix(":")
                    if (portPart.isNotEmpty()) {
                        parsedPort = portPart.toIntOrNull()
                            ?: throw IllegalArgumentException("MQTT 端口格式非法：$trimmed")
                    }
                }
            } else if (rawAuth.isNotEmpty()) {
                val colonIdx = rawAuth.lastIndexOf(':')
                if (colonIdx > 0) {
                    host = rawAuth.substring(0, colonIdx).trim()
                    val portPart = rawAuth.substring(colonIdx + 1).trim()
                    parsedPort = portPart.toIntOrNull()
                        ?: throw IllegalArgumentException("MQTT 端口格式非法：$trimmed")
                } else if (colonIdx < 0) {
                    host = rawAuth
                }
            }
        }
        require(host.isNotBlank() && host.none { it.isWhitespace() || it == '/' || it == '?' || it == '#' }) {
            "MQTT Broker 主机名不能为空"
        }
        val defaultPort = if (tls) 8883 else 1883
        val port = if (parsedPort > 0) parsedPort else defaultPort
        require(port in 1..65535) { "MQTT 端口超出有效范围：$port" }
        return Endpoint(host = host, port = port, tls = tls)
    }

    internal const val MAX_PACKET_REMAINING_BYTES = 256 * 1024

    internal fun nextNonZeroPacketId(seq: AtomicInteger): Int {
        while (true) {
            val candidate = seq.incrementAndGet() and 0xFFFF
            if (candidate != 0) return candidate
        }
    }

    internal fun deriveEffectiveReplyTopic(commandTopic: String, configuredReplyTopic: String): String {
        val explicit = configuredReplyTopic.trim()
        if (explicit.isNotEmpty() && !explicit.contains('+') && !explicit.contains('#')) {
            return explicit
        }
        val sanitizedBase = commandTopic.trim()
            .replace("+", "cmd")
            .replace("#", "cmd")
            .trim('/')
            .ifBlank { "smsfw/command" }
        return "$sanitizedBase/reply"
    }

    internal fun encodeRemainingLength(out: ByteArrayOutputStream, length: Int) {
        var x = length
        do {
            var encodedByte = x % 128
            x /= 128
            if (x > 0) encodedByte = encodedByte or 0x80
            out.write(encodedByte)
        } while (x > 0)
    }

    internal fun decodeRemainingLength(input: DataInputStream, maxBytes: Int = MAX_PACKET_REMAINING_BYTES): Int {
        var multiplier = 1
        var value = 0
        var count = 0
        while (true) {
            val encodedByte = input.readUnsignedByte()
            value += (encodedByte and 127) * multiplier
            if (value > maxBytes) throw IOException("MQTT packet Remaining Length $value exceeds $maxBytes")
            if ((encodedByte and 128) == 0) break
            multiplier *= 128
            count++
            if (count >= 4) throw IOException("Malformed MQTT Remaining Length")
        }
        return value
    }

    internal fun writeUtf8(out: DataOutputStream, text: String) {
        val bytes = text.toByteArray(StandardCharsets.UTF_8)
        require(bytes.size <= 65_535) { "MQTT 字符串超过 65535 字节上限" }
        out.writeShort(bytes.size)
        out.write(bytes)
    }

    internal fun buildConnectPacket(
        clientId: String,
        username: String,
        password: String,
        keepAliveSec: Int = 45,
    ): ByteArray {
        val body = ByteArrayOutputStream()
        val dos = DataOutputStream(body)
        writeUtf8(dos, "MQTT")
        dos.writeByte(4) // Protocol Level 4 = MQTT 3.1.1
        var flags = 0x02 // Clean Session
        val hasUsername = username.isNotBlank()
        // [MQTT-3.1.2-22]: If User Name Flag is 0, Password Flag MUST be 0
        val hasPassword = hasUsername && password.isNotEmpty()
        if (hasUsername) flags = flags or 0x80
        if (hasPassword) flags = flags or 0x40
        dos.writeByte(flags)
        dos.writeShort(keepAliveSec.coerceIn(10, 600))
        writeUtf8(dos, clientId)
        if (hasUsername) writeUtf8(dos, username)
        if (hasPassword) writeUtf8(dos, password)
        dos.flush()
        return wrapFixedHeader(0x10, body.toByteArray())
    }

    internal fun buildPublishPacket(
        topic: String,
        payloadBytes: ByteArray,
        qos: Int,
        retain: Boolean,
        packetId: Int,
    ): ByteArray {
        require(topic.isNotBlank() && !topic.contains('#') && !topic.contains('+')) {
            "MQTT 发布 Topic 不能为空且不能包含通配符 # 或 +"
        }
        val safeQos = qos.coerceIn(0, 1)
        val body = ByteArrayOutputStream()
        val dos = DataOutputStream(body)
        writeUtf8(dos, topic)
        if (safeQos == 1) {
            val safePacketId = (packetId and 0xFFFF).let { if (it == 0) 1 else it }
            dos.writeShort(safePacketId)
        }
        dos.write(payloadBytes)
        dos.flush()
        var header = 0x30 or (safeQos shl 1)
        if (retain) header = header or 0x01
        return wrapFixedHeader(header, body.toByteArray())
    }

    internal fun buildSubscribePacket(topicFilter: String, qos: Int, packetId: Int): ByteArray {
        require(topicFilter.isNotBlank()) { "MQTT 订阅 Topic 不能为空" }
        val safePacketId = (packetId and 0xFFFF).let { if (it == 0) 1 else it }
        val body = ByteArrayOutputStream()
        val dos = DataOutputStream(body)
        dos.writeShort(safePacketId)
        writeUtf8(dos, topicFilter)
        dos.writeByte(minOf(qos.coerceAtLeast(0), 1))
        dos.flush()
        return wrapFixedHeader(0x82, body.toByteArray())
    }

    internal fun buildPubAckPacket(packetId: Int): ByteArray =
        byteArrayOf(0x40, 0x02, ((packetId ushr 8) and 0xFF).toByte(), (packetId and 0xFF).toByte())

    internal fun buildPubRecPacket(packetId: Int): ByteArray =
        byteArrayOf(0x50, 0x02, ((packetId ushr 8) and 0xFF).toByte(), (packetId and 0xFF).toByte())

    internal fun buildPubCompPacket(packetId: Int): ByteArray =
        byteArrayOf(0x70, 0x02, ((packetId ushr 8) and 0xFF).toByte(), (packetId and 0xFF).toByte())

    internal val PINGREQ_PACKET = byteArrayOf(0xC0.toByte(), 0x00)
    internal val DISCONNECT_PACKET = byteArrayOf(0xE0.toByte(), 0x00)

    private fun wrapFixedHeader(headerByte: Int, bodyBytes: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(bodyBytes.size + 5)
        out.write(headerByte)
        encodeRemainingLength(out, bodyBytes.size)
        out.write(bodyBytes)
        return out.toByteArray()
    }

    internal fun openConnectedSocket(
        endpoint: Endpoint,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
        onSocketCreated: ((Socket) -> Unit)? = null,
    ): Socket {
        val raw = Socket()
        onSocketCreated?.invoke(raw)
        try {
            raw.connect(InetSocketAddress(endpoint.host, endpoint.port), connectTimeoutMs)
            raw.soTimeout = readTimeoutMs
            if (!endpoint.tls) return raw

            val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
            val ssl = factory.createSocket(raw, endpoint.host, endpoint.port, true) as SSLSocket
            onSocketCreated?.invoke(ssl)
            ssl.soTimeout = readTimeoutMs
            ssl.sslParameters = ssl.sslParameters.apply {
                endpointIdentificationAlgorithm = "HTTPS"
            }
            ssl.startHandshake()
            if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(endpoint.host, ssl.session)) {
                ssl.close()
                throw IOException("MQTT TLS 主机名证书校验失败：${endpoint.host}")
            }
            return ssl
        } catch (e: Exception) {
            runCatching { raw.close() }
            throw e
        }
    }

    fun publishOnce(
        brokerUrl: String,
        topic: String,
        payload: String,
        username: String = "",
        password: String = "",
        qos: Int = 1,
        retain: Boolean = false,
        clientIdPrefix: String = "smsfw",
    ) {
        val endpoint = parseBrokerUrl(brokerUrl)
        val trimmedTopic = topic.trim()
        require(trimmedTopic.isNotBlank()) { "MQTT Topic 未配置" }
        val safeQos = qos.coerceIn(0, 1)
        val clientId = "$clientIdPrefix-${UUID.randomUUID().toString().take(8)}"

        val socket = try {
            openConnectedSocket(endpoint, connectTimeoutMs = 10_000, readTimeoutMs = 12_000)
        } catch (e: IOException) {
            throw PreSubmitNetworkFailure(e)
        }

        socket.use { sock ->
            val input = DataInputStream(sock.getInputStream())
            val output = sock.getOutputStream()

            try {
                output.write(buildConnectPacket(clientId, username.trim(), password, keepAliveSec = 30))
                output.flush()
                val connAckHeader = input.readUnsignedByte()
                val connAckLen = decodeRemainingLength(input)
                val connAckBytes = ByteArray(connAckLen)
                input.readFully(connAckBytes)
                check((connAckHeader and 0xF0) == 0x20 && connAckBytes.size >= 2) { "MQTT Broker 未返回有效 CONNACK" }
                val returnCode = connAckBytes[1].toInt() and 0xFF
                check(returnCode == 0) { "MQTT 连接被拒绝（CONNACK 返回码 $returnCode）" }
            } catch (e: IOException) {
                throw PreSubmitNetworkFailure(e)
            }

            val packetId = 1
            val publishPacket = buildPublishPacket(
                topic = trimmedTopic,
                payloadBytes = payload.toByteArray(StandardCharsets.UTF_8),
                qos = safeQos,
                retain = retain,
                packetId = packetId,
            )
            output.write(publishPacket)
            output.flush()

            if (safeQos == 1) {
                while (true) {
                    val hdr = input.readUnsignedByte()
                    val remLen = decodeRemainingLength(input)
                    val packetBody = ByteArray(remLen)
                    input.readFully(packetBody)
                    if ((hdr and 0xF0) == 0x40 && packetBody.size >= 2) {
                        val ackId = ((packetBody[0].toInt() and 0xFF) shl 8) or (packetBody[1].toInt() and 0xFF)
                        if (ackId == packetId) break
                    }
                }
            }
            runCatching {
                output.write(DISCONNECT_PACKET)
                output.flush()
            }
        }
    }
}

/**
 * Persistent MQTT subscriber & reply publisher for [RemoteSourceType.MQTT] remote control.
 */
class MqttRemoteClient(
    private val context: Context,
    private val sourceInstanceId: String,
    private val brokerUrl: String,
    private val commandTopic: String,
    private val replyTopic: String,
    private val username: String,
    private val password: String,
    private val qos: Int = 1,
    isOffline: () -> Boolean = { false },
) {
    private val networkWakeup = ReconnectWakeup(isOffline)
    private val running = AtomicBoolean(false)
    private val packetSeq = AtomicInteger(10)
    private val backoff = StreamReconnectBackoff()
    @Volatile private var connectingSocket: Socket? = null
    @Volatile private var activeSocket: Socket? = null
    @Volatile private var sessionReady: Boolean = false
    @Volatile private var workerThread: Thread? = null
    private val writeLock = Any()
    private val dedupLock = Any()
    private val recentQosMessageIds = LinkedHashMap<String, Pair<String, Long>>()
    private val inFlightQos2PacketIds = Collections.newSetFromMap(
        object : LinkedHashMap<Int, Boolean>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, Boolean>?): Boolean = size > 256
        }
    )

    fun start() {
        if (!running.compareAndSet(false, true)) return
        workerThread = Thread({ runLoop() }, "mqtt-remote-$sourceInstanceId").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        running.set(false)
        sessionReady = false
        runCatching { connectingSocket?.close() }
        runCatching { activeSocket?.close() }
        networkWakeup.signal()
        workerThread?.interrupt()
    }

    fun onNetworkChanged() {
        if (!running.get()) return
        sessionReady = false
        runCatching { connectingSocket?.close() }
        runCatching { activeSocket?.close() }
        networkWakeup.signal()
    }

    @Volatile private var lastRejectionReplyAt: Long = 0L

    fun sendReply(text: String): Boolean {
        val targetTopic = MqttProtocol.deriveEffectiveReplyTopic(commandTopic, replyTopic)
        val sock = activeSocket
        if (sessionReady && sock != null && sock.isConnected && !sock.isClosed) {
            val sentInline = runCatching {
                val pkt = MqttProtocol.buildPublishPacket(
                    topic = targetTopic,
                    payloadBytes = text.toByteArray(StandardCharsets.UTF_8),
                    qos = 0,
                    retain = false,
                    packetId = MqttProtocol.nextNonZeroPacketId(packetSeq),
                )
                synchronized(writeLock) {
                    if (!sessionReady || sock.isClosed) error("MQTT session not ready")
                    sock.getOutputStream().write(pkt)
                    sock.getOutputStream().flush()
                }
                true
            }.getOrDefault(false)
            if (sentInline) return true
        }
        return runCatching {
            MqttProtocol.publishOnce(
                brokerUrl = brokerUrl,
                topic = targetTopic,
                payload = text,
                username = username,
                password = password,
                qos = 1,
                retain = false,
                clientIdPrefix = "smsfw-reply",
            )
            true
        }.getOrDefault(false)
    }

    private fun runLoop() {
        val repo = RemoteSourceRepository.getInstance(context)
        val effectiveReplyTopic = MqttProtocol.deriveEffectiveReplyTopic(commandTopic, replyTopic)
        while (running.get()) {
            backoff.beginAttempt()
            try {
                repo.updateConnectionState(sourceInstanceId, RemoteSourceConnectionState.CONNECTING)
                val endpoint = MqttProtocol.parseBrokerUrl(brokerUrl)
                val keepAliveSec = 45
                // Track raw/TLS socket in connectingSocket ONLY; never expose activeSocket before TLS + CONNACK complete!
                val socket = MqttProtocol.openConnectedSocket(
                    endpoint = endpoint,
                    connectTimeoutMs = 12_000,
                    readTimeoutMs = (keepAliveSec * 1000) + 15_000,
                    onSocketCreated = { connectingSocket = it },
                )
                socket.use { sock ->
                    val input = DataInputStream(sock.getInputStream())
                    val output = sock.getOutputStream()
                    val randSuffix = UUID.randomUUID().toString().take(4)
                    val clientId = "smsfw-rmt-${sourceInstanceId.takeLast(6)}-$randSuffix"
                    synchronized(writeLock) {
                        output.write(MqttProtocol.buildConnectPacket(clientId, username.trim(), password, keepAliveSec))
                        output.flush()
                    }
                    val connHdr = input.readUnsignedByte()
                    val connLen = MqttProtocol.decodeRemainingLength(input)
                    val connBody = ByteArray(connLen)
                    input.readFully(connBody)
                    check((connHdr and 0xF0) == 0x20 && connBody.size >= 2 && (connBody[1].toInt() and 0xFF) == 0) {
                        "MQTT 鉴权或连接被拒绝"
                    }

                    // TLS handshake and MQTT CONNACK have both succeeded; safe to publish activeSocket.
                    activeSocket = sock
                    sessionReady = true
                    synchronized(dedupLock) {
                        inFlightQos2PacketIds.clear()
                    }

                    val subId = MqttProtocol.nextNonZeroPacketId(packetSeq)
                    val requestedSubQos = minOf(qos.coerceAtLeast(0), 1)
                    synchronized(writeLock) {
                        output.write(MqttProtocol.buildSubscribePacket(commandTopic.trim(), qos = requestedSubQos, packetId = subId))
                        output.flush()
                    }
                    // Verify SUBACK (packetType == 9) before declaring connection READY
                    var subAcked = false
                    var lastInboundAt = System.currentTimeMillis()
                    while (!subAcked && running.get()) {
                        val hdr = input.readUnsignedByte()
                        val remLen = MqttProtocol.decodeRemainingLength(input)
                        val body = ByteArray(remLen)
                        input.readFully(body)
                        lastInboundAt = System.currentTimeMillis()
                        val pktType = (hdr ushr 4) and 0x0F
                        if (pktType == 9) {
                            check(body.size >= 3 && (body[2].toInt() and 0xFF) != 0x80) {
                                "MQTT Broker 拒绝订阅 Topic：${commandTopic.trim()}"
                            }
                            subAcked = true
                        } else if (pktType == 3) {
                            handleIncomingPublish(hdr, body, sock, effectiveReplyTopic)
                        } else if (pktType == 6 && body.size >= 2) {
                            handleIncomingPubRel(body, sock)
                        }
                    }

                    // A stop or route handover during the handshake isn't a successful subscription.
                    if (!subAcked || !running.get() || sock.isClosed) return@use
                    repo.updateConnectionState(sourceInstanceId, RemoteSourceConnectionState.READY)
                    backoff.onConnected()

                    var lastPingAt = System.currentTimeMillis()
                    sock.soTimeout = 20_000
                    while (running.get() && !sock.isClosed) {
                        // Only ignore SocketTimeoutException while waiting for the first header byte (idle socket).
                        // Any mid-packet timeout after hdr is read MUST throw to reconnect and prevent framing corruption!
                        val hdr = try {
                            input.readUnsignedByte()
                        } catch (_: SocketTimeoutException) {
                            -1
                        }
                        if (hdr >= 0) {
                            val remLen = MqttProtocol.decodeRemainingLength(input)
                            val body = ByteArray(remLen)
                            input.readFully(body)
                            lastInboundAt = System.currentTimeMillis()
                            val packetType = (hdr ushr 4) and 0x0F
                            if (packetType == 3) {
                                handleIncomingPublish(hdr, body, sock, effectiveReplyTopic)
                            } else if (packetType == 6 && body.size >= 2) {
                                handleIncomingPubRel(body, sock)
                            }
                        }
                        val now = System.currentTimeMillis()
                        if (now - lastInboundAt > keepAliveSec * 2_000L) {
                            throw IOException("MQTT 心跳超时（未收到 PINGRESP）")
                        }
                        if (now - lastPingAt >= (keepAliveSec * 1000L) / 2) {
                            synchronized(writeLock) {
                                output.write(MqttProtocol.PINGREQ_PACKET)
                                output.flush()
                            }
                            lastPingAt = now
                        }
                    }
                }
            } catch (e: EOFException) {
                if (running.get()) {
                    repo.updateConnectionState(sourceInstanceId, RemoteSourceConnectionState.DEGRADED, errorMessage = "MQTT 连接断开，重连中")
                }
            } catch (e: Exception) {
                if (running.get()) {
                    Log.w("MqttRemoteClient", "MQTT loop error: ${e.javaClass.simpleName}")
                    repo.updateConnectionState(
                        sourceInstanceId,
                        RemoteSourceConnectionState.ERROR,
                        errorMessage = e.message?.take(120) ?: e.javaClass.simpleName
                    )
                }
            } finally {
                sessionReady = false
                activeSocket = null
                connectingSocket = null
            }
            if (!running.get()) break
            try {
                networkWakeup.await(backoff.nextDelayMillis())
            } catch (_: InterruptedException) {
                break
            }
        }
    }

    private fun handleIncomingPubRel(body: ByteArray, sock: Socket) {
        val relPacketId = ((body[0].toInt() and 0xFF) shl 8) or (body[1].toInt() and 0xFF)
        synchronized(dedupLock) {
            inFlightQos2PacketIds.remove(relPacketId)
        }
        runCatching {
            synchronized(writeLock) {
                sock.getOutputStream().write(MqttProtocol.buildPubCompPacket(relPacketId))
                sock.getOutputStream().flush()
            }
        }
    }

    private fun resolveDeterministicPlainMsgId(
        inboundTopic: String,
        payloadStr: String,
        qos: Int,
        packetId: Int,
        isDup: Boolean,
        nowMs: Long,
    ): String {
        val payloadDigest = MessageDigest.getInstance("SHA-256")
            .digest("$inboundTopic\u0000$payloadStr".toByteArray(StandardCharsets.UTF_8))
            .take(8)
            .joinToString("") { "%02x".format(it) }
        if (qos <= 0) {
            return if (isDup) {
                "mqtt-q0-$payloadDigest-${nowMs / 60_000L}"
            } else {
                "mqtt-q0-$nowMs-${packetSeq.incrementAndGet() and 0xFFFF}"
            }
        }
        val cacheKey = "$packetId:$payloadDigest"
        synchronized(dedupLock) {
            recentQosMessageIds.entries.removeAll { nowMs - it.value.second !in 0L..600_000L }
            val existing = recentQosMessageIds[cacheKey]
            if (existing != null) {
                return existing.first
            }
            val msgId = "mqtt-qos-$packetId-$payloadDigest"
            recentQosMessageIds[cacheKey] = msgId to nowMs
            while (recentQosMessageIds.size > 256) {
                recentQosMessageIds.remove(recentQosMessageIds.keys.first())
            }
            return msgId
        }
    }

    private fun handleIncomingPublish(
        headerByte: Int,
        body: ByteArray,
        sock: Socket,
        effectiveReplyTopic: String,
    ) {
        if (body.size < 2) return
        val topicLen = ((body[0].toInt() and 0xFF) shl 8) or (body[1].toInt() and 0xFF)
        var offset = 2 + topicLen
        if (offset > body.size) return
        val inboundTopic = String(body, 2, topicLen, StandardCharsets.UTF_8)
        val isDup = (headerByte and 0x08) != 0
        val qosLevel = (headerByte ushr 1) and 0x03
        val isRetained = (headerByte and 0x01) != 0
        var packetId = 0
        var alreadyInFlightQos2 = false
        if (qosLevel > 0) {
            if (offset + 2 > body.size) return
            packetId = ((body[offset].toInt() and 0xFF) shl 8) or (body[offset + 1].toInt() and 0xFF)
            offset += 2
            if (qosLevel == 1) {
                runCatching {
                    synchronized(writeLock) {
                        sock.getOutputStream().write(MqttProtocol.buildPubAckPacket(packetId))
                        sock.getOutputStream().flush()
                    }
                }
            } else if (qosLevel == 2) {
                synchronized(dedupLock) {
                    alreadyInFlightQos2 = !inFlightQos2PacketIds.add(packetId)
                }
                runCatching {
                    synchronized(writeLock) {
                        sock.getOutputStream().write(MqttProtocol.buildPubRecPacket(packetId))
                        sock.getOutputStream().flush()
                    }
                }
                if (alreadyInFlightQos2) return
            }
        }
        // CRITICAL: Never execute retained MQTT messages on reconnect (would replay old paid SMS commands!)
        if (isRetained) {
            Log.i("MqttRemoteClient", "Ignored retained MQTT message on $inboundTopic")
            return
        }
        // Prevent self-reply loop when commandTopic uses wildcards (+/#) or equals replyTopic
        if (inboundTopic == effectiveReplyTopic) return

        val payloadStr = String(body, offset, body.size - offset, StandardCharsets.UTF_8).trim()
        if (payloadStr.isBlank()) return

        val nowMs = System.currentTimeMillis()
        var senderId = "mqtt-client"
        var rawCmd = payloadStr
        var msgId = resolveDeterministicPlainMsgId(inboundTopic, payloadStr, qosLevel, packetId, isDup, nowMs)
        if (payloadStr.startsWith("{")) {
            runCatching {
                val json = JSONObject(payloadStr)
                senderId = json.optString("sender", json.optString("user", "mqtt-client"))
                rawCmd = json.optString("command", json.optString("content", json.optString("text", payloadStr))).trim()
                val explicitId = json.optString("id").trim()
                if (explicitId.isNotEmpty()) {
                    msgId = explicitId
                }
            }
        }
        // Ignore our own receipt/status reply markers to guarantee zero echo loops
        if (rawCmd.startsWith("⚠️") || rawCmd.startsWith("✅") || rawCmd.startsWith("❌") ||
            rawCmd.startsWith("📊") || rawCmd.startsWith("📩") || rawCmd.startsWith("📞") ||
            rawCmd.startsWith("【短信远程指令回执】")
        ) {
            return
        }

        val envelope = RemoteCommandEnvelope(
            sourceType = RemoteSourceType.MQTT,
            sourceInstanceId = sourceInstanceId,
            sourceMessageKey = msgId,
            senderId = senderId,
            rawContent = rawCmd,
            receivedAt = nowMs,
        )
        val result = RemoteCommandProcessor.process(context, envelope)
        if (result is org.fossify.messages.remote.RemoteProcessResult.Rejected &&
            result.reason != "INVALID_FORMAT"
        ) {
            val now = System.currentTimeMillis()
            if (now - lastRejectionReplyAt >= 5_000L) {
                lastRejectionReplyAt = now
                sendReply("⚠️ 指令被拒绝：${result.detail.ifBlank { result.reason }}")
            }
        }
    }
}
