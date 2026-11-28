package org.fossify.messages.forwarding.plugin.impl

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.fossify.messages.forwarding.plugin.ForwardChannelPlugin
import org.fossify.messages.forwarding.plugin.model.ChannelResult
import org.fossify.messages.forwarding.plugin.model.ForwardPayload
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * 通用 HTTP 类转发插件 (支持 PushPlus, 钉钉机器人, 飞书, 企业微信, Bark, 自定义 Webhook)
 */
class HttpChannelPlugin(
    override val pluginId: String = "custom_webhook",
    override val displayName: String = "HTTP Webhook"
) : ForwardChannelPlugin {

    private val httpClient: OkHttpClient
        get() = org.fossify.messages.forwarding.ForwardingHttpClient.sharedClient

    override fun validateConfig(config: Map<String, String>): Boolean {
        val url = config["url"] ?: config["webhook_url"] ?: config["endpoint"]
        return !url.isNullOrBlank() &&
            org.fossify.messages.forwarding.ForwardingUrlPolicy.isAllowed(url, allowPrivateHttp = true)
    }

    override suspend fun send(context: Context, payload: ForwardPayload): ChannelResult = withContext(Dispatchers.IO) {
        val url = payload.targetConfig["url"] ?: payload.targetConfig["webhook_url"] ?: payload.targetConfig["endpoint"]
        if (url.isNullOrBlank()) {
            return@withContext ChannelResult.Failed(
                errorClass = "InvalidConfig",
                errorMessage = "Target URL is missing in targetConfig"
            )
        }
        try {
            org.fossify.messages.forwarding.ForwardingUrlPolicy.requireAllowed(url, allowPrivateHttp = true)
        } catch (e: Exception) {
            return@withContext ChannelResult.Failed(
                errorClass = "BlockedUrl",
                errorMessage = e.message ?: "Target URL blocked by security policy"
            )
        }

        val requestBodyText = payload.rawContentForTransmission ?: "{}"
        val parsedHeaders = LinkedHashMap<String, String>()
        payload.targetConfig["headers"]?.let { customHeaders ->
            val lines = if ('\n' in customHeaders) customHeaders.lines() else customHeaders.split(';')
            lines.forEach { headerPair ->
                val sep = headerPair.indexOf(':')
                if (sep > 0) {
                    val k = headerPair.substring(0, sep).trim()
                    val v = headerPair.substring(sep + 1).trim()
                    if (k.isNotEmpty()) parsedHeaders[k] = v
                }
            }
        }

        try {
            val res = org.fossify.messages.forwarding.ForwardingHttpClient.executeRaw(
                url = url,
                method = payload.targetConfig["method"]?.ifBlank { "POST" } ?: "POST",
                bodyText = requestBodyText,
                contentType = payload.targetConfig["contentType"]?.ifBlank { "application/json; charset=utf-8" }
                    ?: "application/json; charset=utf-8",
                headers = parsedHeaders,
                connectTimeoutMs = 10_000,
                readTimeoutMs = 12_000,
            )
            val code = res.statusCode
            when (code) {
                in 200..299 -> ChannelResult.Success
                in 500..599, 408, 429 -> ChannelResult.Retry("HTTP $code Server Error / Rate Limit")
                in 400..499 -> ChannelResult.Failed("HttpError$code", "Client error $code (Fatal)")
                else -> ChannelResult.Retry("Unexpected HTTP $code")
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: org.fossify.messages.forwarding.PreSubmitNetworkFailure) {
            ChannelResult.Retry("Pre-submit network error: ${e.message}")
        } catch (e: IOException) {
            ChannelResult.Failed("OutcomeUnknown", "Post-submit IO exception (no auto-retry to avoid duplicate): ${e.message}")
        } catch (e: Exception) {
            ChannelResult.Failed(e.javaClass.simpleName, e.message ?: "Unknown HTTP exception")
        }
    }
}
