package org.fossify.messages.forwarding

import java.net.URI

object ForwardingUrlPolicy {
    fun isAllowed(url: String, allowPrivateHttp: Boolean): Boolean = runCatching {
        val uri = URI(url.trim())
        val scheme = uri.scheme?.lowercase()
        val host = extractHost(uri)
        when (scheme) {
            "https" -> host.isNotBlank()
            "http" -> allowPrivateHttp && isPrivateHost(host)
            else -> false
        }
    }.getOrDefault(false)

    private fun extractHost(uri: URI): String {
        uri.host?.takeIf { it.isNotBlank() }?.let {
            return it.lowercase().removePrefix("[").removeSuffix("]")
        }
        val authority = uri.rawAuthority?.takeIf { it.isNotBlank() } ?: return ""
        val hostPort = authority.substringAfterLast('@')
        if (hostPort.isBlank()) return ""
        val rawHost = if (hostPort.startsWith("[")) {
            val closeIdx = hostPort.indexOf(']')
            if (closeIdx <= 1) return ""
            val afterBracket = hostPort.substring(closeIdx + 1)
            if (afterBracket.isNotEmpty()) {
                if (!afterBracket.startsWith(":")) return ""
                val portStr = afterBracket.substring(1)
                if (portStr.isNotEmpty() && portStr.toIntOrNull()?.let { it in 1..65535 } != true) return ""
            }
            hostPort.substring(1, closeIdx)
        } else {
            val colonIdx = hostPort.indexOf(':')
            if (colonIdx >= 0) {
                if (hostPort.indexOf(':', colonIdx + 1) >= 0) return ""
                val portStr = hostPort.substring(colonIdx + 1)
                if (portStr.isNotEmpty() && portStr.toIntOrNull()?.let { it in 1..65535 } != true) return ""
                hostPort.substring(0, colonIdx)
            } else {
                hostPort
            }
        }
        if (rawHost.isBlank() || '%' in rawHost || rawHost.any { it.isWhitespace() || it in "/\\?#" }) return ""
        if (':' !in rawHost && !rawHost.all { it.isLetterOrDigit() || it == '-' || it == '_' || it == '.' }) {
            return ""
        }
        return rawHost.lowercase()
    }

    fun requireAllowed(url: String, allowPrivateHttp: Boolean) {
        require(isAllowed(url, allowPrivateHttp)) {
            "地址默认必须使用 HTTPS；HTTP 仅允许局域网地址"
        }
    }

    private fun isPrivateHost(host: String): Boolean {
        if (host.isBlank()) return false
        if (host == "localhost" || host.endsWith(".localhost") || host.endsWith(".local")) return true
        if (':' in host) {
            return host == "::1" || host.startsWith("fc") || host.startsWith("fd") || host.startsWith("fe8") ||
                host.startsWith("fe9") || host.startsWith("fea") || host.startsWith("feb")
        }
        if ('.' !in host) {
            // Reject dotless decimal/hex IPv4 forms such as http://2130706433 or http://0x08080808
            if (host.all { it.isDigit() }) return false
            if (host.startsWith("0x", ignoreCase = true)) return false
            return host.all { it.isLetterOrDigit() || it == '-' || it == '_' } && host.any { it.isLetter() }
        }

        val segments = host.split('.')
        if (segments.size != 4 || segments.any { it.isEmpty() || (it.length > 1 && it.startsWith('0')) }) return false
        val octets = segments.map { it.toIntOrNull() ?: return false }
        if (octets.any { it !in 0..255 }) return false
        return octets[0] == 10 ||
            octets[0] == 127 ||
            octets[0] == 169 && octets[1] == 254 ||
            octets[0] == 192 && octets[1] == 168 ||
            octets[0] == 172 && octets[1] in 16..31
    }
}
